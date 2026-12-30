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

    @Test public void centredGapsLeaveTheMiddleOfEachThreePixelCellUntouched() {
        int[] source = new int[180 * 180];
        Arrays.fill(source, 0xffffffff);
        int[] image = new PixelScaler(180, 540, "triple", 6).render(source, null, PebblePalette.create("paper"));
        int center = 271 * 540 + 271;
        assertEquals(0xff000000, image[0]);
        assertEquals(0xffe1e1d2, image[center]);
        assertEquals(image[center], image[center + 3]);
        assertEquals(image[center - 1], image[center + 1]);
        assertEquals(image[center + 1], image[center + 540]);
        assertTrue((image[center + 1] & 255) < (image[center] & 255));
        assertTrue((image[center + 541] & 255) < (image[center + 1] & 255));
    }

    @Test public void twoTimesScaleResolvesAOnePanelPixelGapBetweenDistinctColours() {
        int[] source = new int[180 * 180];
        Arrays.fill(source, 0xffffffff);
        source[90 * 180 + 90] = 0xffff0000;
        int[] image = new PixelScaler(180, 360, "double", 50).render(source, null, null);
        int center = 181 * 360 + 181;
        assertEquals(0xffff0000, image[center]);
        for (int offset : new int[]{-360, -1, 1, 360}) {
            assertEquals(0xff1e2121, image[center + offset]);
            assertEquals(0xffffffff, image[center + offset * 2]);
        }
    }

    @Test public void fractionalSeamRemovesEqualAreaFromEachNeighbour() {
        PixelScaler.Axis axis = new PixelScaler.Axis(180, 480, "area", 6);
        assertEquals(89, axis.first[239]);
        assertEquals(90, axis.first[240]);
        assertEquals(236, axis.firstWeight[239]);
        assertEquals(236, axis.firstWeight[240]);
        assertEquals(90, axis.first[242]);
        assertEquals(91, axis.second[242]);
        assertEquals(150, axis.firstWeight[242]);
        assertEquals(65, axis.secondWeight[242]);
    }

    @Test public void everyWatchPixelMatchesTheCentredSourceApertures() {
        for (int source : new int[]{180, 260}) {
            for (int panel : new int[]{354, 394, 432, 480}) {
                double pitch = (double) panel / source;
                for (int gap : new int[]{0, 1, 6, 20, 38, 50}) {
                    double radius = pitch * (100 - gap) / 200.0;
                    double[] expected = new double[panel];
                    for (int cell = 0; cell < source; cell++) {
                        double center = (cell + 0.5) * pitch;
                        for (int sample = 0; sample < panel; sample++) {
                            double left = Math.max(sample, center - radius);
                            double right = Math.min(sample + 1, center + radius);
                            expected[sample] += Math.max(0, right - left);
                        }
                    }
                    for (String scaling : new String[]{"area", "nearest", "full", "inset"}) {
                        PixelScaler.Axis axis = new PixelScaler.Axis(source, panel, scaling, gap);
                        for (int sample = 0; sample < panel; sample++) {
                            int coverage = axis.firstWeight[sample] + axis.secondWeight[sample];
                            assertTrue(axis.first[sample] >= 0 && axis.second[sample] < source);
                            assertTrue(axis.firstWeight[sample] >= 0 && axis.secondWeight[sample] >= 0);
                            assertEquals(expected[sample], coverage / 256.0, 0.5 / 256 + 1e-9);
                        }
                    }
                }
            }
        }
    }

    @Test public void layoutUsesTheDetectedGridAndSnapsInsetsToWatchPixels() {
        assertEquals(260, DisplayGeometry.sourceSize(false, false, 6));
        assertEquals(180, DisplayGeometry.sourceSize(true, true, 6));
        assertEquals(260, DisplayGeometry.sourceSize(true, true, 0));
        assertEquals(180, DisplayGeometry.sourceSize(true, false, 0));
        assertEquals(354, DisplayGeometry.diameter(432, "inset", true, true));
        assertEquals(394, DisplayGeometry.diameter(480, "area", true, true));
        assertEquals(480, DisplayGeometry.diameter(480, "double", false, false));
        assertEquals(360, DisplayGeometry.diameter(480, "double", true, false));
        assertEquals(540, DisplayGeometry.diameter(480, "triple", true, false));
        assertEquals(-30, DisplayGeometry.origin(480, 540));
        assertEquals(39, DisplayGeometry.origin(432, 354));
        assertEquals(43, DisplayGeometry.origin(480, 394));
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
