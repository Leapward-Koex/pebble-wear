package org.pebbleos.wear;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import org.pebbleos.bridge.PebbleNotifications;

/** Watch-only notifications for messages received while Pebble and its AOD are hidden. */
final class HybridAlerts {
    private static final String CHANNEL = "hybrid-messages";
    private static final int ID = 106;
    private static final String PREFIX = "hybrid:";

    private HybridAlerts() {}

    static boolean ready(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return false;
        var channel = manager.getNotificationChannel(CHANNEL);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    static boolean post(Context context, String key, String source, PebbleNotifications.Content content,
                        boolean silent, boolean demo) {
        var manager = context.getSystemService(NotificationManager.class);
        try {
            if (manager.getNotificationChannel(CHANNEL) == null) {
                var channel = new NotificationChannel(CHANNEL, "Hybrid messages", NotificationManager.IMPORTANCE_HIGH);
                channel.enableVibration(true);
                manager.createNotificationChannel(channel);
            }
            if (!ready(context)) {
                WatchPermissions.queue(context, WatchPermissions.NOTIFICATIONS);
                return false;
            }
            String title = content.title();
            String text = content.body();
            if (!content.subtitle().isBlank()) {
                text = text.isBlank() ? content.subtitle() : content.subtitle() + "\n" + text;
            }
            if (title.isBlank()) title = source.isEmpty() ? context.getString(R.string.app_name) : source;
            var card = new NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title).setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setLocalOnly(true).setOnlyAlertOnce(true).setSilent(silent);
            if (!source.isEmpty() && !source.equals(title)) card.setSubText(source);
            if (demo) card.setTimeoutAfter(60_000);
            // An edit replaces the same UUID. Swiping this card never dismisses the phone copy.
            manager.notify(PREFIX + key, ID, card.build());
            return true;
        } catch (SecurityException denied) {
            Log.w("PebbleAlerts", "Watch notification unavailable", denied);
            return false;
        }
    }

    static void dismiss(Context context, String key) {
        context.getSystemService(NotificationManager.class).cancel(PREFIX + key, ID);
    }

    static void clear(Context context) {
        // Include cards from a previous connection. Leave alarms, updates and services alone.
        var manager = context.getSystemService(NotificationManager.class);
        for (var card : manager.getActiveNotifications()) {
            if (card.getId() == ID && card.getTag() != null && card.getTag().startsWith(PREFIX)) {
                manager.cancel(card.getTag(), ID);
            }
        }
    }
}
