package org.pebbleos.wear;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.text.format.DateFormat;
import android.util.Log;
import androidx.health.services.client.HealthServices;
import androidx.health.services.client.data.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Owns Android subscriptions. A passive service process has no listener and no JNI load. */
final class HostServices {
    private static HostServices instance;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final ExecutorService registration = Executors.newSingleThreadExecutor();
    private final Context context;
    private final RuntimeBridge bridge;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final Runnable clockBoundary = this::clockBoundary;
    private void clockBoundary() { publish(); bridge.lease(2000); scheduleClock(); }
    private void scheduleClock() {
        clock.removeCallbacks(clockBoundary);
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
        java.time.Instant boundary = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone()).toInstant();
        var transition = now.getZone().getRules().nextTransition(now.toInstant());
        if (transition != null && transition.getInstant().isBefore(boundary)) boundary = transition.getInstant();
        clock.postDelayed(clockBoundary, Math.max(1000, boundary.toEpochMilli() - System.currentTimeMillis() + 100));
    }
    private volatile int[] battery = {0, 0, 0, 0, 0};
    private HostServices(Context c, RuntimeBridge b) {
        context = c.getApplicationContext(); bridge = b;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) {
                    int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
                    battery = new int[]{Math.max(0, Math.min(100,
                        100 * i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(1, scale))),
                        status == BatteryManager.BATTERY_STATUS_CHARGING ? 1 : 0,
                        i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 ? 1 : 0,
                        i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
                        i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) * 100};
                }
                if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(i.getAction())) { bridge.resourcesChanged(); return; }
                if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) bridge.batteryChanged(battery);
                else {
                    publish();
                    scheduleClock(); bridge.lease(2000);
                }
            }
        };
        context.registerReceiver(receiver, filter);
        scheduleClock();
    }
    static synchronized void attach(Context c, RuntimeBridge b) {
        if (instance == null) instance = new HostServices(c, b);
        instance.publish(); register(c);
    }
    static synchronized int[] batterySnapshot() { return instance==null ? new int[5] : instance.battery.clone(); }
    static synchronized void changed() { if (instance != null) instance.publish(); }
    private static final int DAILY = 1, DAILY_AND_HEART = 2, ALL_HISTORY = 3;
    private static final long HISTORY_MILLIS = TimeUnit.DAYS.toMillis(HealthStore.DAYS);
    private final AtomicInteger pending = new AtomicInteger();
    private final HeartHistoryRefresh heartHistory = new HeartHistoryRefresh();
    private long lastSnapshotMillis, phoneExpiryMillis, heartExpiryMillis;
    static synchronized void resuming() {
        if (instance != null && instance.heartHistory.resume()) {
            instance.publish(DAILY_AND_HEART);
        }
    }
    static synchronized void passiveChanged(boolean heartReceived) {
        if (instance != null) {
            instance.publish(heartReceived ? DAILY_AND_HEART : DAILY);
        }
    }
    private void publish() {
        publish(ALL_HISTORY);
    }
    private void publish(int scope) {
        if (pending.getAndAccumulate(scope, Math::max) == 0) {
            worker.execute(() -> publishSnapshot(pending.getAndSet(0)));
        }
    }
    private void publishSnapshot(int scope) {
        try (HealthStore store = new HealthStore(context)) {
            long[][] data = store.snapshot();
            long now = System.currentTimeMillis();
            boolean refreshAll = scope == ALL_HISTORY || now < lastSnapshotMillis;
            boolean refreshPhone = refreshAll || now >= phoneExpiryMillis;
            long[] sleep = null;
            if (refreshPhone) {
                sleep = store.sleepSnapshot();
                bridge.nativeSleep(sleep);
                bridge.nativeWorkouts(store.workoutSnapshot());
            }
            if ((refreshAll || scope == DAILY_AND_HEART || now >= heartExpiryMillis)
                    && heartHistory.readNow(refreshAll, bridge::canDeferHistory)) {
                long[] heart = store.heartSnapshot();
                bridge.nativeHeartHistory(heart);
                heartExpiryMillis = heart.length == 0 ? Long.MAX_VALUE : (heart[0] + 1) * 1000 + HISTORY_MILLIS;
            }
            if (refreshPhone) {
                long[] steps = store.stepSnapshot();
                bridge.nativeStepHistory(steps);
                // Step intervals are ordered and non-overlapping. Their end cutoff is inclusive, unlike sleep.
                phoneExpiryMillis = steps.length == 0 ? Long.MAX_VALUE : steps[1] + HISTORY_MILLIS + 1;
                if (sleep != null) {
                    for (int index = 1; index < sleep.length; index += 2) {
                        phoneExpiryMillis = Math.min(phoneExpiryMillis, sleep[index] * 1000 + HISTORY_MILLIS);
                    }
                }
            }
            lastSnapshotMillis = now;
            bridge.hostHealthSnapshot(data[0], data[1],
                    TimeZone.getDefault().getOffset(now) / 1000, DateFormat.is24HourFormat(context));
        }
    }
    static void register(Context c) {
        register(c, () -> {});
    }
    static void register(Context c, Runnable complete) {
        Context context = c.getApplicationContext();
        registration.execute(() -> {
            try {
                var client = HealthServices.getClient(context).getPassiveMonitoringClient();
                Set<DataType<?, ?>> types = new HashSet<>();
                if (context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
                    types.add(DataType.STEPS_DAILY); types.add(DataType.DISTANCE_DAILY);
                }
                String hr = Build.VERSION.SDK_INT >= 36 ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS;
                String background = Build.VERSION.SDK_INT >= 36 ? "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" : "android.permission.BODY_SENSORS_BACKGROUND";
                // Never substitute an active sensor subscription if background access is absent.
                if (context.checkSelfPermission(hr) == PackageManager.PERMISSION_GRANTED &&
                        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(background) == PackageManager.PERMISSION_GRANTED))
                    types.add(DataType.HEART_RATE_BPM);
                types.retainAll(client.getCapabilitiesAsync().get(5, TimeUnit.SECONDS).getSupportedDataTypesPassiveMonitoring());
                if (types.isEmpty()) { client.clearPassiveListenerServiceAsync().get(5, TimeUnit.SECONDS); return; }
                client.setPassiveListenerServiceAsync(PassiveHealthService.class,
                    new PassiveListenerConfig.Builder().setDataTypes(types)
                        .setShouldUserActivityInfoBeRequested(types.contains(DataType.STEPS_DAILY)).build()).get(5, TimeUnit.SECONDS);
            } catch (Exception error) {
                Log.w("PebbleHealth", "Passive health unavailable; existing firmware remains usable", error);
            } finally { complete.run(); }
        });
    }
}
