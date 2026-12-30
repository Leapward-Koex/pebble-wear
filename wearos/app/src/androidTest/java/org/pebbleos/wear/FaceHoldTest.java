package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;

public final class FaceHoldTest {
    private final FaceHold hold = new FaceHold();

    @Test public void normalDelayCountsFromPhysicalDownEvenWhenInputArrivesLate() {
        for (int systemTimeout : new int[]{400, 500}) {
            assertEquals(1300, hold.begin(1000, systemTimeout, 120, 80, 7));
            assertFalse(hold.ready(1299, 7));
            assertTrue(hold.ready(1300, 7));
            assertTrue(hold.cancel());
            assertFalse(hold.ready(1600, 7));
            assertFalse(hold.cancel());
        }
    }

    @Test public void fasterSystemAndExtendedAccessibilityDelaysArePreserved() {
        for (int systemTimeout : new int[]{200, 750, 1000, 1500}) {
            long deadline = hold.begin(1100, systemTimeout, 180, 190, 3);
            assertEquals(1100 + systemTimeout, deadline);
            assertFalse(hold.ready(deadline - 1, 3));
            assertTrue(hold.ready(deadline, 3));
        }
    }

    @Test public void motionBeyondTouchSlopCancelsEvenIfTheFingerReturns() {
        hold.begin(1000, 400, 100, 120, 10);
        assertFalse(hold.moved(106, 128, 10));
        assertTrue(hold.moved(107, 128, 10));
        assertTrue(hold.cancel());
        assertFalse(hold.moved(100, 120, 10));
        assertFalse(hold.ready(1400, 10));
    }

    @Test public void aNewAppCannotInheritAHoldAndANewPressGetsItsOwnDeadline() {
        hold.begin(1000, 400, 100, 120, 10);
        assertFalse(hold.ready(1350, 11));
        hold.cancel();
        hold.begin(1400, 400, 200, 240, 11);
        assertFalse(hold.moved(200, 240, 10));
        assertFalse(hold.ready(1600, 11));
        assertTrue(hold.ready(1800, 11));
    }
}
