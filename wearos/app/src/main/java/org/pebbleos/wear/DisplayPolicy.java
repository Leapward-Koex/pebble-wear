package org.pebbleos.wear;

import android.view.Display;
import java.util.function.LongSupplier;

final class DisplayPolicy {
    enum Screen { INTERACTIVE, AMBIENT, HIDDEN }

    private static final int[] RETRY_MS = {40, 100, 250, 500, 1000};
    private static final long AMBIENT_SETTLE_MS = 300;
    private final LongSupplier elapsedMillis;
    private long ambientDeadline;
    private boolean wakeRequested;
    private boolean panelWasOn;
    private boolean wasInteractive;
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
        wakeRequested = false;
    }

    void wake() {
        ambientDeadline = 0;
        wakeRequested = true;
        retry = 0;
    }

    Screen resolve(boolean resumed, int display, boolean interactive, boolean alwaysOn) {
        if (!resumed) {
            // A screen-on broadcast can precede resume. Keep the hint without polling while paused.
            ambientDeadline = 0;
            transitioning = false;
            retry = 0;
            return Screen.HIDDEN;
        }
        boolean panelOn = display == Display.STATE_ON;
        boolean visible = panelOn || display == Display.STATE_UNKNOWN;
        boolean awake = visible && interactive;
        // Enter can lead the panel into doze or arrive after a quick raise with no matching exit.
        if (!awake || (ambientDeadline != 0 && panelOn && elapsedMillis.getAsLong() >= ambientDeadline)) {
            ambientDeadline = 0;
        }
        if (awake) {
            wakeRequested = false;
        }
        // Display, power and Wear callbacks can each arrive first on wrist raise.
        transitioning = wakeRequested || (visible != interactive) || ambientDeadline != 0;
        if (!transitioning || (panelOn && !panelWasOn) || (interactive && !wasInteractive)) {
            retry = 0;
        }
        panelWasOn = panelOn;
        wasInteractive = interactive;
        if (display == Display.STATE_OFF) {
            return Screen.HIDDEN;
        }
        if (awake && ambientDeadline == 0) {
            return Screen.INTERACTIVE;
        }
        return alwaysOn ? Screen.AMBIENT : Screen.HIDDEN;
    }

    int nextRetryMillis() {
        if (!transitioning) {
            return 0;
        }
        if (retry < RETRY_MS.length) {
            return RETRY_MS[retry++];
        }
        wakeRequested = false;
        transitioning = false;
        return 0;
    }

    boolean keepPendingRetry() {
        return transitioning && retry > 0;
    }

    boolean transitioning() {
        return transitioning;
    }
}
