package org.pebbleos.phone

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WatchUpdateTaskTest {
    private val state = MutableStateFlow(WatchUpdateState(installed = 23, bundledVersion = 24))
    private val transfer = WatchUpdateTask(state)

    @Test fun serviceRunsBackupAndSendOnceWithoutAnActivityObserver() = runBlocking {
        val events = mutableListOf<String>()
        transfer.prepare(true, { progress ->
            events += "backup"
            progress(100)
            assertTrue(state.value.backingUp)
        }) { progress ->
            events += "send"
            assertFalse(state.value.backingUp)
            assertEquals(0, state.value.progress)
            progress(100)
            assertFalse(state.value.awaitingApproval)
            assertEquals("Verifying watch update…", state.value.transferStatus)
            "Ready"
        }
        assertTrue(events.isEmpty())
        assertFalse(state.value.canSend)
        assertTrue(transfer.run())
        assertFalse(transfer.run())
        assertEquals(listOf("backup", "send"), events)
        assertNull(state.value.progress)
        assertTrue(state.value.awaitingApproval)
        assertFalse(state.value.canSend)
    }

    @Test fun failedOrCancelledStartCannotSendLater() = runBlocking {
        transfer.prepare(false, { error("unexpected backup") }) { error("unexpected send") }
        transfer.startFailed()
        assertTrue(state.value.canSend)
        assertFalse(transfer.run())
        transfer.prepare(true, { error("unexpected backup") }) { error("unexpected send") }
        transfer.cancel()
        assertFalse(transfer.run())
        assertTrue(state.value.canSend)
        assertFalse(state.value.backingUp)
    }

    @Test fun failedBackupNeverSendsAnApk() = runBlocking {
        transfer.prepare(true, { throw IOException() }) { "Unexpected send" }
        assertFalse(transfer.run())
        assertTrue(state.value.canSend)
        assertTrue(state.value.notice.contains("Backup failed"))
        assertFalse(state.value.backingUp)
    }

    @Test fun cancellingDuringBackupStopsTheServiceJobAndAllowsRetry() = runBlocking {
        transfer.prepare(true, { awaitCancellation() }) { error("unexpected send") }
        val service = launch(start = CoroutineStart.UNDISPATCHED) { transfer.run() }
        transfer.cancel()
        transfer.prepare(false, { error("unexpected backup") }) { "Ready" }
        service.join()
        assertTrue(service.isCancelled)
        assertEquals(0, state.value.progress)
        assertTrue(transfer.run())
        assertTrue(state.value.awaitingApproval)
    }

    @Test fun lateProgressFromACancelledSendCannotOverwriteTheRetry() = runBlocking {
        lateinit var oldProgress: (Int) -> Unit
        transfer.prepare(false, { error("unexpected backup") }) { progress ->
            oldProgress = progress
            awaitCancellation()
        }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { transfer.run() }
        transfer.cancel()
        transfer.prepare(false, { error("unexpected backup") }) { progress ->
            progress(15)
            oldProgress(99)
            assertEquals(15, state.value.progress)
            "Ready"
        }
        assertTrue(transfer.run())
        first.join()
        assertTrue(state.value.awaitingApproval)
    }

    @Test fun serviceLossAndConnectionLossLeaveTransferResumable() = runBlocking {
        transfer.prepare(false, { error("unexpected backup") }) { progress ->
            progress(42)
            awaitCancellation()
        }
        val service = launch(start = CoroutineStart.UNDISPATCHED) { transfer.run() }
        assertEquals(42, state.value.progress)
        assertFalse(transfer.run())
        service.cancelAndJoin()
        assertTrue(state.value.interrupted)
        assertTrue(state.value.canSend)

        transfer.prepare(false, { error("unexpected backup") }) { throw IOException("Link closed.") }
        assertFalse(transfer.run())
        assertTrue(state.value.interrupted)
        assertTrue(state.value.canSend)
        assertFalse(state.value.awaitingApproval)
    }
}
