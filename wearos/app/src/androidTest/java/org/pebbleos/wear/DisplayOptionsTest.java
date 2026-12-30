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
        assertEquals(DEFAULT_GRID_COLOUR, defaults.getInt(GRID_COLOUR));
        assertEquals(DEFAULT_GRID_OPACITY, defaults.getInt(GRID_OPACITY, -1));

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
        assertEquals(MAX_SPACING, defaults.getInt(SPACING_LIMIT));
        for (int percent = 0; percent <= MAX_SPACING; percent++) {
            spacing.putInt(SPACING, percent);
            assertEquals(percent, roundTrip(spacing).getInt(SPACING, -1));
        }
        var saved = roundTrip(command("read"));
        assertEquals("triple", saved.getString(SCALING));
        assertEquals("mono", saved.getString(COLOUR));
        assertEquals(MAX_SPACING, saved.getInt(SPACING, -1));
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
        for (int percent : new int[]{-1, MAX_SPACING + 1}) {
            spacing.putInt(SPACING, percent);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(spacing));
        }
        assertEquals(before, roundTrip(command("read")));
    }

    @Test public void profilesOverrideOnlyTheirFaceAndRejectPartialEdits() throws IOException {
        var request = command(APPEARANCE);
        request.putString(ACTIVE_FACE, "Winter");
        var style = new DataMap();
        style.putString(SCALING, "nearest");
        style.putString(COLOUR, "sunlight");
        style.putInt(SPACING, 10);
        style.putInt(GRID_COLOUR, 0xff112233);
        style.putInt(GRID_OPACITY, 0);
        request.putDataMap(APPEARANCE, style);
        var saved = roundTrip(request);
        assertEquals(DEFAULT_COLOUR, saved.getString(COLOUR));
        assertEquals(style, saved.getDataMap(PROFILES).getDataMap("Winter"));
        var preferences = context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
        assertEquals(style, DisplayProfiles.read(preferences, "Winter"));
        assertEquals(DEFAULT_SPACING, DisplayProfiles.read(preferences, "Summer").getInt(SPACING));
        style.putInt(SPACING, MAX_SPACING + 1);
        assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
        assertEquals(10, DisplayProfiles.read(preferences, "Winter").getInt(SPACING));
        style.putInt(SPACING, 2);
        request.putString(ACTIVE_FACE, "");
        var general = roundTrip(request);
        assertEquals(2, general.getInt(SPACING));
        assertEquals(10, DisplayProfiles.read(preferences, "Winter").getInt(SPACING));
        request.remove(APPEARANCE);
        assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
        request.putString(ACTIVE_FACE, "Winter");
        assertTrue(roundTrip(request).getDataMap(PROFILES).isEmpty());
        assertEquals(style, DisplayProfiles.read(preferences, "Winter"));
    }

    @Test public void oldCompanionsPreserveGeneralAndPerFaceGridValues() throws IOException {
        var prefs = context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
        prefs.edit().putString("profile.Summer", "area,raw,9").apply();
        var request = command(APPEARANCE);
        request.putString(ACTIVE_FACE, "");
        var style = DisplayProfiles.read(prefs, "");
        style.putInt(GRID_COLOUR, 0xff123456);
        style.putInt(GRID_OPACITY, 75);
        request.putDataMap(APPEARANCE, style);
        var saved = roundTrip(request);
        assertEquals(0xff123456, saved.getInt(GRID_COLOUR));
        assertEquals(75, saved.getInt(GRID_OPACITY));
        var summer = saved.getDataMap(PROFILES).getDataMap("Summer");
        assertEquals(9, summer.getInt(SPACING));
        assertEquals(DEFAULT_GRID_COLOUR, summer.getInt(GRID_COLOUR));
        assertEquals(DEFAULT_GRID_OPACITY, summer.getInt(GRID_OPACITY));

        request.putString(ACTIVE_FACE, "Winter");
        style.putInt(GRID_COLOUR, 0xffffffff);
        style.putInt(GRID_OPACITY, 0);
        roundTrip(request);
        style.remove(GRID_COLOUR);
        style.remove(GRID_OPACITY);
        style.putInt(SPACING, 13);
        roundTrip(request);
        request.putString(ACTIVE_FACE, "");
        style.putInt(SPACING, 18);
        var reply = roundTrip(request);
        assertEquals(18, reply.getInt(SPACING));
        assertEquals(0xff123456, reply.getInt(GRID_COLOUR));
        assertEquals(75, reply.getInt(GRID_OPACITY));
        var winter = reply.getDataMap(PROFILES).getDataMap("Winter");
        assertEquals(13, winter.getInt(SPACING));
        assertEquals(0xffffffff, winter.getInt(GRID_COLOUR));
        assertEquals(0, winter.getInt(GRID_OPACITY, -1));
    }

    @Test public void invalidGridEditsAreRejectedAtomically() throws IOException {
        var prefs = context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
        var before = roundTrip(command("read"));
        for (String face : new String[]{"", "Winter"}) {
            var request = command(APPEARANCE);
            request.putString(ACTIVE_FACE, face);
            var style = DisplayProfiles.read(prefs, face);
            style.putInt(SPACING, 20);
            request.putDataMap(APPEARANCE, style);
            style.putInt(GRID_COLOUR, 0x80112233);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            style.putInt(GRID_COLOUR, 0xff112233);
            for (int percent : new int[]{-1, 101}) {
                style.putInt(GRID_OPACITY, percent);
                assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            }
            style.putString(GRID_OPACITY, "25");
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            style.remove(GRID_OPACITY);
            assertThrows(IllegalArgumentException.class, () -> roundTrip(request));
            assertEquals(before, roundTrip(command("read")));
        }
    }
}
