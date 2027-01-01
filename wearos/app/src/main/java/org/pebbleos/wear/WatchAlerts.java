package org.pebbleos.wear;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.pebbleos.bridge.AlertOptions;
import org.pebbleos.bridge.AlertOptions.Display;
import org.pebbleos.bridge.AlertSession;
import org.pebbleos.bridge.PebbleNotifications;
import org.pebbleos.bridge.SppStream;
import org.pebbleos.bridge.Wire;

/** Routes the official app's Pebble messages without accessing other apps' notifications. */
final class WatchAlerts implements AlertSession.Port, AutoCloseable {
    private static final String DEMO_CHANNEL = "wear-demo";
    private static final int DEMO_ID = 105;
    private static volatile WatchAlerts active;
    private static volatile Display display = Display.BACKGROUND;
    private final Context context;
    private final String node;
    private final OutputStream firmware, phone;
    private final Executor executor;
    private final Runnable disconnect;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashSet<String> sources = new LinkedHashSet<>();
    private long lastPulse = -3000;
    final AlertSession session = new AlertSession(this, SystemClock::elapsedRealtime);
    private final RuntimeBridge runtime = RuntimeBridge.INSTANCE;
    // Serialized with AlertSession's firmware writes. Never run socket IO on the main thread.
    private volatile long batchDeadline;
    private final Runnable batchTimeout = this::checkBatch;
    private final AppMessageBatch batch = new AppMessageBatch(new AppMessageBatch.Port() {
        @Override public void send(Wire.Frame frame, boolean tracked) throws IOException {
            PhoneLease.MusicWrite music = runtime.grantIncomingTime(
                    display == Display.FOREGROUND ? null : WatchAlerts.this, frame, tracked);
            SppStream.write(frame, firmware);
            if (music != null) runtime.musicWritten(music);
        }

        @Override public void queued(boolean firstInBatch) {
            PassiveDiagnostics.appMessageQueued(firstInBatch);
        }

        @Override public void acknowledged(PhoneLease.Reply reply) { runtime.phoneReplyForwarded(reply); }

        @Override public void fallback() { runtime.phoneBatchFallback(); }
    });

    WatchAlerts(Context context, String node, OutputStream firmware, OutputStream phone,
                Executor executor, Runnable disconnect) {
        this.context = context.getApplicationContext();
        this.node = node;
        this.firmware = firmware;
        this.phone = phone;
        this.executor = executor;
        this.disconnect = disconnect;
        active = this;
    }

    static void display(boolean visible, boolean dimmed) {
        boolean entering = visible && display != Display.FOREGROUND;
        display = visible ? Display.FOREGROUND : dimmed ? Display.AMBIENT : Display.BACKGROUND;
        if (entering) refresh();
    }

    static void recheckBatch() {
        WatchAlerts link = active;
        if (link != null && link.batchDeadline != 0) link.checkBatch();
    }

    static void refresh() {
        WatchAlerts link = active;
        if (link != null && link.session.hasPending()) link.executor.execute(() -> {
            if (active != link) return;
            try {
                link.session.refresh();
            } catch (IOException disconnected) {
                link.disconnect.run();
            }
        });
    }

    @Override public void recent(String app) {
        synchronized (sources) {
            sources.remove(app);
            sources.add(app);
            if (sources.size() > AlertOptions.MAX_APPS) sources.remove(sources.iterator().next());
        }
    }

    static ArrayList<String> recentApps(String node) {
        WatchAlerts link = active;
        if (link == null || !link.node.equals(node)) return new ArrayList<>();
        synchronized (link.sources) {
            var apps = new ArrayList<>(link.sources);
            java.util.Collections.reverse(apps);
            return apps;
        }
    }

    static AlertSession.State state(Context context) {
        var settings = AlertPreferences.read(context.getSharedPreferences(RuntimeService.PREFS, 0));
        Display current = display;
        if (current == Display.BACKGROUND && !context.getSystemService(PowerManager.class).isInteractive()) {
            current = Display.ASLEEP;
        }
        return new AlertSession.State(settings, current, doNotDisturb(context));
    }

    private static boolean doNotDisturb(Context context) {
        int filter = context.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL
                && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
    }

    @Override public AlertSession.State state() { return state(context); }

    @Override public boolean localWear(String key, String source, Wire.Frame frame, boolean silent) {
        return active == this && HybridAlerts.post(context, key, source, PebbleNotifications.content(frame), silent, false);
    }

    @Override public void dismissLocal(String key) { HybridAlerts.dismiss(context, key); }

    @Override public void clearLocal() { HybridAlerts.clear(context); }

    @Override public void onHold(boolean vibrate) {
        // A normal handler callback doesn't wake the watch. Recheck elapsed time on resume too.
        main.postDelayed(WatchAlerts::refresh, AlertSession.HOLD_MS);
        if (display == Display.FOREGROUND) refresh();
        if (vibrate && !doNotDisturb(context)) pulse();
    }

    @SuppressWarnings("deprecation")
    @Override public boolean onHostAlert(boolean wake, boolean vibrate) {
        if (active != this || doNotDisturb(context)) return true;
        if (wake && display == Display.AMBIENT) {
            runtime.notificationWakeRequested();
            // The activity is already resumed in AOD. Wake the panel briefly, then let Wear OS
            // apply its usual display timeout, including any interaction with the card.
            try {
                context.getSystemService(PowerManager.class).newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "Pebble:notification").acquire(1000);
            } catch (SecurityException denied) {
                Log.w("PebbleAlerts", "Notification screen wake unavailable", denied);
            }
        }
        return !vibrate || pulse();
    }

    private boolean pulse() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastPulse < 3000) return true;
        Vibrator vibrator = context.getSystemService(Vibrator.class);
        if (vibrator == null || !vibrator.hasVibrator()) return false;
        var effect = VibrationEffect.createOneShot(160, VibrationEffect.DEFAULT_AMPLITUDE);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION));
            } else {
                vibrator.vibrate(effect, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
            }
            lastPulse = now;
            return true;
        } catch (SecurityException denied) {
            Log.w("PebbleAlerts", "Notification vibration unavailable", denied);
            return false;
        }
    }

    private boolean canBatch() {
        return display != Display.FOREGROUND && runtime.backgroundWatchface();
    }

    @Override public void firmware(Wire.Frame frame, boolean muted) throws IOException {
        // Measure arrival gaps at the relay, even when delivery waits for an earlier reply.
        runtime.recordPhoneFrame(true, frame);
        if (muted) runtime.mutedNotification();
        batch.incoming(SystemClock.elapsedRealtime(), frame, canBatch());
        scheduleBatchTimeout();
    }

    void fromWatch(Wire.Frame frame) throws IOException {
        if (active != this) return;
        runtime.recordPhoneFrame(false, frame);
        PhoneLease.Reply reply = runtime.grantOutgoingTime(this, frame);
        session.fromWatch(frame);
        // The guest has consumed the previous PUSH and its real response is now on the wire.
        if (PhoneLease.isAppMessage(frame)) {
            synchronized (session) {
                if (active != this) return;
                batch.replied(SystemClock.elapsedRealtime(), frame, canBatch(), reply);
                scheduleBatchTimeout();
            }
        }
    }

    private void scheduleBatchTimeout() {
        long deadline = batch.deadline();
        if (batchDeadline == deadline) return;
        main.removeCallbacks(batchTimeout);
        batchDeadline = deadline;
        if (deadline != 0) main.postDelayed(batchTimeout, Math.max(0, deadline - SystemClock.elapsedRealtime()));
    }

    private void checkBatch() {
        executor.execute(() -> {
            synchronized (session) {
                if (active != this) return;
                main.removeCallbacks(batchTimeout);
                batchDeadline = 0;
                try {
                    batch.expire(SystemClock.elapsedRealtime(), canBatch());
                    scheduleBatchTimeout();
                } catch (IOException disconnected) {
                    disconnect.run();
                }
            }
        });
    }

    @Override public void phone(Wire.Frame frame) throws IOException {
        // Both guest responses and locally filtered messages can write to the phone.
        synchronized (phone) {
            SppStream.write(frame, phone);
        }
    }

    static DataMap demo(Context context, String node) {
        DataMap reply = new DataMap();
        String message;
        try {
            var state = state(context);
            message = switch (state.route("")) {
                case QUIET -> "Do Not Disturb is on. The watch skipped the demo.";
                case NATIVE -> nativeDemo(context);
                case LOCAL_WEAR -> HybridAlerts.post(context, "demo", "",
                        new PebbleNotifications.Content("Hybrid test notification", "",
                                "Pebble is in the background. This card appears only on your watch."),
                        state.dnd() || !state.settings().vibrationEnabled(), true)
                        ? "Posted a Hybrid card on the watch. Real messages also need Pebble forwarding."
                        : "Allow watch notifications and enable the Hybrid messages channel to receive these cards.";
                case PEBBLE_NOW, ON_RAISE -> pebbleDemo(node, state);
            };
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            message = "Demo interrupted. Check your watch.";
        } catch (Exception unavailable) {
            message = "The watch couldn’t confirm delivery. Open Pebble on the watch and check the connection.";
        }
        reply.putString(AlertOptions.MESSAGE, message);
        return reply;
    }

    private static String pebbleDemo(String node, AlertSession.State state) throws Exception {
        WatchAlerts link = active;
        if (link == null) {
            if (state.display() != Display.FOREGROUND || !RuntimeBridge.INSTANCE.nativeReady()) {
                return "Open Pebble on the watch to test now. Connect the Pebble app for a wrist-raise test.";
            }
            return WatchLink.standaloneDemo(state.settings().vibrationEnabled());
        }
        if (!link.node.equals(node)) return "Connect this phone to Pebble on the watch first.";
        var response = link.session.demo();
        if (response == null) return "Demo waiting. Raise your wrist and view Pebble within a minute.";
        return result(response.get(6, TimeUnit.SECONDS));
    }

    static String result(int status) {
        return status == 1 ? "PebbleOS accepted the demo. Check the watch or Pebble notification history."
                : "PebbleOS rejected the demo. Check the watch and try again.";
    }

    private static String nativeDemo(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(DEMO_CHANNEL, "Wear OS test alerts",
                NotificationManager.IMPORTANCE_HIGH));
        if (!manager.areNotificationsEnabled() ||
                manager.getNotificationChannel(DEMO_CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) {
            WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
            return "Enable watch notification permission and the Wear OS test alerts channel to try the demo.";
        }
        var open = PendingIntent.getActivity(context, DEMO_ID, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(DEMO_ID, new NotificationCompat.Builder(context, DEMO_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle("Wear OS test notification")
                .setContentText("This demo used the Wear OS route.").setContentIntent(open)
                .setLocalOnly(true).setAutoCancel(true).setTimeoutAfter(60_000).build());
        return "Posted a Wear OS test alert on the watch. Native mirroring is configured separately.";
    }

    @Override public void close() {
        synchronized (session) {
            if (active == this) active = null;
            batch.close();
            session.close();
            main.removeCallbacksAndMessages(null);
        }
    }
}
