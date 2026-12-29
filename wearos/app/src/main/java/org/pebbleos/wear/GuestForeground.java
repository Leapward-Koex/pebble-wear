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
import java.util.function.IntConsumer;

/** The launch event gives every built-in app the same ID. Ask the private guest console once. */
final class GuestForeground implements Closeable {
    static final int EVENT = 32;
    private static final byte[] QUERY = "\003app active\r".getBytes(StandardCharsets.US_ASCII);
    private static final int EXIT_SHELL = 4;
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(2);
    private enum Step { IDLE, ECHO, NAME, TYPE, VISIBILITY, BANK, COMPLETE, EXIT }

    private final LocalSocket socket;
    private final OutputStream output;
    private final IntConsumer report;
    private Step step = Step.IDLE;
    private long generation;
    private int answer;
    private boolean closed;

    GuestForeground(LocalSocket socket, IntConsumer report) throws IOException {
        this.socket = socket;
        this.report = report;
        socket.setSoTimeout(0);
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        output = socket.getOutputStream();
        Thread logger = new Thread(() -> readLog(reader), "Pebble-guest-log");
        logger.setDaemon(true);
        logger.start();
        Thread queries = new Thread(this::queryOnLaunch, "Pebble-guest-foreground");
        queries.setDaemon(true);
        queries.start();
    }

    synchronized void appChanged() {
        if (!closed) {
            generation++;
            report.accept(-1);
            notifyAll();
        }
    }

    private void readLog(BufferedReader reader) {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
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
            case NAME -> step = line.startsWith("app name: ") ? Step.TYPE : Step.COMPLETE;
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
            case COMPLETE -> {
                answer = -1;
                return false;
            }
            case EXIT -> {
                if (!line.endsWith("^D") || !"pebble> ".startsWith(line.substring(0, line.length() - 2))) {
                    answer = -1;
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

    private void queryOnLaunch() {
        long queried = 0;
        try {
            while (true) {
                synchronized (this) {
                    // Never associate a late reply with the next launch. Wait for the exit echo.
                    while (!closed && (generation == queried || step != Step.IDLE)) {
                        wait();
                    }
                    if (closed) {
                        return;
                    }
                }
                // The first app can start just before the launcher enables the console prompt.
                Thread.sleep(80);
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    queried = generation;
                    answer = -1;
                    step = Step.ECHO;
                }
                output.write(QUERY);
                long deadline = System.nanoTime() + TIMEOUT_NANOS;
                synchronized (this) {
                    if (!awaitStep(Step.COMPLETE, deadline)) {
                        answer = -1;
                    }
                    if (closed) {
                        return;
                    }
                    step = Step.EXIT;
                }
                output.write(EXIT_SHELL);
                synchronized (this) {
                    if (awaitStep(Step.IDLE, deadline) && queried == generation && answer != -1) {
                        report.accept(answer);
                    }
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
            report.accept(-1);
        }
        try {
            socket.close();
        } catch (IOException ignored) {}
    }
}
