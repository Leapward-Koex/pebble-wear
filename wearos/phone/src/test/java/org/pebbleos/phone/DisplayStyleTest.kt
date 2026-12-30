package org.pebbleos.phone

import com.google.android.gms.wearable.DataMap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pebbleos.bridge.WatchOptions
import org.pebbleos.wear.DisplaySample

class DisplayStyleTest {
    @Test fun presetRoundTripsEveryControl() {
        assertEquals("area/paper/6", DisplayStyle().encode())
        for (scale in scaleNames.keys) {
            for (colour in colourNames.keys) {
                for (spacing in 0..WatchOptions.MAX_SPACING) {
                    val style = DisplayStyle(scale, colour, spacing)
                    assertEquals(style, DisplayStyle.decode(style.encode()))
                }
            }
        }
    }

    @Test fun ignoresInvalidPresets() {
        for (data in listOf(null, "", "area//0", "full/raw/-1", "area/paper/51", "invalid/paper/6", "area/raw/3/4",
            "area/raw/3/#123/50", "area/raw/3/FF112233/50", "area/raw/3/#12345Z/50",
            "area/raw/3/#123456/-1", "area/raw/3/#123456/101", "area/raw/3/#123456/")) {
            assertNull(DisplayStyle.decode(data))
        }
    }

    @Test fun oldPresetsKeepTheirThicknessAndOriginalGrid() {
        for (thickness in 0..WatchOptions.MAX_SPACING) {
            val style = DisplayStyle.decode("area/paper/$thickness")!!
            assertEquals(thickness, style.spacing)
            assertEquals(0xff1e2121.toInt(), style.gridColour)
            assertEquals(100, style.gridOpacity)
            assertFalse(style.customGrid)
            assertEquals("area/paper/$thickness", style.encode())
        }
    }

    @Test fun customGridSurvivesPresetsEvenWhenHidden() {
        assertEquals(0xff00aabb.toInt(), parseGridHex(" 00AaBb "))
        assertEquals("#00AABB", gridHex(0xff00aabb.toInt()))
        for (colour in gridColours.keys + 0xff00aabb.toInt()) {
            for (opacity in listOf(0, 1, 50, 100)) {
                val style = DisplayStyle(spacing = 25, gridColour = colour, gridOpacity = opacity)
                assertEquals(style, DisplayStyle.decode(style.encode()))
                assertEquals(opacity == 0, style.summary.contains("Grid off"))
            }
        }
    }

    @Test fun gridOptionsRoundTripOnlyOnWatchesAdvertisingBothKeys() {
        val style = DisplayStyle("inset", "mono", 12, 0xff00aabb.toInt(), 42)
        val map = DataMap()
        style.writeTo(map, supportsGrid = false)
        assertFalse(map.containsKey(WatchOptions.GRID_COLOUR))
        assertFalse(map.containsKey(WatchOptions.GRID_OPACITY))
        map.putInt(WatchOptions.GRID_COLOUR, style.gridColour)
        assertFalse(DisplayStyle.supportsGrid(map))
        assertEquals(DisplayStyle("inset", "mono", 12), DisplayStyle.read(map))
        style.writeTo(map, supportsGrid = true)
        assertTrue(DisplayStyle.supportsGrid(map))
        assertEquals(style, DisplayStyle.read(map))
        DisplayStyle().writeTo(map, supportsGrid = true)
        assertEquals(DisplayStyle(), DisplayStyle.read(map))
    }

    @Test fun sampleUsesPanelScaleAndDoesNotSplitDuplicatedLegacyPixels() {
        for (panel in listOf(432, 480)) {
            for (mode in listOf("area", "nearest", "full", "inset")) {
                assertEquals(panel / 180.0, DisplaySample.pixelPitch(panel, mode, 6, true), 0.00001)
            }
            assertEquals(panel / 260.0, DisplaySample.pixelPitch(panel, "full", 0, false), 0.00001)
            assertEquals(2.0, DisplaySample.pixelPitch(panel, "double", 6, false), 0.0)
            assertEquals(3.0, DisplaySample.pixelPitch(panel, "triple", 6, false), 0.0)
        }
        assertEquals(354 / 180.0, DisplaySample.pixelPitch(432, "inset", 20, false), 0.00001)
        assertEquals(394 / 180.0, DisplaySample.pixelPitch(480, "inset", 20, false), 0.00001)
    }

    @Test fun previewRespondsToEachControl() {
        val baseline = DisplaySample.render(480, "area", "paper", 6, false)
        assertEquals(480 * 480, baseline.size)
        for (scaling in scaleNames.keys - "area") {
            assertFalse(baseline.contentEquals(DisplaySample.render(480, scaling, "paper", 6, false)))
        }
        for (colour in colourNames.keys - "paper") {
            assertFalse(baseline.contentEquals(DisplaySample.render(480, "area", colour, 6, false)))
        }
        assertFalse(baseline.contentEquals(DisplaySample.render(480, "area", "paper", 0, false)))
        assertFalse(baseline.contentEquals(DisplaySample.render(480, "area", "paper", 6, false, -1, 100)))
        assertFalse(baseline.contentEquals(DisplaySample.render(480, "area", "paper", 6, false,
            WatchOptions.DEFAULT_GRID_COLOUR, 50)))
        for (scaling in scaleNames.keys) {
            assertArrayEquals(DisplaySample.render(480, scaling, "paper", 0, false),
                DisplaySample.render(480, scaling, "paper", 50, false, -1, 0))
        }
    }

    @Test fun insetRespectsTouchOnlyAndFixedSizesAreCentred() {
        val full = DisplaySample.render(480, "full", "raw", 0, true)
        val inset = DisplaySample.render(480, "inset", "raw", 0, true)
        assertArrayEquals(full, inset)
        val centred = DisplaySample.render(480, "double", "raw", 0, true)
        val cropped = DisplaySample.render(480, "triple", "raw", 0, true)
        assertEquals(0xff000000.toInt(), centred[59 * 480 + 240])
        assertEquals(0xffaaffff.toInt(), centred[60 * 480 + 240])
        assertEquals(0xffaaffff.toInt(), cropped[240])
    }
}
