package org.pebbleos.wear;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;

import org.pebbleos.bridge.WatchOptions;

/** The introduction and replay both describe the controls currently set on the phone. */
final class WatchGuide {
    private static final String HIDDEN = "shortcutGuideHidden";

    private WatchGuide() {}

    static boolean needed(Context context) {
        return !context.getSharedPreferences("navigation", 0).getBoolean(HIDDEN, false);
    }

    static void complete(Context context) {
        context.getSharedPreferences("navigation", 0).edit().putBoolean(HIDDEN, true).apply();
    }

    static Dialog create(Activity owner, Runnable onComplete) {
        var page = new WatchPage(owner);
        var dialog = page.dialog(owner);
        var options = owner.getSharedPreferences(RuntimeService.PREFS, 0);
        page.title("Face controls");
        page.tip(R.drawable.watch_hold, "Pebble menu", "Hold the centre");
        if (!touchOnly(options)) {
            page.tip(R.drawable.watch_swipe, "Wear OS apps", "Swipe up from the bottom");
        } else if ("apps".equals(gesture(options, true))) {
            page.tip(R.drawable.watch_swipe, "Wear OS apps", "Swipe up with two fingers");
        } else if ("apps".equals(gesture(options, false))) {
            page.tip(R.drawable.watch_swipe_down, "Wear OS apps", "Swipe down with two fingers");
        } else {
            page.tip(R.drawable.watch_back, "Go back", "Press Back on the watch");
        }
        page.guideActions(() -> details(page, dialog, options, onComplete), () -> {
            onComplete.run();
            dialog.dismiss();
        });
        dialog.setOnCancelListener(ignored -> onComplete.run());
        return dialog;
    }

    static void show(Activity owner) {
        var page = new WatchPage(owner);
        var dialog = page.dialog(owner);
        details(page, dialog, owner.getSharedPreferences(RuntimeService.PREFS, 0), () -> {});
        dialog.show();
    }

    private static void details(WatchPage page, Dialog dialog, SharedPreferences options, Runnable onComplete) {
        page.clear();
        page.scrollTo(0, 0);
        page.title("Gesture guide");
        page.tip(R.drawable.watch_hold, "Pebble menu", "Hold the centre of the watch face");
        if (touchOnly(options)) {
            page.tip(R.drawable.watch_back, "Go back", "Press Back on the watch");
            page.section("Two fingers");
            String up = gesture(options, true);
            String down = gesture(options, false);
            page.tip(R.drawable.watch_swipe, "Swipe up", shortcut(up));
            page.tip(R.drawable.watch_swipe_down, "Swipe down", shortcut(down));
            if (!"apps".equals(up) && !"apps".equals(down)) {
                page.message("To open Wear OS apps, assign a swipe in Controls & launcher on your phone.");
            }
        } else {
            page.tip(R.drawable.watch_swipe, "Wear OS apps", "Swipe up from the bottom");
            page.section("Virtual buttons");
            page.tip(R.drawable.watch_watch, "Show or hide", "Tap the bottom edge");
            page.tip(R.drawable.watch_back, "Left edge", "Go back");
            page.tip(R.drawable.watch_right, "Right edge", "Up, Select and Down from top to bottom");
            page.message("Turn the bezel or crown to scroll.");
        }
        page.primary("Done", () -> {
            onComplete.run();
            dialog.dismiss();
        });
    }

    private static boolean touchOnly(SharedPreferences options) {
        return options.getBoolean(WatchOptions.TOUCH_ONLY, WatchOptions.DEFAULT_TOUCH_ONLY);
    }

    private static String gesture(SharedPreferences options, boolean up) {
        String fallback = up ? WatchOptions.DEFAULT_GESTURE_UP : WatchOptions.DEFAULT_GESTURE_DOWN;
        String value = options.getString(up ? WatchOptions.GESTURE_UP : WatchOptions.GESTURE_DOWN, fallback);
        return WatchOptions.validGesture(value) ? value : fallback;
    }

    private static String shortcut(String action) {
        return switch (action) {
            case "apps" -> "Wear OS apps";
            case "holdBack" -> "Hold Back";
            case "holdUp" -> "Hold Up";
            case "holdSelect" -> "Hold Select";
            case "holdDown" -> "Hold Down";
            case "menu" -> "Pebble menu";
            default -> "No action";
        };
    }
}
