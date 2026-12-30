package org.pebbleos.wear;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Picture;
import android.graphics.RectF;
import android.os.Build;
import java.util.Random;
import org.junit.Test;
import org.pebbleos.bridge.WatchOptions;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

public final class DisplayShaderTest {
    @Test public void hardwareScalingMatchesSoftwareAcrossFrameAndGeometryChanges() {
        assumeTrue(Build.VERSION.SDK_INT >= 33);
        int[] pixels = new int[260 * 260];
        Random random = new Random(751);
        for (int index = 0; index < pixels.length; index++) {
            pixels[index] = 0xff000000 | random.nextInt();
        }
        Bitmap frame = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888);
        for (String colour : new String[]{"paper", "mono", "sunlight", "raw"}) {
            int[] palette = "raw".equals(colour) ? null : PebblePalette.create(colour);
            DisplayShader shader = new DisplayShader(palette,
                    WatchOptions.DEFAULT_GRID_COLOUR, WatchOptions.DEFAULT_GRID_OPACITY);
            frame.setPixels(pixels, 0, 260, 0, 0, 260, 260);
            check(shader, frame, pixels, palette, 1, 260, 432, "area", 6);
            check(shader, frame, pixels, palette, 1, 180, 480, "area", 0);
            check(shader, frame, pixels, palette, 1, 180, 480, "area", 6);
            check(shader, frame, pixels, palette, 1, 180, 480, "area", 38);
            check(shader, frame, pixels, palette, 1, 180, 360, "double", 50);
            for (int index = 0; index < pixels.length; index++) {
                pixels[index] ^= 0xffffff;
            }
            frame.setPixels(pixels, 0, 260, 0, 0, 260, 260);
            check(shader, frame, pixels, palette, 2, 180, 360, "double", 50);
            check(shader, frame, pixels, palette, 2, 180, 432, "nearest", 20);
            check(shader, frame, pixels, palette, 2, 180, 354, "full", 6);
            check(shader, frame, pixels, palette, 2, 260, 394, "full", 6);
            int grid = 0xffea4271;
            for (int opacity : new int[]{0, 35, 100}) {
                DisplayShader custom = new DisplayShader(palette, grid, opacity);
                check(custom, frame, pixels, palette, 2, 180, 360, "double", 50, grid, opacity);
                check(custom, frame, pixels, palette, 2, 260, 432, "area", 24, grid, opacity);
                check(custom, frame, pixels, palette, 2, 180, 480, "full", 0, grid, opacity);
            }
        }
    }

    private static void check(DisplayShader shader, Bitmap frame, int[] pixels, int[] palette,
                              long version, int side, int size, String mode, int spacing) {
        check(shader, frame, pixels, palette, version, side, size, mode, spacing,
                WatchOptions.DEFAULT_GRID_COLOUR, WatchOptions.DEFAULT_GRID_OPACITY);
    }

    private static void check(DisplayShader shader, Bitmap frame, int[] pixels, int[] palette,
                              long version, int side, int size, String mode, int spacing, int grid, int opacity) {
        Picture picture = new Picture();
        Canvas canvas = picture.beginRecording(size, size);
        shader.draw(canvas, frame, version, new RectF(0, 0, size, size), side, size, mode, spacing);
        picture.endRecording();
        Bitmap hardware = Bitmap.createBitmap(picture, size, size, Bitmap.Config.HARDWARE);
        Bitmap result = hardware.copy(Bitmap.Config.ARGB_8888, false);
        int[] actual = new int[size * size];
        result.getPixels(actual, 0, size, 0, 0, size, size);
        int[] samples = side == 180 ? LegacyFrame.sampleIndices() : null;
        int[] expected = new PixelScaler(side, size, mode, spacing, grid, opacity).render(pixels, samples, palette);
        for (int index = 0; index < actual.length; index++) {
            for (int shift = 0; shift < 32; shift += 8) {
                int difference = ((expected[index] >>> shift) & 255) - ((actual[index] >>> shift) & 255);
                if (Math.abs(difference) > 1) {
                    fail(mode + " at " + index + " expected " + Integer.toHexString(expected[index])
                            + " found " + Integer.toHexString(actual[index]));
                }
            }
        }
    }
}
