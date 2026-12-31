package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HeartHistoryRefreshTest {
    private final HeartHistoryRefresh history = new HeartHistoryRefresh();

    @Test public void parkedHeartBatchesRequestOnlyOneReadAtNaturalWake() {
        assertFalse(history.resume());
        for (int batch = 0; batch < 32; batch++) {
            assertFalse(history.readNow(false, () -> true));
        }
        assertTrue(history.resume());
        assertFalse(history.resume());
        assertTrue(history.readNow(false, () -> false));
        assertFalse(history.resume());
    }

    @Test public void explicitSyncOrRevocationReplacesDeferredWorkEvenWhileParked() {
        assertFalse(history.readNow(false, () -> true));
        assertTrue(history.readNow(true, () -> true));
        assertFalse(history.resume());
        assertFalse(history.readNow(false, () -> true));
        assertTrue(history.resume());
    }

    @Test public void veryShortWakeCanParkAgainBeforeWorkerStarts() {
        assertFalse(history.readNow(false, () -> true));
        assertTrue(history.resume());
        assertFalse(history.readNow(false, () -> true));
        assertTrue(history.resume());
        assertTrue(history.readNow(false, () -> false));
    }

    @Test public void ordinaryReadAfterWakeSatisfiesAnOutstandingRequest() {
        assertFalse(history.readNow(false, () -> true));
        assertTrue(history.readNow(false, () -> false));
        assertFalse(history.resume());
    }
}
