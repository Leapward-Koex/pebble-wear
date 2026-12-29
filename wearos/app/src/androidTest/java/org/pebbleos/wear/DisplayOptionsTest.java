package org.pebbleos.wear;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.WatchOptions.*;

@RunWith(AndroidJUnit4.class)
public final class DisplayOptionsTest {
    private final String preferenceFile = "display-test-" + System.nanoTime();
    private final Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences(preferenceFile, mode);
        }
    };

    @After public void cleanUp() {
        context.deleteSharedPreferences(preferenceFile);
    }

    private static DataMap command(String key) {
        var request = new DataMap();
        request.putString(COMMAND, key);
        return request;
    }

    private DataMap roundTrip(DataMap request) throws IOException {
        var reply = WatchLink.applyOptions(context, DataMap.fromByteArray(request.toByteArray()));
        return DataMap.fromByteArray(reply.toByteArray());
    }

    @Test public void displayOptionsRoundTripAndPreserveExistingSettings() throws IOException {
        context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE).edit()
                .putString(DISPLAY, "balanced").putString(AOD_MODE, AOD_PEBBLE)
                .putBoolean(AOD_BATTERY, true).putBoolean(KEEP_RUNNING, true).apply();
        var defaults = roundTrip(command("read"));
        assertEquals("area", defaults.getString(SCALING));
        assertEquals("paper", defaults.getString(COLOUR));
        assertEquals(6, defaults.getInt(SPACING, -1));

        var scaling = command(SCALING);
        for (String mode : new String[]{"area", "nearest", "full", "inset", "double", "triple"}) {
            scaling.putString(SCALING, mode);
            assertEquals(mode, roundTrip(scaling).getString(SCALING));
        }
        var colour = command(COLOUR);
        for (String filter : new String[]{"raw", "sunlight", "paper", "mono"}) {
            colour.putString(COLOUR, filter);
            assertEquals(filter, roundTrip(colour).getString(COLOUR));
        }
        var spacing = command(SPACING);
        for (int percent = 0; percent <= 20; percent++) {
            spacing.putInt(SPACING, percent);
            assertEquals(percent, roundTrip(spacing).getInt(SPACING, -1));
        }
        var saved = roundTrip(command("read"));
        assertEquals("triple", saved.getString(SCALING));
        assertEquals("mono", saved.getString(COLOUR));
        assertEquals(20, saved.getInt(SPACING, -1));
        assertEquals("balanced", saved.getString(DISPLAY));
        assertEquals(AOD_PEBBLE, saved.getString(AOD_MODE));
        assertTrue(saved.getBoolean(AOD_BATTERY));
        assertTrue(saved.getBoolean(KEEP_RUNNING));
    }

    @Test public void touchOnlyIsOptInAndRejectsMalformedChanges() throws IOException {
        var defaults = roundTrip(command("read"));
        assertTrue(defaults.containsKey(TOUCH_ONLY));
        assertFalse(defaults.getBoolean(TOUCH_ONLY));
        var option = command(TOUCH_ONLY);
        option.putBoolean(TOUCH_ONLY, true);
        assertTrue(roundTrip(option).getBoolean(TOUCH_ONLY));
        option.putString(TOUCH_ONLY, "false");
        assertThrows(IllegalArgumentException.class, () -> roundTrip(option));
        assertTrue(roundTrip(command("read")).getBoolean(TOUCH_ONLY));
        option.putBoolean(TOUCH_ONLY, false);
        assertFalse(roundTrip(option).getBoolean(TOUCH_ONLY));
    }

    @Test public void invalidRequestsLeaveSavedOptionsIntact() throws IOException {
        context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE).edit()
                .putString(SCALING, "inset").putString(COLOUR, "sunlight").putInt(SPACING, 13).apply();
        var before = roundTrip(command("read"));
        for (String key : new String[]{SCALING, COLOUR, SPACING}) {
            var request = command(key);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            request.putBoolean(key, true);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            request.putString(key, "6");
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
        }
        var spacing = command(SPACING);
        for (int percent : new int[]{-1, 21}) {
            spacing.putInt(SPACING, percent);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(spacing));
        }
        assertEquals(before, roundTrip(command("read")));
    }
}
