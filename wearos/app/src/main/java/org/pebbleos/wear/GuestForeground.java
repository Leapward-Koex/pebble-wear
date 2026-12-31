package org.pebbleos.wear;

import android.net.LocalSocket;
import android.util.Log;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** The launch event gives every built-in app the same ID. Ask the private guest console once. */
final class GuestForeground implements Closeable {
    private static final byte[] QUERY = "\003app active\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CPU_QUERY = "\003sys cpustats\r".getBytes(StandardCharsets.US_ASCII);
    private static final int EXIT_SHELL = 4;
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long EXIT_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(300);
    private enum Step { IDLE, ECHO, NAME, TYPE, VISIBILITY, BANK, CPU_ECHO, RUN, WFI, TOTAL, COMPLETE, EXIT }

    private static final class CpuRequest {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        GuestCpuStats result;
    }

    private final LocalSocket socket;
    private final OutputStream output;
    private final BiConsumer<Integer, String> report;
    private Step step = Step.IDLE;
    private long generation;
    private int answer;
    private String appName = "";
    private CpuRequest pending;
    private String runLine, idleLine;
    private GuestCpuStats cpuAnswer;
    private boolean closed;

    GuestForeground(LocalSocket socket, BiConsumer<Integer, String> report) throws IOException {
        this(socket, report, line -> {}, () -> {});
    }

    GuestForeground(LocalSocket socket, BiConsumer<Integer, String> report,
                    Consumer<String> log, Runnable onEnd) throws IOException {
        this.socket = socket;
        this.report = report;
        socket.setSoTimeout(0);
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        output = socket.getOutputStream();
        Thread logger = new Thread(() -> {
            try { readLog(reader, log); }
            finally { onEnd.run(); }
        }, "Pebble-guest-log");
        logger.setDaemon(true);
        logger.start();
        Thread queries = new Thread(this::queryConsole, "Pebble-guest-foreground");
        queries.setDaemon(true);
        queries.start();
    }

    synchronized void appChanged() {
        if (!closed) {
            generation++;
            report.accept(-1, "");
            notifyAll();
        }
    }

    synchronized GuestCpuStats cpuStats() {
        if (closed || pending != null) {
            return null;
        }
        CpuRequest request = new CpuRequest();
        pending = request;
        notifyAll();
        try {
            while (!closed && pending == request) {
                long remaining = request.deadline - System.nanoTime();
                if (remaining <= 0) {
                    return null;
                }
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return request.result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            if (pending == request) {
                pending = null;
            }
        }
    }

    private void readLog(BufferedReader reader, Consumer<String> log) {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                // Keep fault lines even if a console query is in flight.
                log.accept(line);
                if (!consume(line)) {
                    Log.d("PebbleFirmware", line);
                }
            }
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    private synchronized boolean consume(String line) {
        switch (step) {
            case ECHO -> {
                if (!line.equals("pebble> app active")) {
                    return false;
                }
                step = Step.NAME;
            }
            case NAME -> {
                if (line.startsWith("app name: ")) {
                    appName = line.substring("app name: ".length()).trim();
                    step = Step.TYPE;
                } else {
                    step = Step.COMPLETE;
                }
            }
            case TYPE -> {
                if (line.equals("is watchface: 1") || line.equals("is watchface: 0")) {
                    answer = line.endsWith("1") ? 1 : 0;
                    step = Step.VISIBILITY;
                } else {
                    step = Step.COMPLETE;
                }
            }
            case VISIBILITY -> {
                if (line.matches("visibility: [0-9]+")) {
                    step = Step.BANK;
                } else {
                    answer = -1;
                    step = Step.COMPLETE;
                }
            }
            case BANK -> {
                if (!line.matches("bank: -?[0-9]+")) {
                    answer = -1;
                }
                step = Step.COMPLETE;
            }
            case CPU_ECHO -> {
                if (!line.equals("pebble> sys cpustats")) {
                    return false;
                }
                step = Step.RUN;
            }
            case RUN -> {
                runLine = line;
                step = Step.WFI;
            }
            case WFI -> {
                idleLine = line;
                step = Step.TOTAL;
            }
            case TOTAL -> {
                cpuAnswer = GuestCpuStats.parse(runLine, idleLine, line);
                step = Step.COMPLETE;
            }
            case COMPLETE -> {
                answer = -1;
                cpuAnswer = null;
                return false;
            }
            case EXIT -> {
                if (!line.endsWith("^D") || !"pebble> ".startsWith(line.substring(0, line.length() - 2))) {
                    answer = -1;
                    cpuAnswer = null;
                    return false;
                }
                step = Step.IDLE;
            }
            default -> {
                return false;
            }
        }
        if (step == Step.COMPLETE || step == Step.IDLE) {
            notifyAll();
        }
        return true;
    }

    private boolean awaitStep(Step expected, long deadline) throws InterruptedException {
        while (!closed && step != expected) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return !closed;
    }

    private void queryConsole() {
        long queried = 0;
        boolean resync = false;
        try {
            while (true) {
                CpuRequest request;
                synchronized (this) {
                    while (!closed && generation == queried && pending == null) {
                        wait();
                    }
                    if (closed) {
                        return;
                    }
                    // After a lost shell exit, require a different command echo before sampling again.
                    request = generation == queried && !resync ? pending : null;
                }
                if (request == null) {
                    // The first app can start just before the launcher enables the console prompt.
                    Thread.sleep(80);
                }
                long deadline;
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    answer = -1;
                    cpuAnswer = null;
                    if (request == null) {
                        queried = generation;
                        step = Step.ECHO;
                        deadline = System.nanoTime() + TIMEOUT_NANOS;
                    } else {
                        deadline = request.deadline - EXIT_GRACE_NANOS;
                        if (pending != request || generation != queried) {
                            continue;
                        }
                        if (deadline <= System.nanoTime()) {
                            pending = null;
                            notifyAll();
                            continue;
                        }
                        step = Step.CPU_ECHO;
                    }
                }
                output.write(request == null ? QUERY : CPU_QUERY);
                synchronized (this) {
                    if (!awaitStep(Step.COMPLETE, deadline)) {
                        answer = -1;
                        cpuAnswer = null;
                    }
                    if (closed) {
                        return;
                    }
                    step = Step.EXIT;
                }
                output.write(EXIT_SHELL);
                synchronized (this) {
                    // Never associate a late reply with the next launch. Wait for the exit echo.
                    boolean exited = awaitStep(Step.IDLE, deadline + EXIT_GRACE_NANOS);
                    step = Step.IDLE;
                    resync = !exited;
                    if (request != null && request == pending) {
                        request.result = exited ? cpuAnswer : null;
                        pending = null;
                        notifyAll();
                    } else if (exited && queried == generation && answer != -1) {
                        report.accept(answer, appName);
                    }
                    runLine = idleLine = null;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
        } finally {
            close();
        }
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            notifyAll();
            report.accept(-1, "");
        }
        try {
            socket.close();
        } catch (IOException ignored) {}
    }
}
