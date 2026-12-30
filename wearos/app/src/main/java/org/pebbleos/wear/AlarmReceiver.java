package org.pebbleos.wear;

import android.content.*;

public final class AlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!"org.pebbleos.wear.DEADLINE".equals(intent.getAction())) {
            AlarmBridge.restore(context);
            return;
        }
        int kind = intent.getIntExtra("kind", 0);
        if (kind < 9 || kind > 12) {
            return;
        }
        var deadlines = context.getSharedPreferences("deadlines", 0);
        long expected = intent.getLongExtra("deadline", 0);
        long stored = deadlines.getLong("deadline" + kind, 0);
        if (expected <= 0 || expected != stored) {
            return;
        }
        if (expected * 1000 > System.currentTimeMillis() + 1000) {
            AlarmBridge.restore(context);
            return;
        }
        AlarmBridge.schedule(context, kind, 0);
        if (kind == 10 || kind == 12) {
            AlarmBridge.notifyAlarm(context, kind);
        }
        // Exact alarm delivery permits starting this foreground service even when the UI is hidden.
        try {
            context.startForegroundService(new Intent(context, RuntimeService.class)
                    .putExtra("deadline", true)
                    .putExtra("kind", kind)
                    .putExtra("snooze", kind == 12 ? deadlines.getInt("snoozeId", -1) : -1));
        } catch (IllegalStateException | SecurityException error) {
            android.util.Log.w("PebbleAlarm", "Background boot denied. Open the alarm notification.", error);
        }
    }
}
