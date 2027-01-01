package org.pebbleos.wear;

import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.RemoteException;
import android.util.Log;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.wearable.*;
import org.pebbleos.bridge.AlertOptions;
import org.pebbleos.bridge.AmbientStyle;
import org.pebbleos.bridge.PebbleNotifications;
import org.pebbleos.bridge.SppStream;
import org.pebbleos.bridge.BackupWire;
import org.pebbleos.bridge.DiagnosticWire;
import org.pebbleos.bridge.UsageTotals;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.UpdateWire;
import org.pebbleos.bridge.Wire;
import org.pebbleos.wear.PassiveDiagnostics.LinkEvent;
import java.io.*;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.*;

/** Data Layer does Bluetooth/Wi-Fi reconnection; a protocol frame grants a short wake lease. */
public final class WatchLink extends WearableListenerService {
    // A parked copy of the original watch app still owns its emulator socket.
    static final int FIRMWARE_PORT = BuildConfig.FULL_EMULATION ? 12345 : Wire.PORT;
    private static final ExecutorService io = Executors.newCachedThreadPool();
    private static final ExecutorService options = Executors.newSingleThreadExecutor();
    private static final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private static final Set<Runnable> links = ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicBoolean importing = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean connected = new java.util.concurrent.atomic.AtomicBoolean();
    static void closeAll() {
        for (Runnable close : links) close.run();
        for (Socket socket : sockets) try { socket.close(); } catch (IOException ignored) {}
    }
    @Override public Task<byte[]> onRequest(String nodeId, String path, byte[] bytes) {
        if (!WatchOptions.PATH.equals(path) || bytes == null || bytes.length > 16 * 1024) {
            return null;
        }
        return Tasks.call(options, () -> {
            DataMap request = DataMap.fromByteArray(bytes);
            String command = request.getString(WatchOptions.COMMAND, "");
            if (BuildConfig.FULL_EMULATION && (DiagnosticWire.PHONE_WAKE_START.equals(command)
                    || DiagnosticWire.PHONE_WAKE_STATUS.equals(command) || DiagnosticWire.PHONE_WAKE_CANCEL.equals(command))) {
                var sample = DiagnosticWire.PHONE_WAKE_CANCEL.equals(command) ? null : PhoneWakeSession.Sample.read(this);
                return PassiveDiagnostics.phoneWakeTest(this, nodeId, request, connected.get(), sample).toByteArray();
            }
            if (BuildConfig.FULL_EMULATION && (DiagnosticWire.MOTION_START.equals(command)
                    || DiagnosticWire.MOTION_STATUS.equals(command) || DiagnosticWire.MOTION_CANCEL.equals(command))) {
                return MotionDiagnostics.handle(nodeId, request).toByteArray();
            }
            if (AlertOptions.DEMO.equals(command) && !WatchBackups.restoring()) {
                return WatchAlerts.demo(this, nodeId).toByteArray();
            }
            DataMap reply = applyOptions(this, request);
            if (reply.containsKey(AlertOptions.MODE)) {
                reply.putStringArrayList(AlertOptions.RECENT, WatchAlerts.recentApps(nodeId));
            }
            return reply.toByteArray();
        });
    }

    static synchronized DataMap applyOptions(android.content.Context context, DataMap request) throws IOException {
        var prefs = context.getSharedPreferences(RuntimeService.PREFS, MODE_PRIVATE);
        var runtime = RuntimeBridge.INSTANCE;
        String command = request.getString(WatchOptions.COMMAND, "");
        if (WatchBackups.restoring() && !"read".equals(command)) {
            throw new IOException("Watch restore in progress");
        }
        switch (command) {
            case "read" -> {
                if (request.getBoolean(UsageTotals.PAYLOAD, false)) {
                    return PassiveDiagnostics.read(context, false);
                }
            }
            case UsageTotals.RESET -> {
                return PassiveDiagnostics.read(context, true);
            }
            case DiagnosticWire.BEGIN, DiagnosticWire.END -> {
                return diagnostics(context, DiagnosticWire.END.equals(command));
            }
            case WatchOptions.CURRENT_LOG -> {
                DataMap reply = new DataMap();
                reply.putString(WatchOptions.CURRENT_LOG, runtime.currentLog());
                return reply;
            }
            case WatchOptions.CRASH_REPORTS, WatchOptions.CLEAR_CRASH_REPORTS -> {
                // Recovery can be blocked. Read reports without starting the guest or the relay.
                var directory = context.getNoBackupFilesDir().toPath();
                if (WatchOptions.CLEAR_CRASH_REPORTS.equals(command)) CrashReports.clear(directory);
                DataMap reply = new DataMap();
                reply.putStringArrayList(WatchOptions.CRASH_REPORTS, CrashReports.read(directory));
                return reply;
            }
            case WatchOptions.CONNECTION -> {
                boolean enabled = request.getBoolean(WatchOptions.CONNECTION);
                RuntimeService.enable(context, enabled);
                if (enabled) WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
            }
            case WatchOptions.REVIEW_PERMISSIONS -> WatchPermissions.queue(context, WatchPermissions.REVIEW);
            case WatchOptions.REVIEW_UPDATE -> WatchUpdates.requestReview(context);
            case WatchOptions.DISPLAY -> {
                String mode = request.getString(WatchOptions.DISPLAY);
                if (!WatchOptions.validDisplay(mode)) throw new IllegalArgumentException("Unknown display mode");
                prefs.edit().putString(WatchOptions.DISPLAY, mode).apply();
                if (runtime.started()) runtime.renderPolicyChanged();
            }
            case AlertOptions.MODE, AlertOptions.VIBRATION, AlertOptions.RAISE, AlertOptions.DND,
                    AlertOptions.DISMISS, AlertOptions.WEAR_APPS -> {
                AlertPreferences.apply(prefs, request);
                if (AlertOptions.MODE.equals(command)) {
                    if (AlertOptions.HYBRID.equals(request.getString(command))) {
                        WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
                    } else {
                        HybridAlerts.clear(context);
                    }
                }
                WatchAlerts.refresh();
            }
            case WatchOptions.APPEARANCE -> DisplayProfiles.apply(prefs, request);
            case WatchOptions.LAUNCHER_LAYOUT -> {
                if (!(request.get(command) instanceof String layout) || !WatchOptions.validLauncherLayout(layout)) {
                    throw new IllegalArgumentException("Invalid app launcher layout");
                }
                prefs.edit().putString(command, layout).apply();
            }
            case WatchOptions.GESTURE_UP, WatchOptions.GESTURE_DOWN -> {
                String gesture = request.getString(command);
                if (!WatchOptions.validGesture(gesture)) {
                    throw new IllegalArgumentException("Invalid gesture");
                }
                prefs.edit().putString(command, gesture).apply();
            }
            case WatchOptions.SCALING, WatchOptions.COLOUR -> {
                if (!(request.get(command) instanceof String value) ||
                        !(WatchOptions.SCALING.equals(command) ? WatchOptions.validScaling(value)
                                : WatchOptions.validColour(value))) {
                    throw new IllegalArgumentException("Unknown " + command);
                }
                prefs.edit().putString(command, value).apply();
            }
            case WatchOptions.SPACING -> {
                if (!(request.get(command) instanceof Integer spacing) || !WatchOptions.validSpacing(spacing)) {
                    throw new IllegalArgumentException("Unknown pixel spacing");
                }
                prefs.edit().putInt(command, spacing).apply();
            }
            case AmbientStyle.KEY -> AmbientPreferences.apply(prefs, request);
            case WatchOptions.AOD_MODE -> {
                String mode = request.getString(command);
                if (!WatchOptions.validAodMode(mode)) {
                    throw new IllegalArgumentException("Unknown always-on display mode");
                }
                prefs.edit().putString(command, mode).apply();
            }
            case WatchOptions.AOD_DATE, WatchOptions.AOD_BATTERY, WatchOptions.TOUCH_ONLY, WatchOptions.FREQUENT_APPS -> {
                if (!(request.get(command) instanceof Boolean enabled)) {
                    throw new IllegalArgumentException("Expected a boolean watch setting");
                }
                prefs.edit().putBoolean(command, enabled).apply();
            }
            case WatchOptions.RUNNING_APPS -> {
                var names = request.getStringArrayList(command);
                if (names == null || names.size() > WatchOptions.MAX_RUNNING_APPS
                        || !names.stream().allMatch(DisplayProfiles::validName)) {
                    throw new IllegalArgumentException("Invalid Pebble app selection");
                }
                prefs.edit().putStringSet(command, new java.util.HashSet<>(names)).apply();
                runtime.sleepOptionsChanged();
            }
            case WatchOptions.ADAPTIVE_MOTION -> {
                if (!BuildConfig.FULL_EMULATION || !(request.get(command) instanceof Boolean enabled)) {
                    throw new IllegalArgumentException("Invalid motion setting");
                }
                if (prefs.getBoolean(command, WatchOptions.DEFAULT_ADAPTIVE_MOTION) != enabled) {
                    prefs.edit().putBoolean(command, enabled).apply();
                    runtime.adaptiveMotion(enabled);
                }
            }
            case WatchOptions.ADAPTIVE_SLEEP -> {
                if (!(request.get(command) instanceof Boolean enabled)) {
                    throw new IllegalArgumentException("Invalid sleep setting");
                }
                prefs.edit().putBoolean(command, enabled).apply();
                runtime.adaptiveSleep(enabled);
            }
            case WatchOptions.KEEP_RUNNING -> {
                boolean keep = request.getBoolean(WatchOptions.KEEP_RUNNING);
                prefs.edit().putBoolean(WatchOptions.KEEP_RUNNING, keep).apply();
                runtime.sleepOptionsChanged();
            }
            case "pause" -> GuestSessionService.pause(context);
            case "stopWorker" -> runtime.stopWorker();
            case "restart" -> {
                runtime.start(context);
                runtime.retry();
            }
            case "clearHealth" -> {
                try (HealthStore store = new HealthStore(context)) { store.clear(); }
                HostServices.changed();
            }
            default -> throw new IllegalArgumentException("Unknown watch option");
        }
        DataMap reply = new DataMap();
        if (BuildConfig.FULL_EMULATION) {
            reply.putInt(DiagnosticWire.SCHEMA, DiagnosticWire.VERSION);
            reply.putBoolean(DiagnosticWire.MOTION_TEST, true);
            reply.putBoolean(DiagnosticWire.PHONE_WAKE_TEST, true);
            reply.putInt(BackupWire.SCHEMA, BackupWire.VERSION);
            reply.putString(WatchOptions.ACTIVE_APP, prefs.getString(WatchOptions.ACTIVE_APP, ""));
            reply.putBoolean(WatchOptions.ADAPTIVE_SLEEP, prefs.getBoolean(WatchOptions.ADAPTIVE_SLEEP, false));
            reply.putBoolean(WatchOptions.ADAPTIVE_MOTION,
                    prefs.getBoolean(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION));
            reply.putStringArrayList(WatchOptions.RUNNING_APPS,
                    new java.util.ArrayList<>(prefs.getStringSet(WatchOptions.RUNNING_APPS, Set.of())));
        }
        reply.putInt(WatchOptions.WATCH_VERSION_CODE, BuildConfig.VERSION_CODE);
        reply.putString(WatchOptions.WATCH_VERSION_NAME, BuildConfig.VERSION_NAME);
        reply.putInt(WatchOptions.STAGED_VERSION_CODE, WatchUpdates.stagedVersion(context));
        reply.putString(WatchOptions.RUNTIME_STATE, runtime.runtimeState());
        reply.putString(WatchOptions.GESTURE_UP, prefs.getString(WatchOptions.GESTURE_UP, WatchOptions.DEFAULT_GESTURE_UP));
        reply.putString(WatchOptions.GESTURE_DOWN, prefs.getString(WatchOptions.GESTURE_DOWN, WatchOptions.DEFAULT_GESTURE_DOWN));
        reply.putString(WatchOptions.LAUNCHER_LAYOUT,
                prefs.getString(WatchOptions.LAUNCHER_LAYOUT, WatchOptions.DEFAULT_LAUNCHER_LAYOUT));
        reply.putBoolean(WatchOptions.FREQUENT_APPS,
                prefs.getBoolean(WatchOptions.FREQUENT_APPS, WatchOptions.DEFAULT_FREQUENT_APPS));
        reply.putString(WatchOptions.ACTIVE_FACE, prefs.getString(WatchOptions.ACTIVE_FACE, ""));
        reply.putDataMap(WatchOptions.PROFILES, DisplayProfiles.all(prefs));
        var metrics = context.getResources().getDisplayMetrics();
        reply.putInt(WatchOptions.PANEL_SIZE, Math.min(metrics.widthPixels, metrics.heightPixels));
        reply.putInt(WatchOptions.SPACING_LIMIT, WatchOptions.MAX_SPACING);
        reply.putBoolean(WatchOptions.TOUCH_ONLY, prefs.getBoolean(WatchOptions.TOUCH_ONLY, WatchOptions.DEFAULT_TOUCH_ONLY));
        reply.putString(WatchOptions.DISPLAY, prefs.getString(WatchOptions.DISPLAY, RenderPolicy.DEFAULT_MODE));
        reply.putAll(DisplayProfiles.read(prefs, ""));
        AlertPreferences.reply(prefs, reply);
        reply.putBoolean(AlertOptions.HYBRID_READY, HybridAlerts.ready(context));
        reply.putString(WatchOptions.AOD_MODE, prefs.getString(WatchOptions.AOD_MODE, WatchOptions.DEFAULT_AOD_MODE));
        reply.putBoolean(WatchOptions.AOD_DATE, prefs.getBoolean(WatchOptions.AOD_DATE, WatchOptions.DEFAULT_AOD_DATE));
        reply.putBoolean(WatchOptions.AOD_BATTERY, prefs.getBoolean(WatchOptions.AOD_BATTERY, WatchOptions.DEFAULT_AOD_BATTERY));
        AmbientPreferences.reply(prefs, reply);
        reply.putBoolean(WatchOptions.KEEP_RUNNING, GuestSessionService.keepRunning(context));
        reply.putBoolean(WatchOptions.CONNECTION, RuntimeService.enabled(context));
        return reply;
    }
    static DataMap diagnostics(android.content.Context context, boolean ending) throws IOException {
        DataMap reply;
        try {
            reply = DataMap.fromBundle(RuntimeBridge.INSTANCE.batteryDiagnostics(ending));
        } catch (RemoteException disconnected) {
            throw new IOException("Emulator disconnected during diagnostics", disconnected);
        }
        reply.putInt(DiagnosticWire.SCHEMA, DiagnosticWire.VERSION);
        reply.putInt(WatchOptions.WATCH_VERSION_CODE, BuildConfig.VERSION_CODE);
        var prefs = context.getSharedPreferences(RuntimeService.PREFS, MODE_PRIVATE);
        reply.putString(WatchOptions.DISPLAY, prefs.getString(WatchOptions.DISPLAY, RenderPolicy.DEFAULT_MODE));
        reply.putString(WatchOptions.AOD_MODE, prefs.getString(WatchOptions.AOD_MODE, WatchOptions.DEFAULT_AOD_MODE));
        if (BuildConfig.FULL_EMULATION) {
            reply.putBoolean(WatchOptions.ADAPTIVE_MOTION,
                    prefs.getBoolean(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION));
        }
        PowerManager power = context.getSystemService(PowerManager.class);
        reply.putInt(DiagnosticWire.THERMAL, power.getCurrentThermalStatus());
        reply.putBoolean(DiagnosticWire.SAVER, power.isPowerSaveMode());
        BatteryManager battery = context.getSystemService(BatteryManager.class);
        int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (level >= 0 && level <= 100) {
            reply.putInt(DiagnosticWire.BATTERY, level);
        }
        reply.putBoolean(DiagnosticWire.CHARGING, battery.isCharging());
        return reply;
    }

    @Override public void onDataChanged(DataEventBuffer events) {
        for(DataEvent event:events) if(event.getType()==DataEvent.TYPE_DELETED && "/pebble/health/v2".equals(event.getDataItem().getUri().getPath())) {
            try(HealthStore store=new HealthStore(this)) { store.clearLegacyPhone(); } HostServices.changed();
        }
        for (DataEvent event : events) if ("/pebble/health/v3".equals(event.getDataItem().getUri().getPath())) {
            if (event.getType() == DataEvent.TYPE_DELETED) {
                try (HealthStore store = new HealthStore(this)) { store.clearPhone(); }
                HostServices.changed(); continue;
            }
            if (event.getType() != DataEvent.TYPE_CHANGED) continue;
            try {
                DataMap map = DataMapItem.fromDataItem(event.getDataItem()).getDataMap();
                if (map.getLong("schema") != 3) continue;
                if(map.getBoolean("clear")) {
                    try(HealthStore store=new HealthStore(this)) { store.clearPhoneAt(map.getLong("synced")); }
                    HostServices.changed();continue;
                }
                long[] heart=null;
                if(map.getBoolean("heartAllowed")) {
                    var asset=Tasks.await(Wearable.getDataClient(this).getFdForAsset(map.getAsset("heart")),10,TimeUnit.SECONDS);
                    try (InputStream input=asset.getInputStream()) { heart=org.pebbleos.bridge.HistoryCodec.decode(input); }
                    finally { asset.release(); }
                }
                long[] steps=null;
                if(map.getBoolean("stepsAllowed")) {
                    var asset=Tasks.await(Wearable.getDataClient(this).getFdForAsset(map.getAsset("steps")),10,TimeUnit.SECONDS);
                    try(InputStream input=asset.getInputStream()) {steps=org.pebbleos.bridge.StepIntervals.decode(input);}finally{asset.release();}
                }
                try (HealthStore store = new HealthStore(this)) {
                    store.replacePhone(map.getString("source"), map.getStringArrayList("days"),
                        map.getLongArray("values"), map.getLongArray("observed"),
                        map.getBoolean("sleepAllowed") ? map.getLongArray("sleep") : null, map.getLong("synced"), map.getString("zone"), map.getBoolean("workoutsAllowed") ? map.getLongArray("workouts") : null, heart, steps);
                }
                HostServices.changed();
            } catch (Exception error) { Log.w("PebbleHealth", "Rejected invalid phone snapshot", error); }
        }
    }
    @Override public void onChannelOpened(ChannelClient.Channel channel) {
        if (BackupWire.PATH.equals(channel.getPath())) {
            WatchBackups.receive(getApplicationContext(), channel, io);
            return;
        }
        if (WatchBackups.restoring()) {
            Wearable.getChannelClient(this).close(channel);
            return;
        }
        if (UpdateWire.PATH.equals(channel.getPath())) {
            WatchUpdates.receive(getApplicationContext(), channel, io);
            return;
        }
        if (Wire.INSTALL_PATH.equals(channel.getPath()) && RuntimeService.enabled(this)) {
            if (importing.compareAndSet(false,true)) io.execute(() -> install(channel));
            else Wearable.getChannelClient(this).close(channel);
            return;
        }
        if (!Wire.PATH.equals(channel.getPath()) || !RuntimeService.enabled(this)) {
            Wearable.getChannelClient(this).close(channel); return;
        }
        if (!connected.compareAndSet(false, true)) { Wearable.getChannelClient(this).close(channel); return; }
        io.execute(() -> connect(channel));
    }
    private void install(ChannelClient.Channel channel) {
        ChannelClient client = Wearable.getChannelClient(this);
        Runnable close = () -> client.close(channel); links.add(close);
        android.os.Handler deadlineHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        deadlineHandler.postDelayed(close,Wire.STARTUP_WAIT_MS + 150_000L);
        try (DataInputStream in = new DataInputStream(Tasks.await(client.getInputStream(channel),10,TimeUnit.SECONDS));
             DataOutputStream out = new DataOutputStream(Tasks.await(client.getOutputStream(channel),10,TimeUnit.SECONDS));
             TransferLedger ledger = new TransferLedger(this)) {
            String id = in.readUTF(), sha = in.readUTF(); long length = in.readLong();
            java.util.UUID.fromString(id);
            if (!sha.matches("[0-9a-f]{64}") || length < 4 || length > 8*1024*1024) throw new IOException("Invalid transfer");
            boolean done = ledger.completed(id,sha);
            if (done) { out.writeLong(-1); out.writeBoolean(true); out.writeUTF("Already installed"); out.flush(); return; }
            PartialTransfer partial=new PartialTransfer(this,id,sha,length);
            out.writeLong(partial.offset()); out.flush();
            partial.receive(in);
            byte[] archive=partial.verified();
            RuntimeBridge runtime = awaitFirmware(LinkEvent.INSTALL);
            var installed = runtime.installAsync(archive);
            boolean success = false;
            long deadline = android.os.SystemClock.elapsedRealtime()+120000;
            while (android.os.SystemClock.elapsedRealtime()<deadline) {
                try (RuntimeBridge.EventLease lease = runtime.scopedLease(20_000)) {
                    success = installed.get(15,TimeUnit.SECONDS);
                    break;
                }
                catch (TimeoutException waiting) { if (!RuntimeService.enabled(this)) break; }
            }
            if (success) { ledger.complete(id,sha); partial.discard(); }
            out.writeBoolean(success); out.writeUTF(success ? "Installed" : "Install failed or timed out"); out.flush();
        } catch (Exception error) { Log.w("PebbleTransfer","Transfer ended: " + error.getClass().getSimpleName()); }
        finally { deadlineHandler.removeCallbacks(close); links.remove(close); client.close(channel); importing.set(false); }
    }
    private RuntimeBridge awaitFirmware(LinkEvent event) throws IOException, InterruptedException {
        RuntimeBridge runtime = RuntimeBridge.INSTANCE;
        runtime.start(this);
        boolean first = true;
        long deadline = android.os.SystemClock.elapsedRealtime() + Wire.STARTUP_WAIT_MS;
        while (RuntimeService.enabled(this)) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (now >= deadline) break;
            long renewAt = Math.min(deadline, now + 25_000);
            if (first) {
                PassiveDiagnostics.link(event, runtime.nativeIsParked());
                first = false;
            } else if (runtime.nativeIsParked()) {
                PassiveDiagnostics.trigger(UsageTotals.Metric.PHONE_WAKES);
            }
            try (RuntimeBridge.EventLease lease = runtime.scopedLease(30_000)) {
                while (RuntimeService.enabled(this) && android.os.SystemClock.elapsedRealtime() < renewAt) {
                    if (runtime.nativeReady() && !runtime.nativeIsParked()) {
                        runtime.lease(1500);
                        return runtime;
                    }
                    Thread.sleep(100);
                }
            }
        }
        throw new IOException("Pebble could not start. Open it on your watch and try again.");
    }

    // The guest has one serial connection. Never open a second socket alongside a phone relay.
    static String standaloneDemo(boolean vibrate) throws IOException {
        if (!connected.compareAndSet(false, true)) return "The Pebble link is starting. Try again shortly.";
        try (Socket socket = new Socket(Wire.LOOPBACK_HOST, FIRMWARE_PORT)) {
            socket.setSoTimeout(4000);
            var runtime = RuntimeBridge.INSTANCE;
            var output = socket.getOutputStream();
            int token = ThreadLocalRandom.current().nextInt(65536);
            Wire.Frame demo = PebbleNotifications.demo(token);
            runtime.recordPhoneFrame(true, demo);
            runtime.grantIncomingTime(null, demo, false);
            new Wire.Frame(3, new byte[]{1}).write(output);
            try {
                if (!vibrate) runtime.mutedNotification();
                (vibrate ? demo : PebbleNotifications.muted(demo)).write(output);
                long end = android.os.SystemClock.elapsedRealtime() + 4000;
                Wire.Frame reply = SppStream.readUntil(socket.getInputStream(), frame -> {
                    if (android.os.SystemClock.elapsedRealtime() >= end) throw new IOException("Demo timeout");
                    return PebbleNotifications.ackStatus(frame, token) >= 0;
                });
                if (reply == null) throw new IOException("Demo not confirmed");
                return WatchAlerts.result(PebbleNotifications.ackStatus(reply, token));
            } finally {
                new Wire.Frame(3, new byte[]{0}).write(output);
            }
        } finally {
            connected.set(false);
        }
    }

    private void connect(ChannelClient.Channel channel) {
        ChannelClient client = Wearable.getChannelClient(this);
        Runnable close = () -> client.close(channel);
        links.add(close);
        try {
            if (!RuntimeService.enabled(this)) return;
            RuntimeBridge runtime = awaitFirmware(LinkEvent.SETUP);
            try (Socket socket = new Socket(Wire.LOOPBACK_HOST, FIRMWARE_PORT);
                 InputStream incoming = Tasks.await(client.getInputStream(channel), 10, TimeUnit.SECONDS);
                 OutputStream outgoing = Tasks.await(client.getOutputStream(channel), 10, TimeUnit.SECONDS)) {
                sockets.add(socket); socket.setTcpNoDelay(true);
                new Wire.Frame(Wire.HELLO,new byte[]{Wire.VERSION}).write(outgoing);
                OutputStream firmware = socket.getOutputStream();
                new Wire.Frame(3, new byte[]{1}).write(firmware);
                try (var alerts = new WatchAlerts(this, channel.getNodeId(), firmware, outgoing, io, close)) {
                    Future<?> send = io.submit(() -> {
                        try {
                            SppStream.pump(socket.getInputStream(), alerts::fromWatch);
                        } catch (IOException ignored) {
                        } finally {
                            client.close(channel);
                            try { socket.close(); } catch (IOException ignored) {}
                        }
                    });
                    try {
                        SppStream.pump(incoming, alerts.session::fromPhone);
                    } finally {
                        send.cancel(true);
                    }
                } finally {
                    PassiveDiagnostics.link(LinkEvent.CLOSE, runtime.nativeIsParked());
                    runtime.phoneDisconnected();
                    try { new Wire.Frame(3, new byte[]{0}).write(firmware); } catch (IOException ignored) {}
                    sockets.remove(socket);
                }
            }
        } catch (Exception error) { Log.w("PebbleLink", "Phone link closed", error); }
        finally { links.remove(close); client.close(channel); connected.set(false); }
    }
}
