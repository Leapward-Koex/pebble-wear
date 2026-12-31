package org.pebbleos.phone

import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import java.io.IOException

/** Main-thread handoff from a visible screen to the foreground service. */
internal class WatchUpdateTask(private val current: MutableStateFlow<WatchUpdateState>) {
    private var pending: (suspend () -> String)? = null
    private var running: Job? = null
    val isRunning get() = running != null

    fun prepare(
        protect: Boolean,
        backup: suspend ((Int) -> Unit) -> Unit,
        send: suspend ((Int) -> Unit) -> String
    ) {
        check(current.value.canSend)
        pending = {
            val job = currentCoroutineContext().job
            val progress: (Int) -> Unit = { percent ->
                if (job.isActive && running === job) current.value = current.value.copy(progress = percent)
            }
            if (protect) {
                backup(progress)
                job.ensureActive()
                current.value = current.value.copy(progress = 0, backingUp = false)
            }
            send(progress)
        }
        current.value = current.value.copy(progress = 0, backingUp = protect, interrupted = false, notice = "")
    }

    // Only the service claims the request. Cancelling its job also closes the Wear channel.
    suspend fun run(): Boolean {
        val operation = pending ?: return false
        pending = null
        val job = currentCoroutineContext().job
        running = job
        try {
            val message = operation()
            job.ensureActive()
            current.value = current.value.copy(progress = null, awaitingApproval = true, notice = message)
            return true
        } catch (error: Exception) {
            job.ensureActive()
            if (current.value.backingUp) {
                stop("Backup failed. No update was sent. Retry with Pebble open, or turn off automatic backups in Backup & restore.")
            } else {
                val reason = when (error) {
                    is TimeoutCancellationException -> "Transfer timed out."
                    is IOException -> error.message
                    else -> null
                } ?: "The connection was interrupted."
                stop("$reason Reconnect to resume from the last saved byte.", interrupted = true)
            }
            return false
        } finally {
            if (running === job) {
                running = null
                if (current.value.progress != null) {
                    stop("The transfer was interrupted. Tap Resume update to continue.", interrupted = true)
                }
            }
        }
    }

    fun startFailed() {
        if (pending != null) stop("Couldn’t start the background transfer. Keep the app open and try again.")
    }

    fun cancel() {
        val job = running
        running = null
        if (current.value.progress != null) stop("Transfer cancelled. Tap Update watch to resume.")
        job?.cancel()
    }

    private fun stop(notice: String, interrupted: Boolean = false) {
        pending = null
        current.value = current.value.copy(progress = null, backingUp = false, interrupted = interrupted, notice = notice)
    }
}
