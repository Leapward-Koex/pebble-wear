package org.pebbleos.wear;

import static org.pebbleos.bridge.DiagnosticWire.PHASE_LOCAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_NORMAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_OFF;

final class MotionSampling {
    private static final long CACHE_INTERVAL_NANOS = 500_000_000L;
    private int phase = PHASE_NORMAL;
    private long acceptFromNanos;
    private long nextRefreshNanos;
    private boolean adaptive;

    void adaptive(boolean enabled) {
        if (adaptive != enabled) {
            adaptive = enabled;
            nextRefreshNanos = 0;
        }
    }

    void resume(long nowNanos) {
        acceptFromNanos = nowNanos;
        nextRefreshNanos = 0;
    }

    void phase(int next, long nowNanos) {
        if (next != PHASE_NORMAL && next != PHASE_LOCAL && next != PHASE_OFF) {
            throw new IllegalArgumentException("Unknown motion phase");
        }
        if (next == PHASE_NORMAL && phase != PHASE_NORMAL) {
            // Android may still have a batch captured while forwarding was suspended.
            resume(nowNanos);
        }
        phase = next;
    }

    int periodMicros(int rawPeriod, boolean gesturesOrPeek, boolean constrained) {
        if (phase == PHASE_OFF) {
            return 0;
        }
        int period = rawPeriod;
        if (gesturesOrPeek) {
            period = period == 0 ? 40_000 : Math.min(period, 40_000);
        }
        return period == 0 ? 0 : Math.max(constrained ? 40_000 : 10_000, period);
    }

    boolean accepts(long sampleNanos) {
        return phase != PHASE_OFF && sampleNanos >= acceptFromNanos;
    }

    boolean forwards() {
        return phase == PHASE_NORMAL;
    }

    boolean shouldForward(long sampleNanos, int rawPeriod, long peekUntilMillis, int gestures, boolean detected) {
        if (!forwards() || !accepts(sampleNanos)) {
            return false;
        }
        if (!adaptive || rawPeriod > 0 || sampleNanos / 1_000_000L < peekUntilMillis || detected) {
            nextRefreshNanos = sampleNanos + CACHE_INTERVAL_NANOS;
            return true;
        }
        if (gestures == 0 || sampleNanos < nextRefreshNanos) {
            return false;
        }
        // Keep the guest's last sample fresh for synchronous peeks, using sensor time even in batches.
        if (nextRefreshNanos == 0 || sampleNanos - nextRefreshNanos >= CACHE_INTERVAL_NANOS) {
            nextRefreshNanos = sampleNanos;
        }
        nextRefreshNanos += CACHE_INTERVAL_NANOS;
        return true;
    }
}
