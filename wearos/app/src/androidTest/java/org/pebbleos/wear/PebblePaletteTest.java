package org.pebbleos.wear;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class PebblePaletteTest {
    @Test public void allColoursAndDitherPhasesMatchTheDisplayPreview() {
        // Reference hashes from rendering each RGB222 code in a 4 × 4 tile in the JS preview.
        assertEquals(0xe75eaa01, Arrays.hashCode(PebblePalette.create("raw")));
        assertEquals(0xc7c73bb1, Arrays.hashCode(PebblePalette.create("sunlight")));
        assertEquals(0xe9ddc181, Arrays.hashCode(PebblePalette.create("paper")));
        assertEquals(0x13603d0c, Arrays.hashCode(PebblePalette.create("mono")));
    }

    @Test public void colourModesUseTheSameOpaqueColoursAtEveryPosition() {
        int[] raw = PebblePalette.create("raw");
        int[] sunlight = PebblePalette.create("sunlight");
        int[] paper = PebblePalette.create("paper");
        for (int[] palette : new int[][]{raw, sunlight, paper}) {
            assertEquals(16 * 64, palette.length);
            for (int index = 0; index < palette.length; index++) {
                assertEquals(255, palette[index] >>> 24);
                assertEquals(palette[index % 64], palette[index]);
            }
        }
        assertEquals(0xffff0000, raw[48]);
        assertEquals(0xff00ff00, raw[12]);
        assertEquals(0xff0000ff, raw[3]);
        assertEquals(0xffe35462, sunlight[48]);
        assertEquals(0xffc1686d, paper[48]);
        assertEquals(0xff21282b, paper[0]);
        assertEquals(0xffe1e1d2, paper[63]);
    }

    @Test public void monochromeUsesSourceRowThenColumnForOrderedDithering() {
        int[] palette = PebblePalette.create("mono");
        assertEquals(16 * 64, palette.length);
        int dark = 0xff616663;
        int light = 0xffa1a39a;
        int[] redTile = {
            dark, dark, dark, light,
            light, dark, light, dark,
            dark, light, dark, dark,
            light, dark, light, dark
        };
        for (int phase = 0; phase < 16; phase++) {
            assertEquals(0xff21282b, palette[phase * 64]);
            assertEquals(redTile[phase], palette[phase * 64 + 48]);
            assertEquals(0xffe1e1d2, palette[phase * 64 + 63]);
        }
    }
}
