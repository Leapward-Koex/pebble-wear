package org.pebbleos.wear;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.DiagnosticWire.*;

public final class MotionTrialTest implements MotionTrial.Host {
    private final MotionTrial trial = new MotionTrial(this);
    private final TreeMap<Long, List<Runnable>> scheduled = new TreeMap<>();
    private final List<Integer> phases = new ArrayList<>();
    private final List<Long> samples = new ArrayList<>();
    private long clock;
    private int restores;
    private int deferCapture;
    private int failingPhase = -1;
    private Consumer<Boolean> pending;
    private boolean available = true;
    private boolean restoreFails;

    @Override public long now() { return clock; }
    @Override public boolean ready() { return available; }
    @Override public void restore() {
        restores++;
        if (restoreFails) {
            throw new IllegalStateException("Sensor unavailable");
        }
    }

    @Override public void configure(int phase) {
        phases.add(phase);
        if (phase == failingPhase) {
            throw new IllegalStateException("Motion unavailable");
        }
    }

    @Override public void schedule(long delay, Runnable task) {
        scheduled.computeIfAbsent(clock + delay, ignored -> new ArrayList<>()).add(task);
    }

    @Override public void capture(boolean ending, Consumer<Boolean> completed) {
        assertEquals(samples.size() % 2 == 1, ending);
        assertEquals(samples.size() / 2, trial.phase());
        samples.add(clock);
        if (samples.size() == deferCapture) {
            pending = completed;
        } else {
            completed.accept(true);
        }
    }

    private void advance(long duration) {
        long target = clock + duration;
        while (!scheduled.isEmpty() && scheduled.firstKey() <= target) {
            var entry = scheduled.pollFirstEntry();
            clock = Math.max(clock, entry.getKey());
            entry.getValue().forEach(Runnable::run);
        }
        clock = target;
    }

    private void connectedFor(long duration) {
        while (duration > 0) {
            long step = Math.min(duration, 5_000);
            advance(step);
            trial.heartbeat();
            duration -= step;
        }
    }

    private void assertRestoredOnce() {
        assertTrue(trial.finished());
        assertEquals(1, restores);
        int readings = samples.size();
        int starts = phases.size();
        String reason = trial.error();
        trial.finish("Duplicate stop");
        advance(80_000);
        assertEquals(reason, trial.error());
        assertEquals(readings, samples.size());
        assertEquals(starts, phases.size());
        assertEquals(1, restores);
    }

    @Test public void measuresThreeSeparateFifteenSecondWindowsWithLocalTiming() {
        trial.start();
        assertEquals(PHASE_NORMAL, trial.phase());
        assertEquals(15_000, trial.remainingMillis());
        connectedFor(1_000);
        assertEquals(1, samples.size());
        assertEquals(15_000 - (clock - samples.get(0)), trial.remainingMillis());
        connectedFor(44_000);
        assertEquals(PHASE_OFF, trial.phase());
        assertEquals(0, restores);
        connectedFor(5_000);
        assertEquals(List.of(PHASE_NORMAL, PHASE_LOCAL, PHASE_OFF), phases);
        assertEquals(6, samples.size());
        for (int first = 0; first < samples.size(); first += 2) {
            assertEquals(15_000, samples.get(first + 1) - samples.get(first));
            if (first > 0) {
                assertTrue(samples.get(first) > samples.get(first - 1));
            }
        }
        assertEquals("", trial.error());
        assertRestoredOnce();
    }

    @Test public void cancellingLocalIgnoresTheDelayedBaseline() {
        deferCapture = 3;
        trial.start();
        connectedFor(16_000);
        assertEquals(PHASE_LOCAL, trial.phase());
        trial.finish("Cancelled");
        pending.accept(true);
        assertEquals("Cancelled", trial.error());
        assertRestoredOnce();
    }

    @Test public void lostContactDuringOffRestoresAfterTheLastHeartbeatExpires() {
        trial.start();
        connectedFor(32_000);
        assertEquals(PHASE_OFF, trial.phase());
        advance(12_999);
        assertFalse(trial.finished());
        advance(1);
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void lateHeartbeatCannotReviveContactBeforeTheTimerRuns() {
        trial.start();
        connectedFor(32_000);
        assertEquals(PHASE_OFF, trial.phase());
        assertFalse(trial.finished());
        clock += 13_001;
        trial.heartbeat();
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void delayedFinalReadingCannotSucceedBeforeTheTimeoutTaskRuns() {
        deferCapture = 6;
        trial.start();
        connectedFor(65_000);
        assertFalse(trial.finished());
        clock += 5_001;
        pending.accept(true);
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void failedPhaseChangeRestoresBeforeCollectingAnotherReading() {
        failingPhase = PHASE_OFF;
        trial.start();
        connectedFor(32_000);
        assertEquals(List.of(PHASE_NORMAL, PHASE_LOCAL, PHASE_OFF), phases);
        assertEquals(4, samples.size());
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void stalledCaptureCannotExtendTheOverallTimeout() {
        deferCapture = 3;
        trial.start();
        connectedFor(69_999);
        assertFalse(trial.finished());
        advance(1);
        assertTrue(trial.finished());
        pending.accept(true);
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void failedFinalCaptureDoesNotPublishSuccess() {
        deferCapture = 6;
        trial.start();
        connectedFor(48_000);
        assertFalse(trial.finished());
        pending.accept(false);
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void failedSensorRestorationIsReportedToThePhone() {
        restoreFails = true;
        trial.start();
        connectedFor(50_000);
        assertEquals(6, samples.size());
        assertTrue(trial.error().contains("restore"));
        assertRestoredOnce();
    }

    @Test public void losingTheForegroundDuringACaptureStopsBeforeTheNextPhase() {
        deferCapture = 2;
        trial.start();
        connectedFor(16_000);
        available = false;
        pending.accept(true);
        assertEquals(List.of(PHASE_NORMAL), phases);
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }

    @Test public void anUnavailableWatchDoesNotReconfigureMotion() {
        available = false;
        trial.start();
        assertTrue(phases.isEmpty());
        assertTrue(samples.isEmpty());
        assertFalse(trial.error().isEmpty());
        assertRestoredOnce();
    }
}
