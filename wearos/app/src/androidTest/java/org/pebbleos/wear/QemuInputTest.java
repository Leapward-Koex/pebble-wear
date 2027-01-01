package org.pebbleos.wear;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public final class QemuInputTest {
    private final QemuInput input = new QemuInput();
    private final List<String> events = new ArrayList<>();
    private final List<Long> touchTimes = new ArrayList<>();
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
            touchTimes.add(System.nanoTime());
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

    @Test public void allTouchPixelsRoundTripThroughTheQemuController() {
        for (int pixel = 0; pixel < 260; pixel++) {
            int absolute = QemuMonitor.absoluteCoordinate(pixel);
            assertEquals(pixel, absolute * 260 / 32767);
        }
    }

    @Test public void angledMenuDragHasAVerticalAnchorThenTheActualFingerDisplacement() throws Exception {
        MenuPan pan = new MenuPan();
        for (int sign : new int[]{-1, 1}) {
            int x = 130 + sign * 12;
            int y = 130 + sign * 40;
            pan.begin(true, 130, 130);
            input.touch(true, 130, 130);
            int anchor = pan.move(x, y);
            int anchorX = pan.anchorX(x);
            assertTrue(Math.abs(anchor - 130) > 2 * Math.abs(anchorX - 130));
            assertEquals(sign * 34, pan.adjusted(y) - anchor);
            input.touch(true, anchorX, anchor);
            assertTrue(input.verticalPan());
            input.touch(true, x, pan.adjusted(y));
            input.touch(false, x, pan.adjusted(y));
            assertFalse(input.verticalPan());
            drain();
            assertEquals(List.of("touch 130,130", "touch " + anchorX + "," + anchor,
                    "touch " + x + "," + pan.adjusted(y), "release " + x + "," + pan.adjusted(y)), events);
            for (int i = 1; i < touchTimes.size(); i++) {
                assertTrue(touchTimes.get(i) - touchTimes.get(i - 1) >= TimeUnit.MILLISECONDS.toNanos(7));
            }
            events.clear();
            touchTimes.clear();
        }
    }

    @Test public void onlySmoothModeCanFollowTheLiveVerticalDragCadence() {
        input.touch(true, 130, 130);
        input.touch(true, 135, 140);
        assertFalse(input.verticalPan());
        input.touch(true, 135, 141);
        assertTrue(input.verticalPan());
        assertEquals(16, RenderPolicy.guestInterval(RenderPolicy.interval("smooth", false, 0), input.verticalPan()));
        assertEquals(34, RenderPolicy.guestInterval(RenderPolicy.interval("balanced", false, 0), true));
        assertEquals(100, RenderPolicy.guestInterval(RenderPolicy.interval("saver", false, 0), true));
        assertEquals(100, RenderPolicy.guestInterval(RenderPolicy.interval("smooth", true, 0), true));
        assertEquals(100, RenderPolicy.guestInterval(RenderPolicy.interval("smooth", false, 2), true));
        input.stopInput(true);
        assertFalse(input.verticalPan());
        assertEquals(28, RenderPolicy.guestInterval(28, input.verticalPan()));
        input.touch(true, 130, 130);
        input.touch(true, 145, 131);
        input.touch(true, 145, 190);
        assertFalse(input.verticalPan());
    }

    @Test public void aDiagonalMoveDoesNotDisplaceTheFirstDecisivePanPoint() throws Exception {
        input.touch(true, 100, 100);
        input.touch(true, 107, 114); // exactly 2:1 is still ambiguous to PebbleOS
        input.touch(true, 107, 115);
        input.touch(true, 107, 120);
        input.touch(true, 107, 190);
        input.touch(false, 107, 190);
        input.touch(true, 100, 100);
        input.touch(true, 88, 89);
        input.touch(true, 77, 89);
        input.touch(true, 50, 89);
        input.touch(false, 50, 89);
        drain();
        assertEquals(List.of("touch 100,100", "touch 107,114", "touch 107,115", "touch 107,190",
                "release 107,190", "touch 100,100", "touch 88,89", "touch 77,89", "touch 50,89",
                "release 50,89"), events);
    }

    @Test public void returningFromDiagonalTravelCannotTurnTheGestureIntoATap() throws Exception {
        input.touch(true, 100, 100);
        input.touch(true, 102, 103);
        input.touch(true, 112, 111);
        input.touch(true, 115, 115);
        input.touch(true, 100, 100);
        input.touch(false, 100, 100);
        drain();
        assertEquals(List.of("touch 100,100", "touch 102,103", "touch 112,111", "touch 100,100",
                "release 100,100"), events);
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
