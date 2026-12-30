package org.pebbleos.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class WatchUpdateStateTest {
    private val update = WatchUpdateState(installed = 23, bundledVersion = 24)

    @Test
    fun preUpdateBackupIsDistinctFromApkTransfer() {
        val saving = update.copy(backingUp = true, progress = 64)
        assertFalse(saving.canSend)
        assertEquals("Backing up before update · 64%", saving.transferStatus)
        assertTrue(saving.copy(progress = null, backingUp = false).canSend)
    }

    @Test
    fun overviewDistinguishesTransfersApprovalAndVerifiedInstall() {
        assertEquals("Update available · Build 23 → 24", update.summary)
        assertEquals("Sending watch update · 39%", update.copy(progress = 39).summary)
        assertEquals("Verifying watch update…", update.copy(progress = 100).summary)
        assertEquals("Approve update on your watch", update.copy(awaitingApproval = true).summary)
        assertEquals("Watch up to date · Build 24", update.copy(installed = 24).summary)
        assertTrue(update.copy(interrupted = true).transferStatus.contains("retry"))
        assertTrue(update.copy(installed = null).summary.contains("unavailable"))
        assertTrue(update.copy(installed = 25).transferStatus.isEmpty())
    }

    @Test
    fun exportedApkMatchesPayloadAndRejectsIncompleteCopies() {
        val contents = "abc".toByteArray()
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val output = ByteArrayOutputStream()
        copyWatchApk(contents.inputStream(), output, 3, digest)
        assertArrayEquals(contents, output.toByteArray())
        assertThrows(IOException::class.java) {
            copyWatchApk(contents.inputStream(), ByteArrayOutputStream(), 5, digest)
        }
        assertThrows(IOException::class.java) {
            copyWatchApk(contents.inputStream(), ByteArrayOutputStream(), 3, "0".repeat(64))
        }
    }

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
