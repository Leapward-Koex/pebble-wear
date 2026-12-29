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
            var view = new PebbleView(context, () -> {});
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
        } finally {
            context.deleteSharedPreferences(preferenceFile);
        }
    }
}
