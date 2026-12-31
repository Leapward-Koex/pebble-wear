package org.pebbleos.wear;

import java.util.function.BooleanSupplier;

/** Merge passive history reads while the guest cannot use them. Current values still flow. */
final class HeartHistoryRefresh {
    private boolean deferred;

    synchronized boolean readNow(boolean full, BooleanSupplier parked) {
        // Check under the same lock as resume, so a concurrent wake can't miss a pending read.
        // Full refreshes include permission changes, data removal and time corrections.
        deferred = !full && parked.getAsBoolean();
        return !deferred;
    }

    synchronized boolean resume() {
        boolean needed = deferred;
        deferred = false;
        return needed;
    }
}
