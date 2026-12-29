package org.pebbleos.wear;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PixelScalerTest {
    @Test public void directAreaBlendsOnlyTheBoundaryAtFractionalScale() {
        int[] source = new int[180 * 180];
        for (int row = 0; row < 180; row++) {
            Arrays.fill(source, row * 180, row * 180 + 91, 0xff000000);
            Arrays.fill(source, row * 180 + 91, (row + 1) * 180, 0xffffffff);
        }
        int[] area = new PixelScaler(180, 480, "area", 0).render(source, null, null);
        int[] nearest = new PixelScaler(180, 480, "nearest", 0).render(source, null, null);
        int offset = 240 * 480;
        assertEquals(0xff000000, area[offset + 241]);
        assertEquals(0xff555555, area[offset + 242]);
        assertEquals(0xffffffff, area[offset + 243]);
        assertEquals(0xff000000, nearest[offset + 242]);
        assertEquals(0xffffffff, nearest[offset + 243]);
    }

    @Test public void gridStaysAlignedToTheArtworkAndLeavesTheSurroundBlack() {
        int[] source = new int[180 * 180];
        Arrays.fill(source, 0xffffffff);
        int[] image = new PixelScaler(180, 360, "double", 6).render(source, null, PebblePalette.create("paper"));
        int center = 180 * 360 + 180;
        assertEquals(0xff000000, image[0]);
        assertEquals(0xffe1e1d2, image[center]);
        assertEquals(image[center], image[center + 2]);
        assertEquals(image[center + 1], image[center + 360]);
        assertTrue((image[center + 1] & 255) < (image[center] & 255));
        assertTrue((image[center + 361] & 255) < (image[center + 1] & 255));
    }

    @Test public void incrementalRowsMatchACompleteRender() {
        var random = new Random(20261229);
        int[] source = new int[260 * 260];
        int[] raw = PebblePalette.create("raw");
        int[] palette = PebblePalette.create("mono");
        for (int index = 0; index < source.length; index++) {
            source[index] = raw[random.nextInt(64)];
        }
        for (int side : new int[]{180, 260}) {
            int[] samples = side == 180 ? LegacyFrame.sampleIndices() : null;
            for (String mode : new String[]{"full", "area", "nearest"}) {
                var scaler = new PixelScaler(side, 432, mode, 6);
                int[] first = scaler.render(source, samples, palette);
                int[] before = first.clone();
                for (int column = 0; column < 260; column++) {
                    source[131 * 260 + column] ^= 0xffffff;
                }
                int[] next = scaler.render(source, samples, palette);
                assertSame(first, next);
                assertFalse(Arrays.equals(before, next));
                var fresh = new PixelScaler(side, 432, mode, 6);
                assertArrayEquals(fresh.render(source, samples, palette), next);
            }
        }
    }
}
