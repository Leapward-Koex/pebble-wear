package org.pebbleos.wear;

import android.app.Activity;
import android.app.Dialog;

/** Explain what will change before asking Wear OS for access. */
final class WatchPrompts {
    private WatchPrompts() {}

    static Dialog create(Activity owner, String purpose, Runnable request) {
        var page = new WatchPage(owner);
        var dialog = page.dialog(owner);
        switch (purpose) {
            case WatchPermissions.ACTIVITY -> {
                page.title(R.drawable.watch_steps, "Daily steps");
                page.message("Show your steps in Pebble Health and on watch faces.");
            }
            case WatchPermissions.ALARMS -> {
                page.title(R.drawable.watch_alarm, "Precise alarms");
                page.message("Let Pebble ring at the time you set.");
            }
            case WatchPermissions.MICROPHONE -> {
                page.title(R.drawable.watch_mic, "Voice input");
                page.message("Use the microphone for dictation in Pebble apps.");
            }
            case WatchPermissions.NOTIFICATIONS -> {
                page.title(R.drawable.watch_notifications, "Watch alerts");
                page.message("Get Pebble alerts when the app is in the background.");
            }
            default -> throw new IllegalArgumentException("Unknown watch permission");
        }
        page.primary(WatchPermissions.ALARMS.equals(purpose) ? "Open settings" : "Continue", () -> {
            dialog.dismiss();
            request.run();
        });
        page.button("Not now", dialog::dismiss);
        return dialog;
    }
}
