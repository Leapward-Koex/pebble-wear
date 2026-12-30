package org.pebbleos.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        for (data in listOf(null, "", "area//0", "full/raw/-1", "area/paper/21", "invalid/paper/6", "area/raw/3/4")) {
            assertNull(DisplayStyle.decode(data))
        }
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
