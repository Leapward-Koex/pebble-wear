package org.pebbleos.wear;

import android.content.SharedPreferences;
import com.google.android.gms.wearable.DataMap;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.WatchOptions.DisplayProfile;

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
        String encoded = face.isEmpty() ? null : preferences.getString(PREFIX + face, null);
        DisplayProfile profile = encoded == null ? null : DisplayProfile.parse(encoded);
        if (profile != null) {
            settings.putString(WatchOptions.SCALING, profile.scaling());
            settings.putString(WatchOptions.COLOUR, profile.colour());
            settings.putInt(WatchOptions.SPACING, profile.spacing());
            settings.putInt(WatchOptions.GRID_COLOUR, profile.gridColour());
            settings.putInt(WatchOptions.GRID_OPACITY, profile.gridOpacity());
            return settings;
        }
        settings.putString(WatchOptions.SCALING, preferences.getString(WatchOptions.SCALING, WatchOptions.DEFAULT_SCALING));
        settings.putString(WatchOptions.COLOUR, preferences.getString(WatchOptions.COLOUR, WatchOptions.DEFAULT_COLOUR));
        settings.putInt(WatchOptions.SPACING, preferences.getInt(WatchOptions.SPACING, WatchOptions.DEFAULT_SPACING));
        settings.putInt(WatchOptions.GRID_COLOUR,
                preferences.getInt(WatchOptions.GRID_COLOUR, WatchOptions.DEFAULT_GRID_COLOUR));
        settings.putInt(WatchOptions.GRID_OPACITY,
                preferences.getInt(WatchOptions.GRID_OPACITY, WatchOptions.DEFAULT_GRID_OPACITY));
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
        if (settings == null || !(settings.get(WatchOptions.SCALING) instanceof String scaling)
                || !(settings.get(WatchOptions.COLOUR) instanceof String colour)
                || !(settings.get(WatchOptions.SPACING) instanceof Integer spacing)) {
            throw new IllegalArgumentException("Invalid display style");
        }
        // Older companions only send scaling, colour filter and spacing.
        DataMap grid = settings.containsKey(WatchOptions.GRID_COLOUR) || settings.containsKey(WatchOptions.GRID_OPACITY)
                ? settings : read(preferences, face);
        if (!(grid.get(WatchOptions.GRID_COLOUR) instanceof Integer gridColour)
                || !(grid.get(WatchOptions.GRID_OPACITY) instanceof Integer gridOpacity)) {
            throw new IllegalArgumentException("Invalid pixel grid");
        }
        var profile = new DisplayProfile(scaling, colour, spacing, gridColour, gridOpacity);
        if (face.isEmpty()) {
            preferences.edit().putString(WatchOptions.SCALING, scaling).putString(WatchOptions.COLOUR, colour)
                    .putInt(WatchOptions.SPACING, spacing).putInt(WatchOptions.GRID_COLOUR, gridColour)
                    .putInt(WatchOptions.GRID_OPACITY, gridOpacity).apply();
        } else {
            if (!preferences.contains(PREFIX + face) && all(preferences).size() >= WatchOptions.MAX_PROFILES) {
                throw new IllegalArgumentException("Too many watch face profiles");
            }
            preferences.edit().putString(PREFIX + face, profile.encode()).apply();
        }
    }
}
