package org.pebbleos.wear;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TouchControlsTest {
    private static final int SECOND_FINGER = 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT;

    private static void send(PebbleView view, int action, float... heights) {
        var properties = new MotionEvent.PointerProperties[heights.length];
        var coordinates = new MotionEvent.PointerCoords[heights.length];
        for (int index = 0; index < heights.length; index++) {
            properties[index] = new MotionEvent.PointerProperties();
            properties[index].id = index;
            properties[index].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coordinates[index] = new MotionEvent.PointerCoords();
            coordinates[index].x = 240 + index * 64;
            coordinates[index].y = heights[index];
        }
        long timestamp = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(timestamp, timestamp, action, heights.length,
                properties, coordinates, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            view.onTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static void swipeFromBottom(PebbleView view) {
        send(view, MotionEvent.ACTION_DOWN, 452);
        send(view, MotionEvent.ACTION_UP, 175);
    }

    @Test public void singleFingerBottomSwipeIsReservedOnlyInStandardMode() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var launches = new AtomicInteger();
            var view = new PebbleView(instrumentation.getTargetContext(), launches::incrementAndGet);
            view.layout(0, 0, 480, 480);
            swipeFromBottom(view);
            assertEquals(1, launches.get());
            view.touchOnly(true);
            swipeFromBottom(view);
            assertEquals(1, launches.get());
            view.touchOnly(false);
            swipeFromBottom(view);
            assertEquals(2, launches.get());
        });
    }

    @Test public void bothFingersMustRiseAndTheAppListOpensOnce() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> {
            var launches = new AtomicInteger();
            var view = new PebbleView(instrumentation.getTargetContext(), launches::incrementAndGet);
            view.layout(0, 0, 480, 480);
            view.touchOnly(true);
            send(view, MotionEvent.ACTION_DOWN, 350);
            send(view, MotionEvent.ACTION_POINTER_DOWN | SECOND_FINGER, 350, 360);
            send(view, MotionEvent.ACTION_POINTER_UP | SECOND_FINGER, 168, 355);
            send(view, MotionEvent.ACTION_UP, 168);
            assertEquals(0, launches.get());
            send(view, MotionEvent.ACTION_DOWN, 350);
            send(view, MotionEvent.ACTION_POINTER_DOWN | SECOND_FINGER, 350, 360);
            send(view, MotionEvent.ACTION_CANCEL, 140, 150);
            assertEquals(0, launches.get());
            send(view, MotionEvent.ACTION_DOWN, 350);
            send(view, MotionEvent.ACTION_POINTER_DOWN | SECOND_FINGER, 350, 360);
            send(view, MotionEvent.ACTION_MOVE, 230, 245);
            send(view, MotionEvent.ACTION_POINTER_UP | SECOND_FINGER, 150, 160);
            send(view, MotionEvent.ACTION_UP, 120);
            assertEquals(1, launches.get());
        });
    }
}
