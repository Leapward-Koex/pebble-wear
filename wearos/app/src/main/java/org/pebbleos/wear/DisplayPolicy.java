package org.pebbleos.wear;

import android.view.Display;

final class DisplayPolicy {
    enum Screen { INTERACTIVE, AMBIENT, HIDDEN }

    private static final int[] RETRY_MS = {40, 100, 250, 500, 1000};
    private boolean ambientRequested;
    private boolean wakeRequested;
    private boolean wasAwake;
    private int retry;
    private boolean transitioning;

    void enterAmbient() {
        ambientRequested = true;
        wakeRequested = false;
        wasAwake = true;
        retry = 0;
    }

    void wake() {
        ambientRequested = false;
        wakeRequested = true;
        retry = 0;
    }

    Screen resolve(boolean resumed, int display, boolean interactive, boolean alwaysOn) {
        boolean visible = display == Display.STATE_ON || display == Display.STATE_UNKNOWN;
        boolean awake = visible && interactive;
        if (!resumed) {
            ambientRequested = false;
            wakeRequested = false;
            wasAwake = false;
            transitioning = false;
            retry = 0;
            return Screen.HIDDEN;
        }
        if (awake && !wasAwake) {
            ambientRequested = false;
        }
        wasAwake = awake;
        if (awake) {
            wakeRequested = false;
        }
        // Display, power and Wear callbacks can each arrive first on wrist raise.
        transitioning = wakeRequested || (visible != interactive);
        if (!transitioning) {
            retry = 0;
        }
        if (display == Display.STATE_OFF) {
            return Screen.HIDDEN;
        }
        if (awake && !ambientRequested) {
            return Screen.INTERACTIVE;
        }
        return alwaysOn ? Screen.AMBIENT : Screen.HIDDEN;
    }

    int nextRetryMillis() {
        if (transitioning && retry < RETRY_MS.length) {
            return RETRY_MS[retry++];
        }
        return 0;
    }

    boolean transitioning() {
        return transitioning;
    }
}
