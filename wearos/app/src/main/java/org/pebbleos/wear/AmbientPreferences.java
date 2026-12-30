package org.pebbleos.wear;

import android.content.SharedPreferences;
import com.google.android.gms.wearable.DataMap;
import org.pebbleos.bridge.AmbientStyle;
import org.pebbleos.bridge.WatchOptions;

final class AmbientPreferences {
    private AmbientPreferences() {}

    static void apply(SharedPreferences preferences, DataMap request) {
        if (!(request.get(AmbientStyle.KEY) instanceof String encoded) || !AmbientStyle.valid(encoded)
                || !(request.get(WatchOptions.AOD_DATE) instanceof Boolean date)
                || !(request.get(WatchOptions.AOD_BATTERY) instanceof Boolean battery)) {
            throw new IllegalArgumentException("Invalid minimal clock settings");
        }
        preferences.edit().putString(AmbientStyle.KEY, encoded)
                .putBoolean(WatchOptions.AOD_DATE, date)
                .putBoolean(WatchOptions.AOD_BATTERY, battery).apply();
    }

    static void reply(SharedPreferences preferences, DataMap reply) {
        reply.putString(AmbientStyle.KEY, preferences.getString(AmbientStyle.KEY, AmbientStyle.DEFAULT));
    }
}
