package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_LOCAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_NORMAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_OFF;

public final class MotionSamplingTest {
    private final MotionSampling motion = new MotionSampling();

    @Test public void localKeepsTheSameSensorDemandAndStopsForwarding() {
        assertTrue(motion.forwards());
        assertEquals(40_000, motion.periodMicros(0, true, false));
        motion.phase(PHASE_LOCAL, 500);
        assertTrue(motion.accepts(501));
        assertFalse(motion.forwards());
        assertEquals(0, motion.periodMicros(0, false, false));
        assertEquals(40_000, motion.periodMicros(0, true, false));
        assertEquals(20_000, motion.periodMicros(20_000, true, false));
        assertEquals(40_000, motion.periodMicros(20_000, true, true));
    }

    @Test public void offRejectsQueuedSamplesAndRestoresTheLatestRequest() {
        motion.phase(PHASE_OFF, 500);
        assertFalse(motion.accepts(499));
        assertFalse(motion.accepts(501));
        assertFalse(motion.forwards());
        assertEquals(0, motion.periodMicros(0, true, false));
        assertEquals(0, motion.periodMicros(10_000, false, false));
        motion.phase(PHASE_NORMAL, 700);
        assertFalse(motion.accepts(699));
        assertTrue(motion.accepts(700));
        assertTrue(motion.forwards());
        assertEquals(20_000, motion.periodMicros(20_000, false, false));
        assertEquals(0, motion.periodMicros(0, false, false));
    }

    @Test public void cancellingLocalDiscardsOnlyTheSuspendedBatch() {
        motion.phase(PHASE_LOCAL, 100);
        motion.phase(PHASE_NORMAL, 200);
        motion.phase(PHASE_NORMAL, 300);
        assertFalse(motion.accepts(150));
        assertTrue(motion.accepts(250));
        assertTrue(motion.forwards());
    }

    @Test public void invalidPhaseDoesNotAlterNormalSampling() {
        assertThrows(IllegalArgumentException.class, () -> motion.phase(-1, 500));
        assertTrue(motion.forwards());
        assertEquals(10_000, motion.periodMicros(5_000, false, false));
    }
}
