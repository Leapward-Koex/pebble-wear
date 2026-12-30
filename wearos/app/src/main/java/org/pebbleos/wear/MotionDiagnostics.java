package org.pebbleos.wear;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.pebbleos.bridge.WatchOptions;
import static org.pebbleos.bridge.DiagnosticWire.*;

final class MotionDiagnostics implements MotionTrial.Host {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService probes = Executors.newSingleThreadExecutor();
    private static WeakReference<View> foreground = new WeakReference<>(null);
    private static MotionDiagnostics current;

    private final String owner;
    private final String id;
    private final Context context;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final MotionTrial trial = new MotionTrial(this);
    private final ArrayList<DataMap> readings = new ArrayList<>();
    private final HardwareBroker hardware;
    private final long revision;
    private final WeakReference<View> display;
    private final boolean previousKeepOn;

    private MotionDiagnostics(String owner, String id, View view, HardwareBroker hardware) {
        this.owner = owner;
        this.id = id;
        this.hardware = hardware;
        context = view.getContext().getApplicationContext();
        display = new WeakReference<>(view);
        previousKeepOn = view.getKeepScreenOn();
        revision = RuntimeBridge.INSTANCE.foregroundRevision();
    }

    static void screen(View view, boolean interactive) {
        if (interactive && foreground.get() != view) {
            interrupt();
            foreground = new WeakReference<>(view);
        } else if (!interactive && foreground.get() == view) {
            interrupt();
            foreground.clear();
        }
    }

    static void interrupt() {
        if (current != null) {
            current.trial.finish("The watch left the test face. Keep it visible and try again.");
        }
    }

    static void motionSettingChanged() {
        if (current != null) {
            current.trial.finish("Adaptive motion changed. Start a new test with the same setting throughout.");
        }
    }

    static DataMap handle(String owner, DataMap request) throws IOException {
        String command = request.getString(WatchOptions.COMMAND, "");
        String id = request.getString(TEST_ID, "");
        if (!id.matches("[0-9a-f-]{36}")) {
            throw new IOException("Missing motion test ID");
        }
        FutureTask<DataMap> task = new FutureTask<>(() -> respond(owner, command, id));
        main.post(task);
        try {
            return task.get(3, TimeUnit.SECONDS);
        } catch (Exception failure) {
            task.cancel(false);
            throw new IOException("Motion test unavailable", failure);
        }
    }

    private static DataMap respond(String owner, String command, String id) {
        DataMap reply = new DataMap();
        reply.putInt(SCHEMA, VERSION);
        reply.putString(TEST_ID, id);
        boolean matches = current != null && current.id.equals(id) && current.owner.equals(owner);
        if (MOTION_START.equals(command) && !matches) {
            if (current != null && !current.trial.finished()) {
                reply.putString(TEST_ERROR, "Another motion test is running. Wait a few seconds and try again.");
                return reply;
            }
            View view = foreground.get();
            HardwareBroker hardware = RuntimeBridge.INSTANCE.motionHardware();
            if (view == null || !view.hasWindowFocus() || hardware == null || WatchBackups.restoring()) {
                reply.putString(TEST_ERROR, "Open the Pebble face on your watch and try again while it’s awake.");
                return reply;
            }
            current = new MotionDiagnostics(owner, id, view, hardware);
            current.trial.start();
        } else if (!matches) {
            reply.putString(TEST_ERROR, "The watch lost the test session. Open Pebble and start again.");
            return reply;
        }
        MotionTrial trial = current.trial;
        if (MOTION_CANCEL.equals(command)) {
            trial.finish("Motion test cancelled.");
        } else {
            trial.heartbeat();
        }
        if (!trial.error().isEmpty()) {
            reply.putString(TEST_ERROR, trial.error());
        } else if (trial.finished()) {
            reply.putDataMapArrayList(READINGS, current.readings);
        } else {
            reply.putInt(PHASE, trial.phase());
            reply.putLong(REMAINING_MS, trial.remainingMillis());
        }
        return reply;
    }

    @Override public long now() { return SystemClock.elapsedRealtime(); }

    @Override public boolean ready() {
        View view = display.get();
        RuntimeBridge bridge = RuntimeBridge.INSTANCE;
        return view != null && view == foreground.get() && view.hasWindowFocus()
                && hardware == bridge.motionHardware() && revision == bridge.foregroundRevision();
    }

    @Override public void configure(int phase) {
        View view = display.get();
        if (view != null && phase == PHASE_NORMAL) {
            view.setKeepScreenOn(true);
        }
        hardware.motionPhase(phase);
    }

    @Override public void schedule(long delay, Runnable task) {
        timer.postDelayed(task, delay);
    }

    @Override public void capture(boolean ending, Consumer<Boolean> completed) {
        DataMap sensors = new DataMap();
        if (ending) {
            hardware.motionCounters(sensors);
        }
        probes.execute(() -> {
            try {
                DataMap reading = WatchLink.diagnostics(context, ending);
                main.post(() -> {
                    if (trial.finished()) {
                        return;
                    }
                    if (!reading.getBoolean(ACTIVE) || !reading.containsKey(SESSION)
                            || (!readings.isEmpty() && (reading.getLong(SESSION) != readings.get(0).getLong(SESSION)
                            || reading.getLong(PARKS) != readings.get(0).getLong(PARKS)))) {
                        completed.accept(false);
                        return;
                    }
                    if (!ending) {
                        hardware.motionCounters(sensors);
                    }
                    reading.putAll(sensors);
                    reading.putInt(PHASE, trial.phase());
                    readings.add(reading);
                    completed.accept(true);
                });
            } catch (IOException | RuntimeException failure) {
                main.post(() -> completed.accept(false));
            }
        });
    }

    @Override public void restore() {
        timer.removeCallbacksAndMessages(null);
        try {
            hardware.motionPhase(PHASE_NORMAL);
        } finally {
            View view = display.get();
            if (view != null) {
                view.setKeepScreenOn(previousKeepOn);
            }
        }
    }
}
