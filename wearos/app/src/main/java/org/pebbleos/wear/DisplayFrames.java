package org.pebbleos.wear;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import java.nio.ByteBuffer;

/** Binder writes only to the back buffer. The main thread swaps buffers when it draws. */
final class DisplayFrames {
    static final class Frame {
        final Bitmap image = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888);
        long version;
    }

    private Frame front = new Frame();
    private Frame back = new Frame();
    private boolean pending;

    void publish(ByteBuffer source, long version) {
        source.position(0);
        back.image.copyPixelsFromBuffer(source);
        back.version = version;
        pending = true;
    }

    void restore(Bitmap image, long version) {
        new Canvas(back.image).drawBitmap(image, 0, 0, null);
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
