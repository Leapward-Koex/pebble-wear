package org.pebbleos.wear;

import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.BatteryManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.wearable.DataMap;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.pebbleos.bridge.AmbientStyle;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.WatchOptions.*;

@RunWith(AndroidJUnit4.class)
public final class AmbientModesTest {
    private static final int SIDE = 360;

    @Test public void minimalDrawsOnBlackWithoutFirmwareAndOffClearsTheScreen() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        Bitmap clock = image();
        Bitmap dated = image();
        Bitmap withBattery = image();
        Bitmap off = image();
        instrumentation.runOnMainSync(() -> {
            var view = new PebbleView(context, ignored -> {});
            view.layout(0, 0, SIDE, SIDE);
            view.ambientOptions(AOD_MINIMAL, false, false);
            view.ambient(true);
            render(view, clock);
            view.ambientOptions(AOD_MINIMAL, true, false);
            render(view, dated);
            view.ambientOptions(AOD_MINIMAL, true, true);
            render(view, withBattery);
            view.ambientOptions(AOD_OFF, true, true);
            render(view, off);
        });
        int lit = litPixels(clock);
        assertTrue("Expected a visible clock on a mostly black screen", lit > 0 && lit < SIDE * SIDE / 5);
        assertFalse("Date setting had no effect", clock.sameAs(dated));
        var battery = context.getSystemService(BatteryManager.class);
        int level = battery == null ? -1 : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (level >= 0 && level <= 100) {
            assertFalse("Battery setting had no effect", dated.sameAs(withBattery));
        }
        assertEquals(0, litPixels(off));
    }

    private static Bitmap image() {
        return Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
    }

    @Test public void lowBitClockUsesOnlyWhiteOnBlackAndRespectsVisibility() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var clock = image();
        var hidden = image();
        var restored = image();
        instrumentation.runOnMainSync(() -> {
            var view = new PebbleView(instrumentation.getTargetContext(), ignored -> {});
            view.layout(0, 0, SIDE, SIDE);
            view.ambientOptions(AOD_MINIMAL, true, true);
            view.ambientCapabilities(true, true);
            view.ambient(true);
            render(view, clock);
            view.hidden(true);
            render(view, hidden);
            view.hidden(false);
            view.clockChanged();
            render(view, restored);
        });
        assertEquals(0, litPixels(hidden));
        assertTrue(litPixels(restored) > 0);
        assertTrue(litPixels(clock) > 0);
        assertLowBitSafe(clock);
    }

    @Test public void customLayoutsStayInsideRoundDisplayAndRespectLowBitOverride() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var colour = image();
        var lowBit = image();
        instrumentation.runOnMainSync(() -> {
            var view = new PebbleView(instrumentation.getTargetContext(), ignored -> {});
            view.layout(0, 0, SIDE, SIDE);
            view.ambient(true);
            for (var layout : AmbientStyle.Layout.values()) {
                String style = layout.name() + "|PIXEL|MINT|DAY_DATE|America/New_York";
                view.ambientOptions(AOD_MINIMAL, true, true, style);
                view.ambientCapabilities(false, true);
                render(view, colour);
                view.ambientCapabilities(true, true);
                render(view, lowBit);
                assertFalse(colour.sameAs(lowBit));
                int lit = litPixels(lowBit);
                assertTrue(lit > 0 && lit < SIDE * SIDE / 5);
                assertLowBitSafe(lowBit);
            }
        });
    }

    private static void assertLowBitSafe(Bitmap clock) {
        int radius = SIDE / 2 - 10;
        int[] row = new int[SIDE];
        for (int vertical = 0; vertical < SIDE; vertical++) {
            clock.getPixels(row, 0, SIDE, 0, vertical, SIDE, 1);
            for (int horizontal = 0; horizontal < SIDE; horizontal++) {
                if (row[horizontal] != Color.BLACK) {
                    assertEquals(Color.WHITE, row[horizontal]);
                    int offsetX = horizontal - SIDE / 2;
                    int offsetY = vertical - SIDE / 2;
                    assertTrue(offsetX * offsetX + offsetY * offsetY <= radius * radius);
                }
            }
        }
    }

    private static void render(PebbleView view, Bitmap image) {
        image.eraseColor(Color.MAGENTA);
        view.refreshAmbient();
        view.draw(new Canvas(image));
    }

    private static int litPixels(Bitmap image) {
        int[] pixels = new int[SIDE * SIDE];
        image.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
        int count = 0;
        for (int pixel : pixels) {
            if (pixel != Color.BLACK) {
                count++;
            }
        }
        return count;
    }

    @Test public void phoneOptionsRoundTripAndRejectInvalidValues() throws Exception {
        String preferenceFile = "ambient-test-" + System.nanoTime();
        var context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return super.getSharedPreferences(preferenceFile, mode);
            }
        };
        try {
            var read = new DataMap();
            read.putString(COMMAND, "read");
            var defaults = WatchLink.applyOptions(context, read);
            assertEquals(AOD_MINIMAL, defaults.getString(AOD_MODE));
            assertEquals(AmbientStyle.DEFAULT, defaults.getString(AmbientStyle.KEY));
            assertEquals(DEFAULT_AOD_DATE, defaults.getBoolean(AOD_DATE, !DEFAULT_AOD_DATE));
            assertEquals(DEFAULT_AOD_BATTERY, defaults.getBoolean(AOD_BATTERY, !DEFAULT_AOD_BATTERY));

            for (String setting : new String[]{AOD_DATE, AOD_BATTERY}) {
                var toggle = new DataMap();
                toggle.putString(COMMAND, setting);
                toggle.putBoolean(setting, !defaults.getBoolean(setting));
                WatchLink.applyOptions(context, DataMap.fromByteArray(toggle.toByteArray()));
                toggle.putString(setting, "invalid");
                assertThrows(IllegalArgumentException.class, () -> WatchLink.applyOptions(context, toggle));
            }
            var select = new DataMap();
            select.putString(COMMAND, AOD_MODE);
            for (String mode : new String[]{AOD_PEBBLE, AOD_MINIMAL, AOD_OFF}) {
                select.putString(AOD_MODE, mode);
                var reply = WatchLink.applyOptions(context, DataMap.fromByteArray(select.toByteArray()));
                assertEquals(mode, reply.getString(AOD_MODE));
            }
            select.putString(AOD_MODE, "invalid");
            assertThrows(IllegalArgumentException.class, () -> WatchLink.applyOptions(context, select));
            var saved = WatchLink.applyOptions(context, read);
            assertEquals(AOD_OFF, saved.getString(AOD_MODE));
            assertEquals(!DEFAULT_AOD_DATE, saved.getBoolean(AOD_DATE, DEFAULT_AOD_DATE));
            assertEquals(!DEFAULT_AOD_BATTERY, saved.getBoolean(AOD_BATTERY, DEFAULT_AOD_BATTERY));

            var custom = new DataMap();
            String style = "STACKED|MONO|AMBER|NUMERIC|Asia/Tokyo";
            custom.putString(COMMAND, AmbientStyle.KEY);
            custom.putString(AmbientStyle.KEY, style);
            custom.putBoolean(AOD_DATE, true);
            assertThrows(IllegalArgumentException.class, () -> WatchLink.applyOptions(context, custom));
            custom.putBoolean(AOD_BATTERY, false);
            var reply = WatchLink.applyOptions(context, DataMap.fromByteArray(custom.toByteArray()));
            assertEquals(style, reply.getString(AmbientStyle.KEY));
            assertTrue(reply.getBoolean(AOD_DATE));
            assertFalse(reply.getBoolean(AOD_BATTERY));
            custom.putString(AmbientStyle.KEY, "invalid");
            custom.putBoolean(AOD_DATE, false);
            assertThrows(IllegalArgumentException.class, () -> WatchLink.applyOptions(context, custom));
            saved = WatchLink.applyOptions(context, read);
            assertEquals(style, saved.getString(AmbientStyle.KEY));
            assertTrue(saved.getBoolean(AOD_DATE));
            assertEquals(AOD_OFF, saved.getString(AOD_MODE));
        } finally {
            context.deleteSharedPreferences(preferenceFile);
        }
    }
}
