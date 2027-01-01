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
    private static final long MAX_AOD_WAKE_MS = 60_000;
    private final LongSupplier elapsedMillis;
    private final LongSupplier screenTimeoutMillis;
    private long ambientDeadline;
    private boolean sawAmbientSleep;
    private boolean ambientAfterWake;
    private boolean showingInteractive;
    private Wake wake = Wake.NONE;
    private long wakeStarted;
    private long wakeLimit = WAKE_TIMEOUT_MS;
    private boolean panelWasOn;
    private boolean wasInteractive;
    private boolean wakeProgressed;
    private int retry;
    private boolean transitioning;

    DisplayPolicy(LongSupplier elapsedMillis, LongSupplier screenTimeoutMillis) {
        this.elapsedMillis = elapsedMillis;
        this.screenTimeoutMillis = screenTimeoutMillis;
    }

    void enterAmbient() {
        if (ambientDeadline == 0) {
            ambientDeadline = elapsedMillis.getAsLong() + AMBIENT_SETTLE_MS;
            retry = 0;
        }
        // A late entry alone doesn't invalidate the reading that confirmed an AOD raise.
        if (wake == Wake.PROVISIONAL && wakeLimit > WAKE_TIMEOUT_MS) {
            ambientAfterWake = true;
        } else {
            cancelWake();
        }
    }

    void updateAmbient() {
        // A subsequent Wear ambient tick can confirm sleep if the readings never converge.
        if (ambientAfterWake && elapsedMillis.getAsLong() >= ambientDeadline) cancelWake();
    }

    void wake() {
        ambientDeadline = 0;
        ambientAfterWake = false;
        long now = elapsedMillis.getAsLong();
        if ((wake != Wake.PROVISIONAL && wake != Wake.SIGNALED) || now - wakeStarted >= wakeLimit) {
            wake = Wake.SIGNALED;
            wakeStarted = now;
            wakeLimit = WAKE_TIMEOUT_MS;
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
        ambientAfterWake = false;
        wakeLimit = WAKE_TIMEOUT_MS;
    }

    Screen resolve(boolean resumed, int display, boolean interactive, boolean alwaysOn) {
        long now = elapsedMillis.getAsLong();
        if (!alwaysOn) wakeLimit = WAKE_TIMEOUT_MS;
        // Handler retries can be delayed by deep sleep or a paused activity.
        boolean expired = (wake == Wake.SIGNALED || wake == Wake.PROVISIONAL)
                && now - wakeStarted >= wakeLimit;
        if (expired) cancelWake();
        wakeProgressed = false;
        if (!resumed) {
            // A screen-on broadcast can precede resume. Keep the hint without polling while paused.
            if (wake != Wake.SIGNALED) cancelWake();
            ambientDeadline = 0;
            sawAmbientSleep = false;
            showingInteractive = false;
            transitioning = false;
            retry = 0;
            return Screen.HIDDEN;
        }
        boolean panelOn = display == Display.STATE_ON;
        boolean visible = panelOn || display == Display.STATE_UNKNOWN;
        boolean awake = visible && interactive;
        // The panel or power edge can precede the wake callback. Remember actual doze
        // through those mixed readings, but never infer a raise from a bright panel alone.
        if (!alwaysOn || awake || display == Display.STATE_OFF) {
            sawAmbientSleep = false;
        } else if (!interactive && (display == Display.STATE_DOZE || display == Display.STATE_DOZE_SUSPEND)) {
            sawAmbientSleep = true;
        }
        // A Wear ambient exit or SCREEN_ON can be the last callback on a wrist raise.
        // After settling, require one corroborating reading. Never promote a suspended panel.
        boolean corroborated = panelOn || (display == Display.STATE_DOZE && interactive);
        if (awake || (wake == Wake.PROVISIONAL && (!corroborated || panelOn != panelWasOn))) {
            cancelWake();
        } else if (wake == Wake.SIGNALED && corroborated && now - wakeStarted >= WAKE_SETTLE_MS) {
            if (sawAmbientSleep) {
                wakeLimit = Math.max(WAKE_TIMEOUT_MS, Math.min(screenTimeoutMillis.getAsLong(), MAX_AOD_WAKE_MS));
                sawAmbientSleep = false;
            }
            wake = Wake.PROVISIONAL;
            retry = 0;
        }
        // Keep an active face visible during the entry checks. A cold start still
        // waits for the panel to settle or an explicit wake before leaving ambient.
        boolean canShow = awake || wake == Wake.PROVISIONAL;
        boolean knownPanel = display != Display.STATE_UNKNOWN;
        if (!canShow || (knownPanel && now >= ambientDeadline)) {
            ambientDeadline = 0;
        }
        showingInteractive = canShow && (ambientDeadline == 0 || (showingInteractive && knownPanel));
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
        if (showingInteractive) {
            return Screen.INTERACTIVE;
        }
        return alwaysOn ? Screen.AMBIENT : Screen.HIDDEN;
    }

    int nextRetryMillis() {
        if (wake == Wake.PROVISIONAL) {
            // An entry check must never extend the original signal's deadline.
            long deadline = wakeStarted + wakeLimit;
            if (ambientDeadline != 0) deadline = Math.min(deadline, ambientDeadline);
            return (int) Math.max(1, deadline - elapsedMillis.getAsLong());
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
