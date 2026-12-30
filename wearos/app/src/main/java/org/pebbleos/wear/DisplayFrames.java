package org.pebbleos.wear;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import java.nio.ByteBuffer;

/** Binder writes only to the back buffer. The main thread swaps buffers when it draws. */
final class DisplayFrames {
    static final class Frame {
        final Bitmap image = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888);
        long version;
        boolean legacy;
    }

    private Frame front = new Frame();
    private Frame back = new Frame();
    private boolean pending;

    void publish(ByteBuffer source, long version, boolean legacy) {
        back.legacy = legacy;
        source.position(0);
        back.image.copyPixelsFromBuffer(source);
        back.version = version;
        pending = true;
    }

    void restore(Bitmap image, long version) {
        new Canvas(back.image).drawBitmap(image, 0, 0, null);
        int[] restored = new int[260 * 260];
        back.image.getPixels(restored, 0, 260, 0, 0, 260, 260);
        back.legacy = LegacyFrame.matches(restored);
        back.version = version;
        pending = true;
    }

    Bitmap latestImage() {
        return pending ? back.image : front.image;
    }

    Frame present() {
        if (pending) {
            Frame previous = front;
            front = back;
            back = previous;
            pending = false;
        }
        return front;
    }
}
