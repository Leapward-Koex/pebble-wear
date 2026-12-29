package org.pebbleos.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchUpdateStateTest {
    private val update = WatchUpdateState(installed = 23, bundledVersion = 24)

    @Test
    fun installedVersionIsComparedWithTheBundledWatchBuild() {
        assertTrue(update.bundled)
        assertTrue(update.canSend)
        assertFalse(update.copy(installed = 24).canSend)
        assertFalse(update.copy(installed = 25).canSend)
        assertTrue(update.copy(installed = 24, bundledVersion = 25).canSend)
    }

    @Test
    fun missingPayloadDoesNotOfferAnUpdate() {
        val missing = WatchUpdateState(installed = 23)
        assertFalse(missing.bundled)
        assertFalse(missing.canSend)
    }

    @Test
    fun onlyKnownPositiveInstalledVersionsAreEligible() {
        assertFalse(update.copy(installed = null).canSend)
        assertFalse(update.copy(installed = -1).canSend)
        assertFalse(update.copy(installed = 0).canSend)
        assertTrue(update.copy(installed = 1).canSend)
    }

    @Test
    fun checkingTransferringOrWaitingForApprovalBlocksAnotherSend() {
        assertFalse(update.copy(checking = true).canSend)
        assertFalse(update.copy(progress = 0).canSend)
        assertFalse(update.copy(progress = 100).canSend)
        assertFalse(update.copy(awaitingApproval = true).canSend)
    }
}
