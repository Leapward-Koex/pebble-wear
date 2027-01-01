package org.pebbleos.wear;

import android.view.Display;
import java.util.function.LongSupplier;

final class DisplayPolicy {
    enum Screen { INTERACTIVE, AMBIENT, HIDDEN }
    private enum Wake { NONE, RECHECK, SIGNALED, PROVISIONAL }

    private static final int[] RETRY_MS = {40, 100, 250, 500, 1000};
    private static final long AMBIENT_SETTLE_MS = 300;
    private static final long WAKE_SETTLE_MS = 100;
    private static final long WAKE_TIMEOUT_MS = 2000;
    private final LongSupplier elapsedMillis;
    private long ambientDeadline;
    private Wake wake = Wake.NONE;
    private long wakeStarted;
    private boolean panelWasOn;
    private boolean wasInteractive;
    private boolean wakeProgressed;
    private int retry;
    private boolean transitioning;

    DisplayPolicy(LongSupplier elapsedMillis) {
        this.elapsedMillis = elapsedMillis;
    }

    void enterAmbient() {
        if (ambientDeadline == 0) {
            ambientDeadline = elapsedMillis.getAsLong() + AMBIENT_SETTLE_MS;
            retry = 0;
        }
        cancelWake();
    }

    void wake() {
        ambientDeadline = 0;
        long now = elapsedMillis.getAsLong();
        if ((wake != Wake.PROVISIONAL && wake != Wake.SIGNALED) || now - wakeStarted >= WAKE_TIMEOUT_MS) {
            wake = Wake.SIGNALED;
            wakeStarted = now;
            retry = 0;
        }
    }

    // Resume and window focus can precede both power readings. Neither proves a wake.
    void recheck() {
        if (wake == Wake.NONE) {
            wake = Wake.RECHECK;
            retry = 0;
        }
    }

    void cancelWake() {
        wake = Wake.NONE;
    }

    Screen resolve(boolean resumed, int display, boolean interactive, boolean alwaysOn) {
        long now = elapsedMillis.getAsLong();
        // Handler retries can be delayed by deep sleep or a paused activity.
        boolean expired = (wake == Wake.SIGNALED || wake == Wake.PROVISIONAL)
                && now - wakeStarted >= WAKE_TIMEOUT_MS;
        if (expired) cancelWake();
        wakeProgressed = false;
        if (!resumed) {
            // A screen-on broadcast can precede resume. Keep the hint without polling while paused.
            if (wake != Wake.SIGNALED) cancelWake();
            ambientDeadline = 0;
            transitioning = false;
            retry = 0;
            return Screen.HIDDEN;
        }
        boolean panelOn = display == Display.STATE_ON;
        boolean visible = panelOn || display == Display.STATE_UNKNOWN;
        boolean awake = visible && interactive;
        // Enter can lead the panel into doze or arrive after a quick raise with no matching exit.
        if (!awake || (ambientDeadline != 0 && panelOn && now >= ambientDeadline)) {
            ambientDeadline = 0;
        }
        // A Wear ambient exit or SCREEN_ON can be the last callback on a wrist raise.
        // After settling, require one corroborating reading. Never promote a suspended panel.
        boolean corroborated = panelOn || (display == Display.STATE_DOZE && interactive);
        if (awake || (wake == Wake.PROVISIONAL && (!corroborated || panelOn != panelWasOn))) {
            cancelWake();
        } else if (wake == Wake.SIGNALED && corroborated && now - wakeStarted >= WAKE_SETTLE_MS) {
            // Allow a quick wrist raise, but never keep the guest active indefinitely on one signal.
            wake = Wake.PROVISIONAL;
            retry = 0;
        }
        // Display, power and Wear callbacks can each arrive first on wrist raise.
        transitioning = wake != Wake.NONE || (!expired && visible != interactive) || ambientDeadline != 0;
        wakeProgressed = (panelOn && !panelWasOn) || (interactive && !wasInteractive);
        if (!transitioning || wakeProgressed) {
            retry = 0;
        }
        panelWasOn = panelOn;
        wasInteractive = interactive;
        if (display == Display.STATE_OFF) {
            return Screen.HIDDEN;
        }
        if ((awake && ambientDeadline == 0) || wake == Wake.PROVISIONAL) {
            return Screen.INTERACTIVE;
        }
        return alwaysOn ? Screen.AMBIENT : Screen.HIDDEN;
    }

    int nextRetryMillis() {
        if (wake == Wake.PROVISIONAL) {
            // A single non-waking Handler check at the original signal's deadline.
            return (int) Math.max(1, WAKE_TIMEOUT_MS - (elapsedMillis.getAsLong() - wakeStarted));
        }
        if (!transitioning) {
            return 0;
        }
        if (retry < RETRY_MS.length) {
            return RETRY_MS[retry++];
        }
        cancelWake();
        transitioning = false;
        return 0;
    }

    boolean keepPendingRetry() {
        return transitioning && retry > 0;
    }

    boolean wakeProgressed() {
        return wakeProgressed;
    }

    boolean transitioning() {
        return transitioning;
    }
}
