package org.pebbleos.wear;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public final class InteractionTest {
    @Test public void smoothTargetsTheGuestIntervalWithoutRemovingPowerLimits() {
        assertEquals(28, RenderPolicy.interval("smooth", false, 0));
        assertEquals(34, RenderPolicy.interval("balanced", false, 1));
        assertEquals(100, RenderPolicy.interval("saver", false, 0));
        assertEquals(100, RenderPolicy.interval("smooth", true, 0));
        assertEquals(100, RenderPolicy.interval("smooth", false, 2));
        assertEquals(100, RenderPolicy.interval("smooth", false, 3));
    }

    @Test public void menuGesturesPreserveSmallTapsThenAnchorBothDirections() {
        MenuPan pan = new MenuPan();
        for (int sign : new int[]{-1, 1}) {
            pan.begin(true, 130, 130);
            assertEquals(-1, pan.move(131, 130 + sign * 5));
            assertEquals(130 + sign * 5, pan.adjusted(130 + sign * 5));
            assertEquals(130 + sign * 12, pan.move(131, 130 + sign * 6));
            assertEquals(130 + sign * 12, pan.adjusted(130 + sign * 6));
            assertEquals(-1, pan.move(131, 130 + sign * 45));
            assertEquals(130 + sign * 51, pan.adjusted(130 + sign * 45));
        }
        assertEquals(259, pan.adjusted(259));
        pan.begin(true, 130, 130);
        assertEquals(118, pan.move(130, 60));
        assertEquals(54, pan.adjusted(60));
        assertEquals(0, pan.adjusted(0));
    }

    @Test public void horizontalAndThirdPartyGesturesRetainTheirCoordinates() {
        MenuPan pan = new MenuPan();
        pan.begin(true, 100, 100);
        assertEquals(-1, pan.move(130, 101));
        assertEquals(-1, pan.move(130, 200));
        assertEquals(200, pan.adjusted(200));
        pan.begin(false, 100, 100);
        for (int position = 100; position < 260; ++position) {
            assertEquals(-1, pan.move(100, position));
            assertEquals(position, pan.adjusted(position));
        }
    }

    @Test public void publishingDuringDrawKeepsFrontStableAndPresentsOnlyTheLatestFrame() {
        var frames = new DisplayFrames();
        var pixels = ByteBuffer.allocateDirect(260 * 260 * 4).order(ByteOrder.nativeOrder());
        pixels.putInt(0, 0xff111111);
        frames.publish(pixels, 1, true);
        var first = frames.present();
        assertEquals(1, first.version);
        assertTrue(first.legacy);
        assertEquals(0xff111111, first.image.getPixel(0, 0));
        pixels.putInt(0, 0xff222222);
        frames.publish(pixels, 2, false);
        assertEquals(0xff222222, frames.latestImage().getPixel(0, 0));
        pixels.putInt(0, 0xff333333);
        frames.publish(pixels, 3, false);
        assertEquals(0xff111111, first.image.getPixel(0, 0));
        var last = frames.present();
        assertNotSame(first.image, last.image);
        assertEquals(3, last.version);
        assertFalse(last.legacy);
        assertEquals(0xff333333, last.image.getPixel(0, 0));
        assertSame(last, frames.present());
        frames.publish(pixels, 4, false);
        assertSame(first, frames.present());
    }
}
