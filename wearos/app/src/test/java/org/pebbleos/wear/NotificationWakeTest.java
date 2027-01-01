package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NotificationWakeTest {
    private final NotificationWake wake = new NotificationWake();

    @Test public void autoWakeClosesItsCardOnceInEitherCallbackOrder() {
        wake.request(100);
        wake.interactive(120);
        wake.popupChanged(7, 1, 450);
        assertEquals(7, wake.timeout());
        assertEquals(0, wake.timeout());

        wake.request(10_000);
        wake.popupChanged(8, 2, 10_100);
        wake.interactive(10_500);
        assertEquals(8, wake.timeout());
    }

    @Test public void timeoutLeavesReplacementAndAlreadyClosedPopupsAlone() {
        for (int replacement : new int[]{0, 5}) {
            wake.request(0);
            wake.popupChanged(4, 1, 200);
            wake.interactive(300);
            wake.popupChanged(replacement, 2, 400);
            assertEquals(0, wake.timeout());
        }
    }

    @Test public void userInputOrLeavingTheAppCancelsAutoClose() {
        wake.request(100);
        wake.interactive(200);
        wake.popupChanged(1, 1, 300);
        wake.cancel();
        assertEquals(0, wake.timeout());
        assertFalse(wake.canShowAmbient(2));
    }

    @Test public void failedWakeCannotClaimALaterWristRaiseOrPopup() {
        wake.request(100);
        wake.popupChanged(1, 1, 200);
        wake.interactive(10_000);
        assertEquals(0, wake.timeout());
        wake.request(20_000);
        wake.interactive(20_100);
        wake.popupChanged(2, 2, 30_000);
        assertEquals(0, wake.timeout());
    }

    @Test public void ambientFramesRemainPrivateUntilThePopupIsGoneAndRedrawn() {
        assertTrue(wake.canShowAmbient(1));
        wake.popupChanged(1, 1, 100);
        assertFalse(wake.canShowAmbient(2));
        wake.popupChanged(0, 3, 500);
        assertFalse(wake.canShowAmbient(3));
        assertTrue(wake.canShowAmbient(4));
    }
}
