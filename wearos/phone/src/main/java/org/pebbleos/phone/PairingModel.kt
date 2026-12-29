package org.pebbleos.phone

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal enum class PairingTask(val label: String) {
    IDLE(""), CHECK("Checking Shizuku…"), PERMISSION("Waiting for Shizuku approval…"),
    RELAY("Starting the phone connection…"), SEND("Sending the request to Pebble…")
}

internal data class PairingProgress(
    val task: PairingTask = PairingTask.IDLE,
    val access: ShizukuAccess = ShizukuAccess.UNAVAILABLE,
    val notice: String = "",
    val registeringAgain: Boolean = false
) {
    val busy get() = task != PairingTask.IDLE
    val canConnect get() = access == ShizukuAccess.ASK || access == ShizukuAccess.GRANTED
}

internal class PairingModel(private val application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("bridge", 0)
    private val current = MutableStateFlow(PairingProgress())
    val state = current.asStateFlow()
    private val visible = MutableStateFlow(false)
    private var operation: Job? = null
    private var permission: CompletableDeferred<Boolean>? = null
    private var permissionCode = 0
    private val appName = application.applicationInfo.loadLabel(application.packageManager)
    private val accessHelp = "In Shizuku, open Authorized applications and allow $appName. Then return here."

    private val ready = Shizuku.OnBinderReceivedListener { refreshAccess() }
    private val disconnected = Shizuku.OnBinderDeadListener {
        permission?.completeExceptionally(IllegalStateException("Shizuku disconnected"))
        refreshAccess()
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == permissionCode) {
            permission?.complete(result == PackageManager.PERMISSION_GRANTED)
        }
    }

    init {
        Shizuku.addBinderReceivedListenerSticky(ready)
        Shizuku.addBinderDeadListener(disconnected)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refreshAccess()
    }

    fun setVisible(value: Boolean) {
        visible.value = value
        if (value) {
            refreshAccess()
        }
    }

    private fun access(): ShizukuAccess {
        val version = ShizukuRegistration.version()
        if (version == 0) {
            return ShizukuAccess.UNAVAILABLE
        }
        if (version < ShizukuRegistration.MIN_VERSION) {
            return ShizukuAccess.OUTDATED
        }
        return try {
            when {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuAccess.GRANTED
                Shizuku.shouldShowRequestPermissionRationale() -> ShizukuAccess.BLOCKED
                else -> ShizukuAccess.ASK
            }
        } catch (_: RuntimeException) {
            ShizukuAccess.UNAVAILABLE
        }
    }

    private fun refreshAccess() {
        val access = access()
        val previous = current.value
        current.value = previous.copy(access = access,
            notice = if (previous.access == access) { previous.notice } else { "" })
        if (access == ShizukuAccess.GRANTED) {
            permission?.complete(true)
        } else if (access == ShizukuAccess.BLOCKED) {
            permission?.complete(false)
        }
    }

    fun reset(registeringAgain: Boolean = false) {
        operation?.cancel()
        operation = null
        permission?.cancel()
        permission = null
        current.value = PairingProgress(access = access(), registeringAgain = registeringAgain)
    }

    private fun task(value: PairingTask) {
        current.value = current.value.copy(task = value, notice = "")
    }

    private suspend fun authorize(): Boolean {
        task(PairingTask.PERMISSION)
        val pending = CompletableDeferred<Boolean>()
        permission = pending
        permissionCode = requestCodes.incrementAndGet()
        try {
            Shizuku.requestPermission(permissionCode)
            return withTimeout(60_000L) { pending.await() }
        } finally {
            if (permission === pending) {
                permission = null
            }
        }
    }

    private suspend fun waitForRelay(): Boolean = withTimeoutOrNull(4_000L) {
        while (!RelayService.isListening()) {
            delay(100L)
        }
        true
    } == true

    private fun selected(node: String) =
        prefs.getString("watch", null) == node && prefs.getBoolean("relay", false)

    fun connect(checkOnly: Boolean = false) {
        val node = prefs.getString("watch", null) ?: return
        if (current.value.busy || !selected(node) || !visible.value || RelayService.isLinked()) {
            return
        }
        task(PairingTask.CHECK)
        operation = viewModelScope.launch {
            val notice = try {
                runAttempt(node, checkOnly)
            } catch (_: TimeoutCancellationException) {
                when (current.value.task) {
                    PairingTask.PERMISSION -> "Approval timed out. Tap Connect with Shizuku to try again."
                    PairingTask.SEND -> "No reply from Shizuku. Check Devices in Pebble before trying again."
                    else -> "Shizuku took too long. Check that it’s running and try again."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                accessHelp
            } catch (error: Exception) {
                android.util.Log.w("PebbleRegistration", "Registration failed", error)
                "Shizuku lost the connection. Check that it’s running, then try again."
            }
            currentCoroutineContext().ensureActive()
            current.value = current.value.copy(task = PairingTask.IDLE, access = access(), notice = notice,
                registeringAgain = current.value.registeringAgain && (checkOnly || notice.isNotEmpty()))
        }
    }

    private suspend fun readyToContinue(node: String): Boolean {
        withTimeoutOrNull(30_000L) { visible.first { it } } ?: return false
        currentCoroutineContext().ensureActive()
        return selected(node) && !RelayService.isLinked()
    }

    private suspend fun runAttempt(node: String, checkOnly: Boolean): String {
        val version = ShizukuRegistration.awaitReady()
        refreshAccess()
        if (version == 0 && current.value.access != ShizukuAccess.UNAVAILABLE) {
            return "Shizuku hasn’t finished starting. Wait a moment and try again."
        }
        if (checkOnly) {
            return if (current.value.access == ShizukuAccess.UNAVAILABLE) {
                "No response from Shizuku yet. Start it on this phone and return here."
            } else {
                ""
            }
        }
        when (current.value.access) {
            ShizukuAccess.UNAVAILABLE -> return "Start Shizuku on this phone and return here."
            ShizukuAccess.OUTDATED -> return "Update Shizuku to version 13 or later."
            ShizukuAccess.BLOCKED -> return accessHelp
            ShizukuAccess.ASK -> {
                if (!readyToContinue(node)) {
                    return ""
                }
                if (!authorize()) {
                    return "Access wasn’t granted. $accessHelp"
                }
            }
            ShizukuAccess.GRANTED -> Unit
        }
        task(PairingTask.RELAY)
        if (!readyToContinue(node)) {
            return ""
        }
        if (!RelayService.restoreIfEnabled(application) || !waitForRelay()) {
            if (!readyToContinue(node)) {
                return ""
            }
            if (!RelayService.retry(application) || !waitForRelay()) {
                return "The phone connection couldn’t start. Tap Repair connection to try again."
            }
        }
        if (!readyToContinue(node)) {
            return ""
        }
        if (!RelayService.isListening()) {
            return "The phone connection closed. Tap Repair connection to try again."
        }
        task(PairingTask.SEND)
        if (!ShizukuRegistration.addWatch()) {
            return "The request failed. Open the official Pebble app once, then try again."
        }
        currentCoroutineContext().ensureActive()
        if (selected(node)) {
            prefs.edit().putBoolean("pebbleAdded", true).apply()
        }
        return ""
    }

    override fun onCleared() {
        Shizuku.removeBinderReceivedListener(ready)
        Shizuku.removeBinderDeadListener(disconnected)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        super.onCleared()
    }

    private companion object {
        val requestCodes = AtomicInteger(100)
    }
}
