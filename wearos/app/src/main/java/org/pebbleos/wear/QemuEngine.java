package org.pebbleos.wear;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;
import org.pebbleos.bridge.Wire;

/** Full Cortex-M guest; Android owns the child lifetime, display pacing and sleep. */
final class QemuEngine extends FirmwareEngine {
    final QemuCounters counters = new QemuCounters();
    private final Context context;
    private final Events events;
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService inputCommands = Executors.newSingleThreadExecutor();
    private final QemuInput input = new QemuInput();
    private final AtomicBoolean inputPosted = new AtomicBoolean();
    private final Map<Integer, IoAction> pending = new LinkedHashMap<>();
    private boolean flushPosted;
    private final Object displayGate = new Object();
    private boolean displayDirty = true;
    private long appFrameDeadline = -1; // guarded by displayGate
    private java.lang.Process child;
    private volatile QemuMonitor monitor;
    private volatile GuestForeground foreground;
    private QemuRpc rpc;
    private GuestDisplay display;
    private volatile boolean ready, parked, closed, desiredActive = true, wanted;
    private volatile boolean parking;
    private volatile boolean bootDrawn;
    private volatile int pid;
    private final CountDownLatch consoleClosed = new CountDownLatch(2);
    private final AtomicBoolean failing = new AtomicBoolean();
    private int frameInterval = 50; // guarded by displayGate
    private volatile short[] pcm = new short[0];
    private final java.util.concurrent.atomic.AtomicInteger frameFence = new java.util.concurrent.atomic.AtomicInteger();
    interface IoAction { void run() throws Exception; }
    QemuEngine(Context context, Events events) { this.context = context; this.events = events; }
    int childPid() { return pid; }
    GuestForeground console() { return foreground; }
    QemuMonitor qmp() { return monitor; }
    boolean diagnosticsReady() {
        return ready && desiredActive && !parking && !parked && !closed && child.isAlive();
    }
    private void fail(Exception error) {
        if (closed || !failing.compareAndSet(false, true)) return;
        // waitFor() and the RPC reader can beat the final serial output.
        if (child != null && !child.isAlive()) {
            try { consoleClosed.await(250, TimeUnit.MILLISECONDS); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if (closed) return;
        Log.e("PebbleFirmware", "ARM guest failure", error);
        events.log("ARM guest failure: " + Log.getStackTraceString(error));
        events.failed(error.getMessage() == null ? error.toString() : error.getMessage());
        close();
    }
    private void execute(IoAction action) {
        execute(commands, action);
    }
    private void execute(ExecutorService executor, IoAction action) {
        if (closed) return;
        try { executor.execute(() -> { if (!closed) try { action.run(); } catch (Exception e) { fail(e); } }); }
        catch (RejectedExecutionException ignored) {}
    }
    private void postInput() {
        if (!inputPosted.compareAndSet(false, true)) {
            return;
        }
        // A health-history upload or a slow serial reply must not delay buttons.
        execute(inputCommands, () -> {
            while (ready && !closed) {
                synchronized (displayGate) {
                    while (ready && parked && desiredActive && !closed) {
                        displayGate.wait();
                    }
                }
                synchronized (monitor) {
                    if (closed || parked || !input.sendNext(monitor)) {
                        break;
                    }
                }
            }
            inputPosted.set(false);
            if (!closed && (!parked || desiredActive) && input.hasPending()) {
                postInput();
            }
        });
    }
    private void send(int key, IoAction action) {
        synchronized (pending) {
            pending.put(key, action); // retain latest provider state while the guest sleeps
            if (!ready || parked || flushPosted) {
                return;
            }
            flushPosted = true;
        }
        execute(() -> {
            synchronized (pending) {
                flushPosted = false;
            }
            flush();
        });
    }
    private void flush() throws Exception {
        flush(false);
    }
    private void flush(boolean resumeBeforeHistory) throws Exception {
        if (!ready || parked) {
            return;
        }
        for (;;) {
            IoAction action;
            Integer key = null;
            synchronized (pending) {
                for (int candidate : pending.keySet()) {
                    if (!desiredActive && isHistory(candidate)) {
                        continue;
                    }
                    if (candidate != 10 || bootDrawn) {
                        key = candidate;
                        break;
                    }
                }
                if (key == null) {
                    return;
                }
                action = pending.remove(key);
            }
            if (resumeBeforeHistory && isHistory(key)) {
                // A long upload must never delay the guest's alarm and timer correction.
                command(13, new byte[0]);
                resumeBeforeHistory = false;
            }
            action.run();
        }
    }
    private static boolean isHistory(int key) {
        return key == 202 || key == 203;
    }
    private void command(int kind, byte[] data) throws IOException {
        if (!rpc.command(kind, data)) throw new IOException("Guest rejected host command " + kind);
    }
    private File asset(File directory, String name, JSONObject manifest, boolean persistent) throws Exception {
        File target = new File(directory, name);
        File parent = target.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create guest asset directory");
        if (persistent && target.isFile()) return target;
        String expected = manifest.getString(name);
        if (target.isFile() && sha256(target).equals(expected)) return target;
        File temporary = new File(directory, name + ".new");
        try (InputStream in = context.getAssets().open("guest/" + name);
             FileOutputStream out = new FileOutputStream(temporary)) {
            byte[] bytes = new byte[16384]; int count;
            while ((count = in.read(bytes)) >= 0) out.write(bytes, 0, count);
            out.getFD().sync();
        }
        if (!sha256(temporary).equals(expected)) throw new IOException("Guest asset hash mismatch: " + name);
        Files.move(temporary.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return target;
    }
    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[16384]; int n;
            while ((n = in.read(bytes)) >= 0) digest.update(bytes, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }
    static JSONObject guestManifest(Context context) throws IOException, JSONException {
        try (InputStream in = context.getAssets().open("guest/sha256.json")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) >= 0) {
                if (bytes.size() + count > 65536) {
                    throw new IOException("Oversize guest asset manifest");
                }
                bytes.write(buffer, 0, count);
            }
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }
    @Override void nativeStart(String unused, int worker) {
        execute(() -> {
            File directory = new File(context.getFilesDir(), "arm-guest-v1");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create guest storage");
            JSONObject manifest = guestManifest(context);
            File kernel = asset(directory, "pebbleos.elf", manifest, false);
            File flash = asset(directory, "flash.bin", manifest, true);
            asset(directory, "keymaps/en-us", manifest, false);
            File executable = new File(context.getApplicationInfo().nativeLibraryDir, "libpebbleqemu.so");
            if (!executable.canExecute()) throw new IOException("ARM emulator is not extracted from the APK");
            File qmp = new File(directory, "qmp"), host = new File(directory, "host"),
                 screen = new File(directory, "screen"), console = new File(directory, "console"),
                 pidfile = new File(directory, "pid");
            File sharedFrame = new File(directory, "framebuffer");
            for (File stale : new File[]{qmp, host, screen, console, pidfile, sharedFrame})
                if (stale.exists() && !stale.delete()) throw new IOException("Cannot clear stale guest socket");
            List<String> arguments = new ArrayList<>(List.of(executable.getAbsolutePath(),
                    "-L", directory.getAbsolutePath(),
                    "-machine", "pebble-gabbro", "-m", "16M", "-accel", "tcg,thread=single,tb-size=8",
                    "-kernel", kernel.getAbsolutePath(), "-drive", "if=mtd,format=raw,file=" + flash,
                    "-display", "none",
                    "-monitor", "none", "-qmp", "unix:" + qmp + ",server=on,wait=off",
                    "-serial", "null", "-serial", "tcp:" + Wire.LOOPBACK_HOST + ":" + WatchLink.FIRMWARE_PORT + ",server=on,wait=off",
                    "-serial", "unix:" + console + ",server=on,wait=off",
                    "-serial", "unix:" + host + ",server=on,wait=off",
                    "-rtc", "base=utc", "-pidfile", pidfile.getAbsolutePath(), "-S", "-no-reboot"));
            if (!BuildConfig.SHARED_FRAMEBUFFER) {
                arguments.addAll(List.of("-vnc", "unix:" + screen));
            }
            ProcessBuilder builder = new ProcessBuilder(arguments);
            if (BuildConfig.SHARED_FRAMEBUFFER) {
                display = new SharedDisplay(sharedFrame);
                builder.environment().put("PEBBLE_WEAR_SHARED_FRAME", sharedFrame.getAbsolutePath());
            }
            builder.directory(directory).redirectErrorStream(true);
            builder.environment().put("PEBBLE_WEAR_FAST_DISPLAY", "1");
            child = builder.start();
            log(child.getInputStream(), "QEMU: ");
            monitor = new QemuMonitor(qmp, child);
            pid = Integer.parseInt(new String(Files.readAllBytes(pidfile.toPath()), StandardCharsets.US_ASCII).trim());
            if (pid <= 1) throw new IOException("Invalid ARM emulator PID");
            rpc = new QemuRpc(QemuMonitor.connect(host, child), counters, new Events() {
                @Override public void frame() {}
                @Override public void request(int kind, int value) {
                    if (kind == QemuRpc.FRAME_READY) {
                        if (!bootDrawn) { bootDrawn = true; execute(QemuEngine.this::flush); }
                        markDisplayDirty();
                        return;
                    }
                    if (kind == 29) {
                        frameFence.set(value);
                        markDisplayDirty();
                        return;
                    }
                    if (kind == 21) {
                        ready = true;
                        synchronized (displayGate) { displayGate.notifyAll(); }
                        execute(() -> {
                            if (worker > 0) {
                                command(14, QemuRpc.ints(worker));
                            }
                            flush();
                            setActive(desiredActive, null);
                        });
                    }
                    if (kind == 22) {
                        GuestForeground current = foreground;
                        if (current != null) {
                            current.appChanged();
                        }
                        // Some apps paint their first complete view after the launch transition.
                        // Take one settled frame without turning on continuous polling.
                        synchronized (displayGate) {
                            appFrameDeadline = SystemClock.elapsedRealtime() + 300;
                            displayGate.notifyAll();
                        }
                    }
                    events.request(kind, value);
                }
            });
            LocalSocket logging = QemuMonitor.connect(console, child);
            foreground = new GuestForeground(logging, events::foreground, events::log, consoleClosed::countDown);
            if (!BuildConfig.SHARED_FRAMEBUFFER) display = new QemuDisplay(screen, child);
            Thread frames = new Thread(this::frames, "Pebble-guest-display");
            frames.setDaemon(true); frames.start();
            monitor.execute("cont", null);
            counters.resumed();
            if (BuildConfig.SHARED_FRAMEBUFFER && !sharedFrame.delete()) {
                Log.w("PebbleFirmware", "Could not unlink the private display mapping");
            }
            Thread watcher = new Thread(() -> {
                try { int code = child.waitFor(); if (!closed) fail(new IOException("ARM guest exited (" + code + ")")); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }, "Pebble-guest-lifetime");
            watcher.setDaemon(true); watcher.start();
        });
    }
    private void log(InputStream stream, String prefix) {
        Thread logger = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String message = prefix + line;
                    Log.d("PebbleFirmware", message);
                    events.log(message);
                }
            } catch (IOException ignored) {}
            finally { consoleClosed.countDown(); }
        }, "Pebble-guest-log");
        logger.setDaemon(true); logger.start();
    }
    private void markDisplayDirty() {
        synchronized (displayGate) {
            if (!displayDirty && wanted && !parked && ready) {
                displayGate.notifyAll();
            }
            displayDirty = true;
        }
    }
    private void frames() {
        try {
            long lastFrameStart = -1;
            while (!closed) {
                long frameStart = 0;
                synchronized (displayGate) {
                    while (!closed) {
                        if (!wanted || parked || !ready) { displayGate.wait(); continue; }
                        long now = SystemClock.elapsedRealtime();
                        if (appFrameDeadline >= 0 && now >= appFrameDeadline) {
                            appFrameDeadline = -1;
                            displayDirty = true;
                        }
                        if (!displayDirty) {
                            if (appFrameDeadline < 0) displayGate.wait();
                            else displayGate.wait(Math.max(1, appFrameDeadline - now));
                            continue;
                        }
                        long remaining = lastFrameStart < 0 ? 0 : lastFrameStart + frameInterval - now;
                        if (remaining > 0) { displayGate.wait(remaining); continue; }
                        frameStart = now;
                        displayDirty = false;
                        break;
                    }
                }
                if (closed) return;
                int fence = frameFence.getAndSet(0);
                if (!display.update()) {
                    if (fence != 0) frameFence.compareAndSet(0, fence);
                    synchronized (displayGate) {
                        displayDirty = true;
                        // A concurrent guest write prevented a stable read. Retry without spending a frame.
                        if (!closed && wanted && !parked) {
                            displayGate.wait(1);
                        }
                    }
                    continue;
                }
                lastFrameStart = frameStart;
                events.frame();
                if (fence != 0) events.request(29, fence);
            }
        } catch (Exception e) { fail(e); }
    }
    @Override void framesWanted(boolean value) {
        wanted = value; synchronized (displayGate) { if (value) displayDirty = true; displayGate.notifyAll(); }
    }
    @Override void frameInterval(int milliseconds) {
        synchronized (displayGate) {
            frameInterval = Math.max(RenderPolicy.MIN_INTERVAL_MS, Math.min(1000, milliseconds));
            displayGate.notifyAll();
        }
    }
    private void setActive(boolean active, Integer refreshToken) throws Exception {
        if (!ready || closed || active != desiredActive) {
            return;
        }
        if (!active) {
            if (!parked) {
                synchronized (monitor) {
                    // The power command can overtake a release waiting on the input worker.
                    while (!desiredActive && input.hasPending()) {
                        input.sendNext(monitor);
                    }
                    if (desiredActive || closed) {
                        return;
                    }
                    parking = true;
                    input.releaseHeld(monitor);
                    monitor.execute("stop", null); // freeze virtual time before stopping host threads
                    android.os.Process.sendSignal(pid, 19); // SIGSTOP
                    counters.parked();
                    parked = true;
                    parking = false;
                }
                events.request(20, 1);
            }
            return;
        }
        boolean resuming = parked;
        if (resuming) {
            if (!child.isAlive()) {
                throw new IOException("ARM guest exited while parked");
            }
            synchronized (monitor) {
                android.os.Process.sendSignal(pid, 18); // SIGCONT
                monitor.execute("cont", null);
                counters.resumed();
                parked = false;
            }
            synchronized (displayGate) { displayGate.notifyAll(); }
            // Guest command 11 already performs all the timer and alarm work of 13.
            if (refreshToken == null) {
                command(13, new byte[0]);
            }
        }
        flush(resuming && refreshToken != null);
        if (refreshToken != null) {
            command(11, QemuRpc.ints(refreshToken));
        }
        if (resuming) {
            events.request(20, 0);
        }
    }
    @Override void nativeSetActive(boolean value) {
        desiredActive = value;
        if (!value) {
            input.stopInput(parked);
            synchronized (displayGate) { displayGate.notifyAll(); }
        }
        execute(() -> setActive(value, null));
    }
    @Override void activateAndRefresh(int token) {
        desiredActive = true;
        execute(() -> setActive(true, token));
    }
    @Override boolean nativeReady() { return ready && !closed; }
    @Override boolean nativeIsParked() { return parked || closed; }
    @Override long nativeCopyFrame(Bitmap bitmap) { return display == null ? 0 : display.copy(bitmap); }
    @Override long copyFrame(Bitmap scratch, java.nio.ByteBuffer destination, long previous) {
        if (display instanceof SharedDisplay shared) return shared.copy(destination, previous);
        return super.copyFrame(scratch, destination, previous);
    }
    @Override void nativeCapabilities(int flags) { send(1, () -> command(1, QemuRpc.ints(flags))); }
    @Override void nativeSnapshot(int[] battery, long[] values, long[] times, int offset, boolean clock24) {
        if (battery.length != 5 || values.length != 300 || times.length != 300) return;
        send(2, () -> {
            ByteBuffer snapshot = ByteBuffer.allocate(4832).order(ByteOrder.LITTLE_ENDIAN);
            for (int value : battery) {
                snapshot.putInt(value);
            }
            snapshot.putInt(offset).putInt(clock24 ? 1 : 0).putInt(0);
            for (long value : values) {
                snapshot.putLong(value);
            }
            for (long time : times) {
                snapshot.putLong(time);
            }
            command(2, snapshot.array());
        });
    }
    @Override void nativeAccel(long time, int x, int y, int z, int tap) {
        if (parked || !ready) return;
        byte[] bytes = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putLong(time)
                .putInt(x).putInt(y).putInt(z).putInt(tap).array();
        execute(() -> { if (!parked) command(3, bytes); });
    }
    @Override void nativeCompass(int heading, int status) { send(4, () -> command(4, QemuRpc.ints(heading, status))); }
    @Override void nativeCapture(short[] samples, int count) {
        if (parked || !ready || count < 0 || count > Math.min(samples.length, 1024)) return;
        ByteBuffer b = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) b.putShort(samples[i]);
        execute(() -> { if (!parked) command(5, b.array()); });
    }
    @Override int nativePlayback(short[] samples) {
        if (parked || !ready) return 0;
        short[] result = pcm; pcm = new short[0];
        execute(() -> { if (!parked) { short[] data = new short[512]; int n = rpc.playback(data); pcm = Arrays.copyOf(data, n); } });
        int n = Math.min(samples.length, result.length); System.arraycopy(result, 0, samples, 0, n); return n;
    }
    private void spans(int command, long[] spans, int width) {
        if (spans != null && (spans.length % width != 0 || spans.length / width > 256)) return;
        send(command, () -> {
            int count = spans == null ? 0 : spans.length;
            ByteBuffer payload = ByteBuffer.allocate(8 + count * Long.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            payload.putInt(spans == null ? 0 : 1).putInt(0);
            if (spans != null) {
                payload.asLongBuffer().put(spans);
            }
            command(command, payload.array());
        });
    }
    @Override void nativeSleep(long[] spans) { spans(6, spans, 2); }
    @Override void nativeWorkouts(long[] spans) { spans(7, spans, 3); }
    @Override void nativeHeartHistory(long[] rows) { if (rows != null && rows.length <= 86400 && rows.length % 2 == 0) send(202, () -> rpc.upload(2, QemuRpc.longs(rows))); }
    @Override void nativeStepHistory(long[] rows) { if (rows != null && rows.length <= 129600 && rows.length % 3 == 0) send(203, () -> rpc.upload(3, QemuRpc.longs(rows))); }
    @Override void nativeRestoreSnooze(int id) { send(9, () -> command(9, QemuRpc.ints(id))); }
    @Override void nativeLaunch(int id) { send(10, () -> command(10, QemuRpc.ints(id))); }
    @Override void idleWatchface(int token) {
        execute(() -> { if (ready && !parked) command(16, QemuRpc.ints(token)); });
    }
    @Override void nativeRefresh(int token) { execute(() -> { if (!parked && ready) command(11, QemuRpc.ints(token)); }); }
    @Override void nativeStopWorker() { send(12, () -> command(12, new byte[0])); }
    @Override void nativeKey(int key, boolean down) {
        if (ready && desiredActive && !closed && key >= 0 && key <= 3) {
            input.key(key, down);
            postInput();
        }
    }
    @Override void nativeTouch(boolean down, int horizontal, int vertical) {
        if (ready && desiredActive && !closed) {
            input.touch(down, horizontal, vertical);
            postInput();
        }
    }
    @Override boolean nativeInstall(byte[] archive) {
        if (!ready || parked || archive.length < 4 || archive.length > 8 * 1024 * 1024) return false;
        execute(() -> { if (!rpc.upload(1, archive)) events.request(23, 0); }); return true;
    }
    boolean snapshotFlash(ParcelFileDescriptor target) {
        try (var destination = new ParcelFileDescriptor.AutoCloseOutputStream(target)) {
            return withStoppedGuest(destination);
        } catch (IOException failed) {
            return false;
        }
    }

    boolean stopForRestore() {
        return withStoppedGuest(null);
    }

    private boolean withStoppedGuest(OutputStream snapshot) {
        Future<Boolean> result = null;
        try {
            result = commands.submit(() -> {
                if (closed || !ready || !child.isAlive()) {
                    return false;
                }
                synchronized (monitor) {
                    // Parking already waits for QMP stop (including block drain) before SIGSTOP.
                    boolean resume = !parked;
                    if (resume) {
                        runMonitorCommand("stop");
                    }
                    if (snapshot == null) {
                        close();
                        return true;
                    }
                    try {
                        Files.copy(new File(context.getFilesDir(), "arm-guest-v1/flash.bin").toPath(), snapshot);
                        return !closed && child.isAlive();
                    } finally {
                        if (resume && !closed) {
                            runMonitorCommand("cont");
                        }
                    }
                }
            });
            if (!result.get(20, TimeUnit.SECONDS)) {
                return false;
            }
            return snapshot != null || child.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RejectedExecutionException | TimeoutException failed) {
            Log.w("PebbleFirmware", "Could not pause Pebble for backup", failed);
        } finally {
            if (result != null) {
                result.cancel(false);
            }
        }
        return false;
    }

    private void runMonitorCommand(String action) throws IOException {
        try {
            monitor.execute(action, null);
        } catch (IOException failed) {
            fail(failed);
            throw failed;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true; ready = false;
        counters.stopped();
        input.close();
        if (foreground != null) {
            foreground.close();
        }
        synchronized (displayGate) { displayGate.notifyAll(); }
        if (child != null) child.destroyForcibly();
        for (Closeable stream : new Closeable[]{display, rpc, monitor}) if (stream != null) try { stream.close(); } catch (IOException ignored) {}
        inputCommands.shutdownNow();
        commands.shutdownNow();
        synchronized (pending) { pending.clear(); }
    }
}
