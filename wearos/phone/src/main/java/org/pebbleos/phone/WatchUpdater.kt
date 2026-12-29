package org.pebbleos.phone

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.WatchOptions
import java.io.IOException

internal suspend fun Context.watchRequest(node: String, command: String, configure: DataMap.() -> Unit = {}): DataMap {
    val request = DataMap().apply {
        putString(WatchOptions.COMMAND, command)
        configure()
    }
    val reply = Wearable.getMessageClient(applicationContext).sendRequest(node, WatchOptions.PATH, request.toByteArray()).await()
    return DataMap.fromByteArray(reply)
}

internal data class WatchUpdateState(
    val installed: Int? = null,
    val versionName: String = "",
    val bundledVersion: Int = 0,
    val checking: Boolean = false,
    val progress: Int? = null,
    val awaitingApproval: Boolean = false,
    val notice: String = ""
) {
    val bundled: Boolean
        get() = bundledVersion > 0

    val canSend: Boolean
        get() = installed != null && installed in 1 until bundledVersion &&
            !checking && progress == null && !awaitingApproval
}

internal class WatchUpdater(private val application: Application) : AndroidViewModel(application) {
    private val current = MutableStateFlow(WatchUpdateState())
    val state = current.asStateFlow()
    private var selected: String? = null
    private var payload: WatchPayload? = null
    private var visible = false
    private var check: Job? = null
    private var transfer: Job? = null
    private var connection: WatchUpdateTransfer? = null
    private var verifyUntil = 0L

    fun open(node: String) {
        if (selected != node) {
            cancel()
            selected = node
            verifyUntil = 0L
            current.value = WatchUpdateState()
        }
        visible = true
        refresh()
    }

    fun hide() {
        visible = false
        check?.cancel()
    }

    fun refresh(review: Boolean = false) {
        val node = selected ?: return
        if (!visible || transfer?.isActive == true) {
            return
        }
        check?.cancel()
        check = viewModelScope.launch {
            current.value = current.value.copy(checking = true)
            if (payload == null) {
                payload = withContext(Dispatchers.IO) {
                    runCatching { WatchPayload.read(application) }.getOrNull()
                }
            }
            val bundledVersion = payload?.versionCode ?: 0
            var command = if (review && current.value.awaitingApproval && bundledVersion > 0) {
                WatchOptions.REVIEW_UPDATE
            } else {
                "read"
            }
            do {
                try {
                    val reply = withTimeout(12_000L) { application.watchRequest(node, command) }
                    val installed = reply.getInt(WatchOptions.WATCH_VERSION_CODE, 0)
                    val staged = installed in 1 until bundledVersion &&
                        reply.getInt(WatchOptions.STAGED_VERSION_CODE, 0) == bundledVersion
                    if (staged && (!current.value.awaitingApproval || command == WatchOptions.REVIEW_UPDATE)) {
                        beginVerification()
                    }
                    current.value = WatchUpdateState(
                        installed = installed,
                        versionName = reply.getString(WatchOptions.WATCH_VERSION_NAME).orEmpty(),
                        bundledVersion = bundledVersion,
                        awaitingApproval = staged,
                        notice = when {
                            staged && command == WatchOptions.REVIEW_UPDATE -> "Wake your watch and open Pebble Full to review the update."
                            staged -> "Update transferred. Confirm installation on your watch."
                            else -> ""
                        }
                    )
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    val last = current.value
                    current.value = last.copy(
                        installed = last.installed.takeIf { last.awaitingApproval },
                        checking = false, bundledVersion = bundledVersion,
                        notice = "Couldn’t reach your watch. Keep it nearby, open Pebble Full and refresh."
                    )
                }
                command = "read"
                if (!current.value.awaitingApproval || SystemClock.elapsedRealtime() >= verifyUntil) {
                    break
                }
                delay(10_000L)
            } while (SystemClock.elapsedRealtime() < verifyUntil)
        }
    }

    private fun beginVerification() {
        verifyUntil = SystemClock.elapsedRealtime() + 120_000L
    }

    fun send() {
        val node = selected ?: return
        val bundle = payload ?: return
        if (!visible || !current.value.canSend || transfer?.isActive == true) {
            return
        }
        check?.cancel()
        current.value = current.value.copy(progress = 0, notice = "")
        transfer = viewModelScope.launch {
            try {
                val sender = WatchUpdateTransfer(application)
                connection = sender
                val message = sender.send(node, bundle) { percent ->
                    current.value = current.value.copy(progress = percent)
                }
                current.value = current.value.copy(progress = null, awaitingApproval = true, notice = message)
                beginVerification()
                transfer = null
                refresh()
            } catch (timeout: TimeoutCancellationException) {
                interrupted("Transfer timed out.")
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                interrupted((error as? IOException)?.message ?: "The connection was interrupted.")
            } finally {
                connection = null
            }
        }
    }

    private fun interrupted(reason: String) {
        current.value = current.value.copy(progress = null,
            notice = "$reason Reconnect and tap Update watch to retry. The transfer can resume from the last saved byte.")
    }

    fun cancel() {
        connection?.close()
        transfer?.cancel()
        if (current.value.progress != null) {
            current.value = current.value.copy(progress = null, notice = "Transfer cancelled. Tap Update watch to resume.")
        }
    }
}
