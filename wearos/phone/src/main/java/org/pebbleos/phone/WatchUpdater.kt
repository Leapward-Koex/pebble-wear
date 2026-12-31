package org.pebbleos.phone

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import org.pebbleos.bridge.BackupWire
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

internal suspend fun Context.watchRequest(node: String, command: String, configure: DataMap.() -> Unit = {}): DataMap {
    val request = DataMap().apply {
        putString(WatchOptions.COMMAND, command)
        configure()
    }
    val reply = Wearable.getMessageClient(applicationContext).sendRequest(node, WatchOptions.PATH, request.toByteArray()).await()
    return DataMap.fromByteArray(reply)
}

internal fun copyWatchApk(source: InputStream, destination: OutputStream, length: Long, sha256: String) {
    val digest = MessageDigest.getInstance("SHA-256")
    val copied = DigestInputStream(source, digest).copyTo(destination, 64 * 1024)
    val checksum = digest.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    if (copied != length || checksum != sha256) {
        throw IOException("The included watch APK is incomplete.")
    }
}

internal data class WatchUpdateState(
    val installed: Int? = null,
    val versionName: String = "",
    val options: DataMap? = null,
    val requestedAt: Long = 0,
    val runtime: String = "",
    val bundledVersion: Int = 0,
    val checking: Boolean = false,
    val progress: Int? = null,
    val backingUp: Boolean = false,
    val awaitingApproval: Boolean = false,
    val interrupted: Boolean = false,
    val saving: Boolean = false,
    val saveNotice: String = "",
    val notice: String = ""
) {
    val bundled: Boolean
        get() = bundledVersion > 0

    val canSend: Boolean
        get() = installed != null && installed in 1 until bundledVersion &&
            !checking && progress == null && !awaitingApproval

    val transferStatus: String
        get() = when {
            backingUp -> "Backing up before update · ${progress ?: 0}%"
            progress == 100 -> "Verifying watch update…"
            progress != null -> "Sending watch update · $progress%"
            awaitingApproval -> "Approve update on your watch"
            interrupted -> "Watch update interrupted · Tap to retry"
            else -> ""
        }

    val summary: String
        get() = when {
            transferStatus.isNotEmpty() -> transferStatus
            installed == null && checking -> "Checking watch status…"
            installed == null -> "Watch unavailable · Tap to retry"
            installed <= 0 -> "Watch connected · Version unknown"
            installed < bundledVersion -> "Update available · Build $installed → $bundledVersion"
            installed == bundledVersion -> "Watch up to date · Build $installed"
            else -> "Watch connected · Build $installed"
        }
}

// The service and any recreated companion screens must see the same transfer and backup state.
internal class PhoneApplication : Application() {
    val watchUpdater by lazy { WatchUpdater(this) }
}

internal class WatchUpdater(private val application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val backups = PhoneBackups(application, scope)
    private val current = MutableStateFlow(WatchUpdateState())
    val state = current.asStateFlow()
    private var selected: String? = null
    private var payload: WatchPayload? = null
    private var visible = false
    private var check: Job? = null
    val transfer = WatchUpdateTask(current)
    private var verifyUntil = 0L

    fun select(node: String?) {
        backups.select(node)
        if (selected != node) {
            check?.cancel()
            transfer.cancel()
            selected = node
            verifyUntil = 0L
            current.value = WatchUpdateState(saving = current.value.saving, saveNotice = current.value.saveNotice)
        }
    }

    fun open(node: String?, showStatus: Boolean) {
        select(node)
        visible = true
        if ((showStatus || current.value.awaitingApproval) && check?.isActive != true) {
            refresh(onOpen = true)
        }
    }

    fun hide() {
        visible = false
        check?.cancel()
    }

    fun saveWatchApk(destination: Uri) {
        if (current.value.saving) {
            return
        }
        current.value = current.value.copy(saving = true, saveNotice = "")
        scope.launch {
            val notice = try {
                withContext(Dispatchers.IO) {
                    val bundle = WatchPayload.read(application) ?: throw IOException("No watch APK")
                    application.assets.open(WatchPayload.ASSET).use { source ->
                        val stream = application.contentResolver.openOutputStream(destination)
                            ?: throw IOException("Cannot write to this location")
                        stream.use { copyWatchApk(source, it, bundle.length, bundle.sha256) }
                    }
                    "Watch build ${bundle.versionCode} saved. Use your Wear OS sideloading app to install it on the watch."
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                "Couldn’t save a complete watch APK. Discard any partial copy and try another location."
            }
            current.value = current.value.copy(saving = false, saveNotice = notice)
        }
    }

    fun refresh(review: Boolean = false, onOpen: Boolean = false) {
        val node = selected
        if (!visible || current.value.progress != null) {
            return
        }
        check?.cancel()
        check = scope.launch {
            current.value = current.value.copy(checking = true)
            if (payload == null) {
                payload = withContext(Dispatchers.IO) {
                    runCatching { WatchPayload.read(application) }.getOrNull()
                }
            }
            val bundledVersion = payload?.versionCode ?: 0
            current.value = current.value.copy(bundledVersion = bundledVersion, checking = node != null)
            if (node == null) {
                return@launch
            }
            var command = if (review && current.value.awaitingApproval && bundledVersion > 0) {
                WatchOptions.REVIEW_UPDATE
            } else {
                "read"
            }
            do {
                try {
                    val requestedAt = SystemClock.elapsedRealtime()
                    val reply = withTimeout(12_000L) { application.watchRequest(node, command) }
                    val installed = reply.getInt(WatchOptions.WATCH_VERSION_CODE, 0)
                    val staged = installed in 1 until bundledVersion &&
                        reply.getInt(WatchOptions.STAGED_VERSION_CODE, 0) == bundledVersion
                    val interrupted = current.value.interrupted && !staged && installed in 1 until bundledVersion
                    if (staged && (!current.value.awaitingApproval || command == WatchOptions.REVIEW_UPDATE)) {
                        beginVerification()
                    }
                    current.value = current.value.copy(
                        checking = false,
                        installed = installed,
                        versionName = reply.getString(WatchOptions.WATCH_VERSION_NAME).orEmpty(),
                        options = reply,
                        requestedAt = requestedAt,
                        runtime = reply.getString(WatchOptions.RUNTIME_STATE).orEmpty(),
                        bundledVersion = bundledVersion,
                        awaitingApproval = staged,
                        interrupted = interrupted,
                        notice = when {
                            staged && command == WatchOptions.REVIEW_UPDATE -> "Wake your watch and open Pebble Full to review the update."
                            staged -> "Update transferred. Confirm installation on your watch."
                            // Keep the reason for a failed background transfer visible when returning.
                            onOpen && installed == current.value.installed && !current.value.awaitingApproval -> current.value.notice
                            interrupted -> "The transfer was interrupted. Tap Resume update to continue."
                            else -> ""
                        }
                    )
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    val last = current.value
                    current.value = last.copy(
                        installed = last.installed.takeIf { last.awaitingApproval },
                        options = null, runtime = "",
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

    fun send(): Boolean {
        val node = selected ?: return false
        val bundle = payload ?: return false
        if (!visible || !current.value.canSend) return false
        if (backups.state.value.busy) {
            current.value = current.value.copy(notice = "Wait for the backup operation to finish.")
            return false
        }
        val protect = backups.state.value.automatic && current.value.options?.getInt(BackupWire.SCHEMA) == BackupWire.VERSION
        check?.cancel()
        transfer.prepare(protect, { progress -> backups.beforeUpdate(node, progress) }) { progress ->
            WatchUpdateTransfer(application).send(node, bundle, progress)
        }
        return try {
            checkNotNull(application.startForegroundService(Intent(application, WatchUpdateService::class.java)))
            true
        } catch (error: RuntimeException) {
            android.util.Log.w("WatchUpdate", "Could not start update service", error)
            transfer.startFailed()
            false
        }
    }

    suspend fun runTransfer() {
        if (transfer.run()) {
            beginVerification()
            refresh()
        }
    }

    fun cancel() = transfer.cancel()
}
