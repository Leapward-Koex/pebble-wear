package org.pebbleos.wear;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public final class QemuInputTest {
    private final QemuInput input = new QemuInput();
    private final List<String> events = new ArrayList<>();
    private long pressed, released;
    private final QemuInput.Sink sink = new QemuInput.Sink() {
        @Override public void key(int key, boolean down) {
            if (down) {
                pressed = System.nanoTime();
            } else {
                released = System.nanoTime();
            }
            events.add("key " + key + " " + down);
        }
        @Override public void touch(boolean down, int horizontal, int vertical) {
            events.add((down ? "touch " : "release ") + horizontal + "," + vertical);
        }
    };

    private void drain() throws Exception {
        while (input.hasPending()) {
            assertTrue(input.sendNext(sink));
        }
        assertFalse(input.sendNext(sink));
    }

    @Test public void movesPreserveGestureStartAndLastPointBeforeEachBoundary() throws Exception {
        for (int position = 0; position <= 200; position++) {
            input.touch(true, position, 15);
        }
        input.key(2, true);
        input.touch(true, 201, 15);
        input.touch(true, 204, 15);
        input.touch(false, 204, 15);
        input.key(2, false);
        input.touch(true, 14, 10);
        input.touch(false, 14, 10);
        drain();
        assertEquals(List.of("touch 0,15", "touch 1,15", "touch 11,15", "touch 200,15",
                "key 2 true", "touch 204,15", "release 204,15", "key 2 false",
                "touch 14,10", "release 14,10"), events);
        assertTrue(released - pressed >= TimeUnit.MILLISECONDS.toNanos(30));
    }

    @Test public void quickFlickPreservesPanThresholdAndEndEvenBeforeFirstDrain() throws Exception {
        input.touch(true, 55, 164);
        input.touch(true, 55, 154);
        input.touch(true, 55, 153);
        input.touch(true, 55, 140);
        input.touch(true, 55, 100);
        input.touch(false, 55, 100);
        drain();
        assertEquals(List.of("touch 55,164", "touch 55,154", "touch 55,153", "touch 55,100", "release 55,100"), events);
        events.clear();
        input.touch(true, 55, 164);
        input.touch(true, 55, 153);
        input.touch(false, 55, 153);
        drain();
        assertEquals(List.of("touch 55,164", "touch 55,153", "release 55,153"), events);
    }

    @Test public void parkReleasesHeldInputOnceAndResetsTheContact() throws Exception {
        input.key(0, true);
        input.touch(true, 30, 90);
        input.touch(true, 30, 85);
        input.stopInput(false);
        drain();
        input.releaseHeld(sink);
        input.releaseHeld(sink);
        input.touch(true, 40, 50);
        input.touch(true, 41, 51);
        input.touch(true, 42, 52);
        input.touch(false, 42, 52);
        drain();
        assertEquals(List.of("key 0 true", "touch 30,90", "touch 30,85", "release 30,85",
                "key 0 false", "touch 40,50", "touch 41,51", "touch 42,52", "release 42,52"), events);
    }

    @Test public void cancelledResumeCannotReplayStaleGestures() throws Exception {
        input.touch(true, 90, 90);
        input.key(1, true);
        input.stopInput(true);
        drain();
        input.releaseHeld(sink);
        assertTrue(events.isEmpty());
    }
}
