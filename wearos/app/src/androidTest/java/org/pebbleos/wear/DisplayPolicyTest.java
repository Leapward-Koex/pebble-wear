package org.pebbleos.wear;

import android.view.Display;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.wear.DisplayPolicy.Screen.*;

public final class DisplayPolicyTest {
    private long elapsedMillis;
    private final DisplayPolicy policy = new DisplayPolicy(() -> elapsedMillis);

    private DisplayPolicy.Screen settle(int display, boolean interactive) {
        DisplayPolicy.Screen screen = policy.resolve(true, display, interactive, true);
        for (int attempt = 0; attempt < 6; attempt++) {
            // A provisional interactive screen draws immediately, before its final safety check.
            if (screen == INTERACTIVE) return screen;
            int delay = policy.nextRetryMillis();
            if (delay == 0) return screen;
            elapsedMillis += delay;
            screen = policy.resolve(true, display, interactive, true);
        }
        throw new AssertionError("Display checks did not stop");
    }

    @Test public void wristRaiseWithStalePowerRestoresTheFaceWithoutInput() {
        policy.enterAmbient();
        assertEquals(AMBIENT, settle(Display.STATE_DOZE, false));
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertEquals(INTERACTIVE, settle(Display.STATE_ON, false));
        assertTrue(elapsedMillis <= 400);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, false, true));
        assertEquals(2000 - elapsedMillis, policy.nextRetryMillis());
        policy.enterAmbient();
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));
    }

    @Test public void uncorroboratedWakeExpiresEvenWhenThereAreNoFurtherDisplayCallbacks() {
        for (boolean alwaysOn : new boolean[]{false, true}) {
            for (int panel : new int[]{Display.STATE_ON, Display.STATE_DOZE}) {
                boolean power = panel == Display.STATE_DOZE;
                DisplayPolicy.Screen dim = alwaysOn ? AMBIENT : HIDDEN;
                long start = elapsedMillis;
                policy.wake();
                assertEquals(dim, policy.resolve(true, panel, power, alwaysOn));
                elapsedMillis += policy.nextRetryMillis();
                assertEquals(dim, policy.resolve(true, panel, power, alwaysOn));
                elapsedMillis += policy.nextRetryMillis();
                assertEquals(INTERACTIVE, policy.resolve(true, panel, power, alwaysOn));
                assertTrue(policy.transitioning());
                assertFalse(policy.keepPendingRetry());
                int deadline = policy.nextRetryMillis();
                assertEquals(2000, elapsedMillis + deadline - start);
                elapsedMillis += deadline;
                assertEquals(dim, policy.resolve(true, panel, power, alwaysOn));
                assertEquals(0, policy.nextRetryMillis());
                elapsedMillis += 3_600_000;
                assertEquals(dim, policy.resolve(true, panel, power, alwaysOn));
            }
        }
    }

    @Test public void duplicateSignalsDoNotProlongTheFallbackAndARealWakeCancelsTheCheck() {
        policy.wake();
        elapsedMillis = 150;
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, false, false));
        elapsedMillis = 1500;
        policy.wake();
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, false, false));
        assertEquals(500, policy.nextRetryMillis());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, false));
        assertEquals(0, policy.nextRetryMillis());
        elapsedMillis += 60_000;
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, false));
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_OFF, false, false));
    }

    @Test public void delayedFallbackCheckDoesNotExtendWakeAfterSuspend() {
        policy.wake();
        elapsedMillis = 160;
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_DOZE, true, false));
        elapsedMillis += 60_000;
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_DOZE, true, false));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void wristRaiseWithStaleDozeRestoresTheFaceUntilPowerDrops() {
        policy.enterAmbient();
        assertEquals(AMBIENT, settle(Display.STATE_DOZE_SUSPEND, false));
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, true, true));
        assertEquals(INTERACTIVE, settle(Display.STATE_DOZE, true));
        assertTrue(elapsedMillis <= 400);
        assertEquals(AMBIENT, settle(Display.STATE_DOZE, false));
        assertEquals(AMBIENT, settle(Display.STATE_DOZE, true));
    }

    @Test public void wakeWithoutProgressCannotPromoteASleepingOrSuspendedWatch() {
        for (int state : new int[]{Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_ON_SUSPEND}) {
            policy.wake();
            assertEquals(AMBIENT, settle(state, state != Display.STATE_DOZE));
            assertEquals(AMBIENT, settle(Display.STATE_ON, false));
        }
    }

    @Test public void panelCatchingUpAfterWakeRequestsOneRedrawForAStaticFace() {
        policy.wake();
        assertEquals(INTERACTIVE, settle(Display.STATE_DOZE, true));
        assertFalse(policy.wakeProgressed());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertTrue(policy.wakeProgressed());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertFalse(policy.wakeProgressed());
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));
    }

    @Test public void foregroundRechecksCanCatchAMissedWakeButCannotForceOne() {
        policy.recheck();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());

        policy.recheck();
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));
        policy.recheck();
        assertEquals(AMBIENT, settle(Display.STATE_DOZE, true));
    }

    @Test public void screenOffCancelsPendingAndProvisionalWakes() {
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        policy.cancelWake();
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));

        policy.wake();
        assertEquals(INTERACTIVE, settle(Display.STATE_ON, false));
        policy.cancelWake();
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));
    }

    @Test public void sleepRoutineCanDisableAodDuringAFallbackAndTheNextRaiseStillWorks() {
        policy.wake();
        elapsedMillis = 140;
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, false, true));
        elapsedMillis = 1200;
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, false, false));
        assertEquals(800, policy.nextRetryMillis());
        elapsedMillis = 2000;
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_ON, false, false));
        assertEquals(0, policy.nextRetryMillis());

        elapsedMillis += 60_000;
        policy.wake();
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_DOZE, false, false));
        elapsedMillis += policy.nextRetryMillis();
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, false));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void delayedResumeCannotUseAnOldWakeToPromoteABrightPanel() {
        policy.wake();
        assertEquals(HIDDEN, policy.resolve(false, Display.STATE_DOZE, false, true));
        elapsedMillis += 60000;
        assertEquals(AMBIENT, settle(Display.STATE_ON, false));
    }

    @Test public void lateAmbientEntryAfterRaiseRecoversWithoutAnotherCallback() {
        policy.wake();
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        for (int attempt = 0; attempt < 5 && policy.transitioning(); attempt++) {
            int delay = policy.nextRetryMillis();
            assertTrue(delay > 0);
            elapsedMillis += delay;
            policy.resolve(true, Display.STATE_ON, true, true);
        }
        assertTrue(elapsedMillis > 0 && elapsedMillis <= 500);
        assertFalse(policy.transitioning());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void realDozeDuringTheGracePeriodStopsAllChecksUntilWake() {
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        elapsedMillis += policy.nextRetryMillis();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertFalse(policy.transitioning());
        assertEquals(0, policy.nextRetryMillis());
        elapsedMillis += 60000;
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE_SUSPEND, false, true));
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void explicitExitDoesNotWaitForTheGracePeriod() {
        policy.enterAmbient();
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_ON, true, false));
        policy.wake();
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, false));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void repeatedSignalsDoNotExtendAmbientEntryOrPromoteAnUnknownPanel() {
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        elapsedMillis += 250;
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        elapsedMillis += 250;
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_UNKNOWN, true, true));
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void wakeBroadcastWhilePausedRetriesOnlyAfterResume() {
        assertEquals(HIDDEN, policy.resolve(false, Display.STATE_DOZE, false, true));
        policy.wake();
        assertEquals(HIDDEN, policy.resolve(false, Display.STATE_DOZE, false, true));
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void panelProgressAfterAnAbandonedWakeAllowsPowerToCatchUp() {
        policy.wake();
        for (int attempt = 0; attempt < 10; attempt++) {
            assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
            elapsedMillis += policy.nextRetryMillis();
        }
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void aBrightPanelAloneNeverStartsTheEmulator() {
        policy.enterAmbient();
        for (int attempt = 0; attempt < 10; attempt++) {
            assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
            elapsedMillis += policy.nextRetryMillis();
        }
        assertTrue(elapsedMillis > 0 && elapsedMillis < 2000);
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void aNewPanelEdgeReplacesASlowPendingRetryButDuplicatesKeepIt() {
        policy.wake();
        int delay = 0;
        for (int attempt = 0; attempt < 5; attempt++) {
            assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
            delay = policy.nextRetryMillis();
        }
        assertEquals(1000, delay);
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertTrue(policy.keepPendingRetry());
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertFalse(policy.keepPendingRetry());
        assertEquals(40, policy.nextRetryMillis());
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertTrue(policy.keepPendingRetry());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertFalse(policy.keepPendingRetry());
        assertFalse(policy.transitioning());
    }

    @Test public void exitBeforePowerSettlesKeepsTheClockUntilAnAutomaticRetry() {
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE_SUSPEND, false, true));
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void powerBeforePanelKeepsTheClockUntilTheDisplayIsReady() {
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, true, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void missingExitCallbackRecoversOnThePanelAndPowerTransition() {
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
        policy.enterAmbient();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, true, true));
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_ON, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void systemAlwaysOnDoesNotControlAnAwakeDisplay() {
        for (boolean enabled : new boolean[]{true, false}) {
            assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, enabled));
            assertEquals(0, policy.nextRetryMillis());
        }
        policy.enterAmbient();
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_DOZE, false, false));
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertEquals(HIDDEN, policy.resolve(true, Display.STATE_OFF, false, true));
        assertEquals(0, policy.nextRetryMillis());
    }

    @Test public void pauseCancelsWakeAndResetDoesNotRequireInput() {
        policy.wake();
        assertEquals(AMBIENT, policy.resolve(true, Display.STATE_DOZE, false, true));
        assertTrue(policy.nextRetryMillis() > 0);
        assertEquals(HIDDEN, policy.resolve(false, Display.STATE_ON, true, true));
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void abandonedWakesDoNotPollIndefinitelyOrBootAnOffDisplay() {
        policy.wake();
        int total = 0;
        for (int attempt = 0; attempt < 20; attempt++) {
            assertEquals(HIDDEN, policy.resolve(true, Display.STATE_OFF, false, true));
            total += policy.nextRetryMillis();
        }
        assertTrue(total > 0 && total < 2000);
        assertEquals(0, policy.nextRetryMillis());
        assertEquals(INTERACTIVE, policy.resolve(true, Display.STATE_ON, true, true));
    }

    @Test public void suspendedPanelsStayDimEvenWithAnInteractivePowerSample() {
        for (int state : new int[]{Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_ON_SUSPEND}) {
            assertEquals(AMBIENT, policy.resolve(true, state, true, true));
            assertEquals(HIDDEN, policy.resolve(true, state, true, false));
        }
    }
}
