package org.pebbleos.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class PairingPlanTest {
    private val ready = PairingPlan(
        selected = true,
        enabled = true,
        installed = true,
        stopped = false,
        requested = false,
        confirmed = false,
        client = false,
        linked = false,
        registeringAgain = false
    )

    @Test
    fun watchSelectionAndRelayComeBeforeExistingConnectionState() {
        val previousWatch = ready.copy(requested = true, confirmed = true, linked = true)
        assertEquals(PairingStep.FIND, previousWatch.copy(selected = false, enabled = false).step)
        assertEquals(PairingStep.ENABLE, previousWatch.copy(enabled = false).step)
    }

    @Test
    fun pebbleMustBeInstalledAndOpenedEvenAfterAnEarlierRequest() {
        val requested = ready.copy(requested = true)
        assertEquals(PairingStep.INSTALL, requested.copy(installed = false, stopped = true).step)
        assertEquals(PairingStep.OPEN_FIRST, requested.copy(stopped = true).step)
    }

    @Test
    fun firstSetupMovesFromRegistrationToFinishUntilTheWatchResponds() {
        assertEquals(PairingStep.REGISTER, ready.step)
        assertEquals(PairingStep.FINISH, ready.copy(requested = true).step)
        assertEquals(PairingStep.FINISH, ready.copy(client = true).step)
        assertEquals(PairingStep.CONNECTED, ready.copy(client = true, linked = true).step)
    }

    @Test
    fun previouslyConfirmedWatchCanReconnectWithoutAnotherRequest() {
        assertEquals(PairingStep.FINISH, ready.copy(confirmed = true).step)
    }

    @Test
    fun addAgainOverridesPriorRegistrationUntilTheWatchResponds() {
        val retry = ready.copy(requested = true, confirmed = true, client = true, registeringAgain = true)
        assertEquals(PairingStep.REGISTER, retry.step)
        assertEquals(PairingStep.CONNECTED, retry.copy(linked = true).step)
    }
}
