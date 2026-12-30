package org.pebbleos.wear;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import org.pebbleos.bridge.UsageTotals;
import org.pebbleos.bridge.UsageTotals.Metric;
import org.pebbleos.bridge.WatchOptions;

final class PassiveDiagnostics {
    private static SharedPreferences preferences;
    private static UsageTotals totals;
    private static long checkpoint;
    private static long lastReset;
    private static Metric trigger;
    private static long triggerTime;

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
        totals.display(now, display);
        if (!interactive && now - checkpoint >= 120_000) {
            store(now, totals.snapshot(now)).apply();
        }
    }

    static synchronized void trigger(Metric source) {
        long now = SystemClock.elapsedRealtime();
        if (trigger == null || now - triggerTime > 2_000) {
            trigger = source;
            triggerTime = now;
        }
    }

    static synchronized void resuming(boolean interactive, boolean continuous, boolean refresh) {
        if (totals != null) {
            Metric cause = Metric.OTHER_WAKES;
            if (interactive) {
                cause = Metric.USER_WAKES;
            } else if (refresh) {
                cause = Metric.AMBIENT_WAKES;
            } else if (trigger != null && SystemClock.elapsedRealtime() - triggerTime <= 2_000) {
                cause = trigger;
            } else if (continuous) {
                cause = Metric.BACKGROUND_WAKES;
            }
            totals.requested(cause);
        }
        trigger = null;
    }

    static synchronized void engine(boolean ready, boolean parked) {
        if (!ready || !parked) {
            trigger = null;
        }
        if (totals != null) {
            totals.engine(SystemClock.elapsedRealtime(), ready, parked);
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
        if (totals != null && totals.battery(now, sample[0], sample[1] != 0 || sample[2] != 0)) {
            store(now, totals.snapshot(now)).apply();
        }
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
        response.putLongArray(UsageTotals.PAYLOAD, snapshot);
        response.putInt(WatchOptions.WATCH_VERSION_CODE, BuildConfig.VERSION_CODE);
        return response;
    }
}
