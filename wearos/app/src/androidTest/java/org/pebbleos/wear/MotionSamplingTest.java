package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_LOCAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_NORMAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_OFF;

public final class MotionSamplingTest {
    private static final long MILLIS = 1_000_000L;
    private final MotionSampling motion = new MotionSampling();

    private boolean gestureSample(long millis, boolean detected) {
        return motion.shouldForward(millis * MILLIS, 0, 0, 1, detected);
    }

    @Test public void gestureOnlySeedsThenSendsThirtyRefreshesPerFifteenSecondRun() {
        motion.adaptive(true);
        int sent = 0;
        for (int index = 0; index < 375; index++) {
            long time = 10_000L + index * 40L;
            if (gestureSample(time, false)) {
                assertTrue(time >= 10_000L + sent * 500L);
                assertTrue(time < 10_000L + sent * 500L + 40L);
                sent++;
            }
        }
        assertEquals(30, sent);
    }

    @Test public void detectedShakeAndDoubleTapAlwaysReachTheGuestImmediately() {
        motion.adaptive(true);
        assertTrue(gestureSample(1000, false));
        assertFalse(gestureSample(1040, false));
        assertTrue(gestureSample(1080, true));
        assertTrue(motion.shouldForward(1320 * MILLIS, 0, 0, 2, true));
        assertFalse(gestureSample(1500, false));
        assertTrue(gestureSample(1820, false));
    }

    @Test public void rawAndPeekOverridesApplyToEverySampleIncludingBatchedEvents() {
        motion.adaptive(true);
        assertTrue(gestureSample(1000, false));
        for (int time = 1010; time <= 1200; time += 10) {
            assertTrue(motion.shouldForward(time * MILLIS, 10_000, 0, 1, false));
        }
        assertFalse(gestureSample(1240, false));
        for (int time = 1280; time < 1880; time += 40) {
            assertTrue(motion.shouldForward(time * MILLIS, 0, 1880, 1, false));
        }
        assertFalse(motion.shouldForward(1880 * MILLIS, 0, 1880, 1, false));
        assertFalse(motion.shouldForward(2400 * MILLIS, 0, 1880, 0, false));
    }

    @Test public void disablingAdaptiveMotionRestoresTheEntireStreamWithoutReregistration() {
        motion.adaptive(true);
        assertTrue(gestureSample(1000, false));
        assertFalse(gestureSample(1040, false));
        motion.adaptive(false);
        for (int time = 1080; time < 1800; time += 40) {
            assertTrue(gestureSample(time, false));
        }
        motion.adaptive(true);
        assertTrue(gestureSample(1800, false));
        motion.adaptive(true);
        assertFalse(gestureSample(1840, false));
    }

    @Test public void resumingDiscardsExpiredBatchesAndSeedsTheNewSession() {
        motion.adaptive(true);
        assertTrue(gestureSample(1000, false));
        motion.resume(1120 * MILLIS);
        assertFalse(gestureSample(1080, true));
        assertTrue(gestureSample(1120, false));
        assertFalse(gestureSample(1160, false));
        assertTrue(gestureSample(9000, false));
        assertFalse(gestureSample(9040, false));
    }

    @Test public void diagnosticPhasesOverrideRawRequestsGesturesPeeksAndSettingChanges() {
        motion.adaptive(true);
        assertTrue(gestureSample(1000, false));
        motion.phase(PHASE_LOCAL, 1040 * MILLIS);
        assertFalse(motion.shouldForward(1080 * MILLIS, 10_000, 1800, 1, true));
        motion.adaptive(false);
        assertFalse(gestureSample(1120, true));
        motion.phase(PHASE_OFF, 1160 * MILLIS);
        assertFalse(gestureSample(1200, true));
        motion.adaptive(true);
        motion.phase(PHASE_NORMAL, 1240 * MILLIS);
        assertFalse(gestureSample(1200, true));
        assertTrue(gestureSample(1240, false));
        assertFalse(gestureSample(1280, false));
    }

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
