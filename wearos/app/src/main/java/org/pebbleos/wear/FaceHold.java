package org.pebbleos.wear;

final class FaceHold {
    private static final int QUICK_HOLD_MS = 300;
    private static final int STANDARD_MAX_MS = 500;
    private float startX, startY;
    private long deadline;
    private long foregroundRevision;
    private boolean pending;

    long begin(long downTime, int systemTimeout, float horizontal, float vertical, long revision) {
        // Keep extended accessibility delays and any system setting faster than the shortcut.
        int timeout = systemTimeout > STANDARD_MAX_MS ? systemTimeout : Math.min(systemTimeout, QUICK_HOLD_MS);
        deadline = downTime + timeout;
        startX = horizontal;
        startY = vertical;
        foregroundRevision = revision;
        pending = true;
        return deadline;
    }

    boolean moved(float horizontal, float vertical, float slop) {
        float deltaX = horizontal - startX;
        float deltaY = vertical - startY;
        return pending && deltaX * deltaX + deltaY * deltaY > slop * slop;
    }

    boolean pending() {
        return pending;
    }

    boolean ready(long eventTime, long revision) {
        return pending && eventTime >= deadline && revision == foregroundRevision;
    }

    boolean cancel() {
        boolean wasPending = pending;
        pending = false;
        return wasPending;
    }
}
