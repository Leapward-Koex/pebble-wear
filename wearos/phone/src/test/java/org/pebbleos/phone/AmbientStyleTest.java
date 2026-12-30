package org.pebbleos.phone;

import java.io.IOException;
import java.util.Map;
import org.junit.Test;
import org.pebbleos.bridge.AmbientStyle;
import org.pebbleos.bridge.AmbientStyle.*;
import org.pebbleos.bridge.BackupSettings;
import org.pebbleos.bridge.WatchOptions;
import static org.junit.Assert.*;

public final class AmbientStyleTest {
    @Test public void freshAndLegacyWatchesUseOriginalMinimalClock() {
        var expected = new AmbientStyle(Layout.CLASSIC, Font.LIGHT, Ink.WHITE, DateLine.DAY_DATE, "");
        assertEquals(expected, AmbientStyle.decode(null));
        assertEquals(expected.encode(), AmbientStyle.DEFAULT);
        assertEquals(expected, AmbientStyle.decode(AmbientStyle.DEFAULT));
    }

    @Test public void everyStyleSurvivesSettingsAndBackupRoundTrips() throws IOException {
        for (Layout layout : Layout.values()) {
            for (Font font : Font.values()) {
                for (Ink ink : Ink.values()) {
                    for (DateLine date : DateLine.values()) {
                        for (String zone : new String[]{"", "UTC", "Asia/Tokyo", "America/New_York"}) {
                            var style = new AmbientStyle(layout, font, ink, date, zone);
                            assertTrue(AmbientStyle.valid(style.encode()));
                            assertEquals(style, AmbientStyle.decode(style.encode()));
                            var settings = Map.of(AmbientStyle.KEY, style.encode(), WatchOptions.AOD_DATE, false,
                                    WatchOptions.AOD_BATTERY, true);
                            assertEquals(settings, BackupSettings.decode(BackupSettings.encode(settings)));
                        }
                    }
                }
            }
        }
        assertEquals("New York", AmbientStyle.decode(AmbientStyle.DEFAULT + "America/New_York").city());
    }

    @Test public void rejectUnknownFieldsAndZonesRatherThanSilentlyShowingWrongTime() {
        for (String value : new String[]{null, "", "CLASSIC|LIGHT|WHITE|DAY_DATE",
                "HUGE|LIGHT|WHITE|DAY_DATE|", "CLASSIC|BAD|WHITE|DAY_DATE|",
                "CLASSIC|LIGHT|BAD|DAY_DATE|", "CLASSIC|LIGHT|WHITE|TIME|",
                AmbientStyle.DEFAULT + "Europe/Unknown", AmbientStyle.DEFAULT + "PST",
                AmbientStyle.DEFAULT + "GMT+4", AmbientStyle.DEFAULT + "UTC|EXTRA",
                AmbientStyle.DEFAULT + "X".repeat(128)}) {
            assertFalse(value, AmbientStyle.valid(value));
            assertEquals(AmbientStyle.DEFAULT, AmbientStyle.decode(value).encode());
        }
    }
}
