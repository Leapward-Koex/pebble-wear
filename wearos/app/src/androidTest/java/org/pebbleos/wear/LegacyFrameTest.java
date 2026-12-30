package org.pebbleos.wear;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LegacyFrameTest {
    private static final int SIDE = 260;
    private static final int LEGACY = 180;
    private static final int COMPOSITOR_STEP = 45_371;

    private static int[] scaledFrame() {
        int[] pixels = new int[SIDE * SIDE];
        for (int row = 0; row < SIDE; row++) {
            int sourceRow = (row * COMPOSITOR_STEP) >>> 16;
            for (int column = 0; column < SIDE; column++) {
                int sourceColumn = (column * COMPOSITOR_STEP) >>> 16;
                pixels[row * SIDE + column] = 0xff000000 | (sourceRow * LEGACY + sourceColumn);
            }
        }
        return pixels;
    }

    @Test public void recoversEverySourcePixelFromFixedPointScaling() {
        int[] pixels = scaledFrame();
        assertTrue(LegacyFrame.matches(pixels));
        int[] samples = LegacyFrame.sampleIndices();
        assertEquals(LEGACY * LEGACY, samples.length);
        for (int source = 0; source < samples.length; source++) {
            assertEquals(0xff000000 | source, pixels[samples[source]]);
        }
    }

    @Test public void toleratesRoundClippingButRejectsAnInteriorOverlay() {
        int[] pixels = scaledFrame();
        for (int row = 0; row < SIDE; row++) {
            for (int column = 0; column < SIDE; column++) {
                if (Math.hypot(row - 130, column - 130) > 129) {
                    pixels[row * SIDE + column] = 0xff000000;
                }
            }
        }
        assertTrue(LegacyFrame.matches(pixels));
        pixels[130 * SIDE + 130] = 0xffffffff;
        assertFalse(LegacyFrame.matches(pixels));
    }

    @Test public void rejectsNativeAndShiftedFrames() {
        int[] pixels = scaledFrame();
        System.arraycopy(pixels, 0, pixels, 1, pixels.length - 1);
        assertFalse(LegacyFrame.matches(pixels));
        for (int index = 0; index < pixels.length; index++) {
            pixels[index] = 0xff000000 | index;
        }
        assertFalse(LegacyFrame.matches(pixels));
    }

    @Test public void requiresDetailAlongBothAxes() {
        int[] pixels = new int[SIDE * SIDE];
        Arrays.fill(pixels, 0xff000000);
        assertFalse(LegacyFrame.matches(pixels));
        Arrays.fill(pixels, 0xffffffff);
        assertFalse(LegacyFrame.matches(pixels));
        for (int row = 0; row < SIDE; row++) {
            Arrays.fill(pixels, row * SIDE, (row + 1) * SIDE, 0xff000000 | ((row * COMPOSITOR_STEP) >>> 16));
        }
        assertFalse(LegacyFrame.matches(pixels));
    }

    @Test public void directBufferDetectionDoesNotChangePixelsOrPosition() {
        int[] frame = scaledFrame();
        var words = java.nio.ByteBuffer.allocateDirect(frame.length * Integer.BYTES)
                .order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
        words.put(frame);
        assertTrue(LegacyFrame.matchesBuffer(words));
        assertEquals(frame.length, words.position());
        int[] copy = new int[frame.length];
        words.rewind();
        words.get(copy);
        assertArrayEquals(frame, copy);
        words.put(130 * SIDE + 130, 0xffffffff);
        assertFalse(LegacyFrame.matchesBuffer(words));
    }
}
