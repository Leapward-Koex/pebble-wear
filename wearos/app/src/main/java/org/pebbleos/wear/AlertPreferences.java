package org.pebbleos.wear;

import android.content.SharedPreferences;
import com.google.android.gms.wearable.DataMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import org.pebbleos.bridge.AlertOptions;
import org.pebbleos.bridge.WatchOptions;

final class AlertPreferences {
    private AlertPreferences() {}

    static AlertOptions.Settings read(SharedPreferences prefs) {
        return new AlertOptions.Settings(
                prefs.getString(AlertOptions.MODE, AlertOptions.PEBBLE),
                prefs.getString(AlertOptions.VIBRATION, AlertOptions.PEBBLE),
                prefs.getBoolean(AlertOptions.RAISE, true),
                prefs.getBoolean(AlertOptions.DND, true),
                prefs.getBoolean(AlertOptions.DISMISS, true),
                prefs.getStringSet(AlertOptions.WEAR_APPS, Collections.emptySet()));
    }

    static void reply(SharedPreferences prefs, DataMap reply) {
        var settings = read(prefs);
        reply.putString(AlertOptions.MODE, settings.mode());
        reply.putString(AlertOptions.VIBRATION, settings.vibration());
        reply.putBoolean(AlertOptions.RAISE, settings.raise());
        reply.putBoolean(AlertOptions.DND, settings.dnd());
        reply.putBoolean(AlertOptions.DISMISS, settings.dismiss());
        var apps = new ArrayList<>(settings.wearApps());
        Collections.sort(apps);
        reply.putStringArrayList(AlertOptions.WEAR_APPS, apps);
    }

    static void apply(SharedPreferences prefs, DataMap request) {
        String key = request.getString(WatchOptions.COMMAND, "");
        Object value = request.get(key);
        var edit = prefs.edit();
        switch (key) {
            case AlertOptions.MODE, AlertOptions.VIBRATION -> {
                if (!(value instanceof String option) || !(AlertOptions.MODE.equals(key)
                        ? AlertOptions.validMode(option) : AlertOptions.validVibration(option))) {
                    throw new IllegalArgumentException("Invalid alert option");
                }
                edit.putString(key, option);
            }
            case AlertOptions.RAISE, AlertOptions.DND, AlertOptions.DISMISS -> {
                if (!(value instanceof Boolean enabled)) {
                    throw new IllegalArgumentException("Expected a boolean alert setting");
                }
                edit.putBoolean(key, enabled);
            }
            case AlertOptions.WEAR_APPS -> {
                if (!(value instanceof ArrayList<?> names) || names.size() > AlertOptions.MAX_APPS) {
                    throw new IllegalArgumentException("Invalid alert app list");
                }
                var apps = new HashSet<String>();
                for (Object item : names) {
                    if (!(item instanceof String name) || !AlertOptions.validName(name) || !apps.add(name)) {
                        throw new IllegalArgumentException("Invalid alert app");
                    }
                }
                edit.putStringSet(key, apps);
            }
            default -> throw new IllegalArgumentException("Unknown alert setting");
        }
        edit.apply();
    }
}
