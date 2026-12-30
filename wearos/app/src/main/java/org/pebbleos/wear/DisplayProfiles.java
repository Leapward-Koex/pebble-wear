package org.pebbleos.wear;

import android.content.SharedPreferences;
import com.google.android.gms.wearable.DataMap;
import org.pebbleos.bridge.WatchOptions;

final class DisplayProfiles {
    private static final String PREFIX = "profile.";

    private DisplayProfiles() {}

    static boolean isProfile(String key) {
        return key != null && key.startsWith(PREFIX);
    }

    static boolean validName(String name) {
        return name != null && !name.trim().isEmpty() && name.length() <= 128
                && name.chars().noneMatch(Character::isISOControl);
    }

    static DataMap read(SharedPreferences preferences, String face) {
        DataMap settings = new DataMap();
        String profile = face.isEmpty() ? null : preferences.getString(PREFIX + face, null);
        if (profile != null) {
            String[] parts = profile.split(",", -1);
            if (parts.length == 3 && WatchOptions.validScaling(parts[0]) && WatchOptions.validColour(parts[1])) {
                try {
                    int spacing = Integer.parseInt(parts[2]);
                    if (WatchOptions.validSpacing(spacing)) {
                        settings.putString(WatchOptions.SCALING, parts[0]);
                        settings.putString(WatchOptions.COLOUR, parts[1]);
                        settings.putInt(WatchOptions.SPACING, spacing);
                        return settings;
                    }
                } catch (NumberFormatException ignored) {
                    // A corrupt entry falls back to the general display settings.
                }
            }
        }
        settings.putString(WatchOptions.SCALING, preferences.getString(WatchOptions.SCALING, WatchOptions.DEFAULT_SCALING));
        settings.putString(WatchOptions.COLOUR, preferences.getString(WatchOptions.COLOUR, WatchOptions.DEFAULT_COLOUR));
        settings.putInt(WatchOptions.SPACING, preferences.getInt(WatchOptions.SPACING, WatchOptions.DEFAULT_SPACING));
        return settings;
    }

    static DataMap all(SharedPreferences preferences) {
        DataMap profiles = new DataMap();
        for (String key : preferences.getAll().keySet()) {
            if (isProfile(key)) {
                String face = key.substring(PREFIX.length());
                if (validName(face)) {
                    profiles.putDataMap(face, read(preferences, face));
                }
            }
        }
        return profiles;
    }

    static void apply(SharedPreferences preferences, DataMap request) {
        String face = request.getString(WatchOptions.ACTIVE_FACE);
        if (face == null || (!face.isEmpty() && !validName(face))) {
            throw new IllegalArgumentException("Invalid watch face");
        }
        DataMap settings = request.getDataMap(WatchOptions.APPEARANCE);
        if (settings == null && !face.isEmpty() && !request.containsKey(WatchOptions.APPEARANCE)) {
            preferences.edit().remove(PREFIX + face).apply();
            return;
        }
        if (settings == null || !WatchOptions.validScaling(settings.getString(WatchOptions.SCALING))
                || !WatchOptions.validColour(settings.getString(WatchOptions.COLOUR))
                || !(settings.get(WatchOptions.SPACING) instanceof Integer spacing)
                || !WatchOptions.validSpacing(spacing)) {
            throw new IllegalArgumentException("Invalid display style");
        }
        String scaling = settings.getString(WatchOptions.SCALING);
        String colour = settings.getString(WatchOptions.COLOUR);
        if (face.isEmpty()) {
            preferences.edit().putString(WatchOptions.SCALING, scaling).putString(WatchOptions.COLOUR, colour)
                    .putInt(WatchOptions.SPACING, spacing).apply();
        } else {
            if (!preferences.contains(PREFIX + face) && all(preferences).size() >= WatchOptions.MAX_PROFILES) {
                throw new IllegalArgumentException("Too many watch face profiles");
            }
            preferences.edit().putString(PREFIX + face, scaling + "," + colour + "," + spacing).apply();
        }
    }
}
