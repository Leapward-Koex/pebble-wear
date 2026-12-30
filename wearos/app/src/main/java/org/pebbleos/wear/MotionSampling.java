package org.pebbleos.wear;

import static org.pebbleos.bridge.DiagnosticWire.PHASE_LOCAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_NORMAL;
import static org.pebbleos.bridge.DiagnosticWire.PHASE_OFF;

final class MotionSampling {
    private int phase = PHASE_NORMAL;
    private long acceptFromNanos;

    void phase(int next, long nowNanos) {
        if (next != PHASE_NORMAL && next != PHASE_LOCAL && next != PHASE_OFF) {
            throw new IllegalArgumentException("Unknown motion phase");
        }
        if (next == PHASE_NORMAL && phase != PHASE_NORMAL) {
            // Android may still have a batch captured while forwarding was suspended.
            acceptFromNanos = nowNanos;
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
}
