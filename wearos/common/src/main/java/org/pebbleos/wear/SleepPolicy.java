package org.pebbleos.wear;

import java.util.Set;

public final class SleepPolicy {
    public static final long ALARM_MS = 30_000;
    static final long REPLY_MS = 500;
    private long alarmUntil;

    static boolean selected(String app, Set<String> apps) {
        return !app.isEmpty() && apps.contains(app);
    }

    static long phoneMillis(boolean adaptive, boolean incoming, boolean ready, boolean parked) {
        if (!adaptive || !ready || parked) {
            return 1500;
        }
        return incoming ? 900 : REPLY_MS;
    }

    long alarmStarted(int kind, long now) {
        if (kind != 10 && kind != 12) {
            return ALARM_MS;
        }
        // Dismissal has no alarm ID. Preserve the earlier deadline if alerts overlap.
        long overlapping = Math.max(0, alarmUntil - now);
        alarmUntil = now + ALARM_MS;
        return overlapping;
    }

    void alarmDismissed(long now) {
        alarmUntil = Math.min(alarmUntil, now + 1000);
    }

    long alarmUntil() {
        return alarmUntil;
    }
}
