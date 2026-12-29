package org.pebbleos.wear;

import android.view.Display;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.wear.DisplayPolicy.Screen.*;

public final class DisplayPolicyTest {
    private final DisplayPolicy policy = new DisplayPolicy();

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
