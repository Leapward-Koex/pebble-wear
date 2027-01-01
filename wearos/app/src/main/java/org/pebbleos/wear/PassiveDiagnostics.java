package org.pebbleos.wear;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import org.pebbleos.bridge.DiagnosticWire;
import org.pebbleos.bridge.PhoneWakeTrace;
import org.pebbleos.bridge.UsageTotals;
import org.pebbleos.bridge.UsageTotals.Metric;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.Wire;

final class PassiveDiagnostics {
    private static SharedPreferences preferences;
    private static UsageTotals totals;
    private static long checkpoint;
    private static long lastReset;
    private static Metric trigger;
    private static long triggerTime;
    private static final PhoneWakeSession phoneTest = new PhoneWakeSession();
    private static Metric currentDisplay = Metric.HIDDEN;
    private static boolean ready, parked, powered;
    private static int batteryLevel = -1;

    private static UsageTotals load(Context context, long now) {
        preferences = context.getSharedPreferences(UsageTotals.PAYLOAD, Context.MODE_PRIVATE);
        long[] saved = new long[Metric.values().length];
        for (Metric metric : Metric.values()) {
            saved[metric.ordinal()] = preferences.getLong(metric.name(), 0);
        }
        return new UsageTotals(now, System.currentTimeMillis(), saved);
    }

    static synchronized void start(Context context) {
        if (totals == null) {
            checkpoint = SystemClock.elapsedRealtime();
            totals = load(context, checkpoint);
        }
    }

    private static SharedPreferences.Editor store(long now, long[] snapshot) {
        var editor = preferences.edit();
        for (Metric metric : Metric.values()) {
            editor.putLong(metric.name(), snapshot[metric.ordinal()]);
        }
        checkpoint = now;
        return editor;
    }

    static synchronized void display(Context context, boolean interactive, boolean ambient, String mode) {
        start(context);
        Metric display = Metric.HIDDEN;
        if (interactive) {
            display = Metric.ACTIVE;
        } else if (ambient && WatchOptions.AOD_PEBBLE.equals(mode)) {
            display = Metric.PEBBLE;
        } else if (ambient && WatchOptions.AOD_MINIMAL.equals(mode)) {
            display = Metric.MINIMAL;
        }
        long now = SystemClock.elapsedRealtime();
        currentDisplay = display;
        totals.display(now, display);
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) trace.display(now, display);
        if (!interactive && now - checkpoint >= 120_000) {
            store(now, totals.snapshot(now)).apply();
        }
    }

    static synchronized void trigger(Metric source) {
        trigger(SystemClock.elapsedRealtime(), source, null);
    }

    private static void trigger(long now, Metric source, PhoneWakeTrace trace) {
        if (trigger == null || now - triggerTime > 2_000) {
            trigger = source;
            triggerTime = now;
            if (trace != null) trace.phoneTrigger(now);
        }
    }

    // Keep the event and the first-trigger decision atomic across both relay threads.
    static void phoneFrame(boolean incoming, Wire.Frame frame, boolean waking) {
        if (!waking && !phoneTest.recording()) return;
        synchronized (PassiveDiagnostics.class) {
            long now = SystemClock.elapsedRealtime();
            PhoneWakeTrace trace = phoneTest.active(now);
            if (trace != null) trace.frame(now, incoming, frame);
            if (waking) trigger(now, Metric.PHONE_WAKES, trace);
        }
    }

    static synchronized void appMessageQueued(boolean firstInBatch) {
        long now = SystemClock.elapsedRealtime();
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) trace.appMessageQueued(now, firstInBatch);
    }

    static synchronized void shortenedAppMessage(boolean followUp) {
        long now = SystemClock.elapsedRealtime();
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) trace.shortenedAppMessage(now, followUp);
    }

    static synchronized void shortenedMusic() {
        long now = SystemClock.elapsedRealtime();
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) trace.shortenedMusic(now);
    }

    enum LinkEvent { SETUP, CLOSE, INSTALL }

    static synchronized void link(LinkEvent event, boolean waking) {
        long now = SystemClock.elapsedRealtime();
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) {
            switch (event) {
                case SETUP -> trace.channel(now);
                case CLOSE -> trace.channelClosed(now);
                case INSTALL -> trace.install(now);
            }
        }
        if (waking) trigger(now, Metric.PHONE_WAKES, trace);
    }

    static synchronized void resuming(boolean interactive, boolean continuous, boolean refresh) {
        if (totals != null) {
            long now = SystemClock.elapsedRealtime();
            Metric cause = Metric.OTHER_WAKES;
            if (interactive) {
                cause = Metric.USER_WAKES;
            } else if (refresh) {
                cause = Metric.AMBIENT_WAKES;
            } else if (trigger != null && now - triggerTime <= 2_000) {
                cause = trigger;
            } else if (continuous) {
                cause = Metric.BACKGROUND_WAKES;
            }
            totals.requested(cause);
            PhoneWakeTrace trace = phoneTest.active(now);
            if (trace != null) trace.requested(now, cause);
        }
        trigger = null;
    }

    static synchronized void engine(boolean ready, boolean parked) {
        PassiveDiagnostics.ready = ready;
        PassiveDiagnostics.parked = parked;
        if (!ready || !parked) {
            trigger = null;
        }
        if (totals != null) {
            long now = SystemClock.elapsedRealtime();
            totals.engine(now, ready, parked);
            PhoneWakeTrace trace = phoneTest.active(now);
            if (trace != null) trace.engine(now, ready, parked);
        }
    }

    static synchronized void resumeLatency(long milliseconds) {
        if (totals != null && SystemClock.elapsedRealtime() - lastReset >= milliseconds) {
            totals.resumeLatency(milliseconds);
        }
    }

    static synchronized void frame() {
        if (totals != null) {
            totals.frame();
        }
    }

    static synchronized void battery(int[] sample) {
        long now = SystemClock.elapsedRealtime();
        batteryLevel = sample[0];
        powered = sample[1] != 0 || sample[2] != 0;
        PhoneWakeTrace trace = phoneTest.active(now);
        if (trace != null) trace.battery(now, batteryLevel, powered);
        if (totals != null && totals.battery(now, batteryLevel, powered)) {
            store(now, totals.snapshot(now)).apply();
        }
    }

    static synchronized DataMap phoneWakeTest(Context context, String owner, DataMap request,
                                              boolean connected, PhoneWakeSession.Sample sample) throws IOException {
        PhoneWakeSession.Initial initial = null;
        if (DiagnosticWire.PHONE_WAKE_START.equals(request.getString(WatchOptions.COMMAND))
                && ready && !WatchBackups.restoring()) {
            boolean adaptive = context.getSharedPreferences(RuntimeService.PREFS, 0)
                    .getBoolean(WatchOptions.ADAPTIVE_SLEEP, false);
            initial = new PhoneWakeSession.Initial(currentDisplay, parked, batteryLevel, powered,
                    RuntimeService.enabled(context), connected, adaptive, RuntimeBridge.INSTANCE.continuous());
        }
        return phoneTest.handle(owner, request, SystemClock.elapsedRealtime(), initial, sample);
    }

    static synchronized DataMap read(Context context, boolean reset) throws IOException {
        long now = SystemClock.elapsedRealtime();
        // A phone request can start this process without opening the watch app.
        UsageTotals counters = totals == null ? load(context, now) : totals;
        long[] snapshot;
        if (reset) {
            long wallTime = System.currentTimeMillis();
            snapshot = new UsageTotals(now, wallTime, null).snapshot(now);
            if (!store(now, snapshot).commit()) {
                store(now, counters.snapshot(now)).apply();
                throw new IOException("Unable to save the usage reset");
            }
            counters.reset(now, wallTime);
            lastReset = now;
            trigger = null;
        } else {
            snapshot = counters.snapshot(now);
            if (totals != null) {
                store(now, snapshot).apply();
            }
        }
        DataMap response = new DataMap();
        if (BuildConfig.FULL_EMULATION) {
            response.putInt(DiagnosticWire.SCHEMA, DiagnosticWire.VERSION);
            response.putBoolean(DiagnosticWire.PHONE_WAKE_TEST, true);
        }
        response.putLongArray(UsageTotals.PAYLOAD, snapshot);
        response.putInt(WatchOptions.WATCH_VERSION_CODE, BuildConfig.VERSION_CODE);
        return response;
    }
}
