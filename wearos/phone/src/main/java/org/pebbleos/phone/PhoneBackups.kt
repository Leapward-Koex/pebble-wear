package org.pebbleos.phone

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.BackupWire
import java.io.IOException

internal data class BackupState(
    val items: List<BackupItem> = emptyList(),
    val automatic: Boolean = true,
    val operation: String = "",
    val progress: Int? = null,
    val restoring: Boolean = false,
    val notice: String = "",
    val restored: Long = 0
) {
    val busy get() = operation.isNotEmpty()
}

internal class PhoneBackups(private val application: Application, private val scope: CoroutineScope) {
    private val preferences = application.getSharedPreferences("backupSettings", 0)
    private val current = MutableStateFlow(BackupState())
    val state = current.asStateFlow()
    private var selected: String? = null
    private var task: Job? = null
    private var listing: Job? = null
    private var generation = 0L

    fun select(node: String?) {
        if (selected == node) {
            return
        }
        task?.cancel()
        listing?.cancel()
        generation++
        selected = node
        current.value = BackupState(automatic = node == null || preferences.getBoolean(node, true))
        if (node != null) {
            refresh(node)
        }
    }

    private fun refresh(node: String) {
        listing?.cancel()
        listing = scope.launch {
            val items = withContext(Dispatchers.IO) { files(node).items() }
            if (selected == node) {
                current.value = current.value.copy(items = items)
            }
        }
    }

    private fun files(node: String) = BackupFiles(application.noBackupFilesDir, node)

    fun automatic(enabled: Boolean) {
        val node = selected ?: return
        preferences.edit().putBoolean(node, enabled).apply()
        current.value = current.value.copy(automatic = enabled)
    }

    fun report(message: String) {
        current.value = current.value.copy(notice = message)
    }

    private fun runOperation(
        label: String, failure: String,
        restoring: Boolean = false,
        operation: suspend (String) -> String
    ) {
        val node = selected ?: return
        if (current.value.busy) {
            return
        }
        val session = generation
        current.value = current.value.copy(operation = label, progress = null, notice = "", restoring = restoring)
        task = scope.launch {
            try {
                val message = operation(node)
                currentCoroutineContext().ensureActive()
                if (session == generation) {
                    report(message)
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (session == generation) {
                    report(failure)
                }
            } finally {
                if (session == generation) {
                    current.value = current.value.copy(operation = "", progress = null, restoring = false)
                    refresh(node)
                }
            }
        }
    }

    private fun progress(percent: Int) {
        current.value = current.value.copy(progress = percent)
    }

    private suspend fun requireSupport(node: String) {
        val options = withTimeout(15_000L) { application.watchRequest(node, "read") }
        if (options.getInt(BackupWire.SCHEMA) != BackupWire.VERSION) {
            throw IOException("Unsupported backup protocol")
        }
    }

    private suspend fun snapshot(node: String, slot: BackupSlot, report: (Int) -> Unit) {
        val files = files(node)
        val temporary = withContext(Dispatchers.IO) { files.prepare() }
        try {
            WatchUpdateTransfer(application).exchange(node, BackupWire.PATH, report) { input, output, progress ->
                BackupWire.backup(input, output, temporary) { percent -> progress(percent) }
            }
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.IO) { files.commit(temporary, slot) }
        } finally {
            temporary.delete()
        }
    }

    suspend fun beforeUpdate(node: String, report: (Int) -> Unit) {
        check(selected == node && !current.value.busy)
        current.value = current.value.copy(operation = "Backing up before update", notice = "")
        try {
            snapshot(node, BackupSlot.UPDATE) { percent ->
                progress(percent)
                report(percent)
            }
        } finally {
            if (selected == node) {
                current.value = current.value.copy(operation = "", progress = null)
                refresh(node)
            }
        }
    }

    fun save() = runOperation("Backing up watch",
        "Backup failed. Check that both apps are up to date, open Pebble on your watch and retry when idle. Your previous backup is unchanged.") { node ->
        requireSupport(node)
        snapshot(node, BackupSlot.MANUAL, ::progress)
        "Verified and saved on this phone."
    }

    fun importBackup(uri: Uri) = runOperation("Verifying backup",
        "Couldn’t read a valid Pebble backup. Choose a complete .pwb file.") { node ->
        withContext(Dispatchers.IO) {
            val source = application.contentResolver.openInputStream(uri) ?: throw IOException()
            source.use { files(node).importBackup(it) }
        }
        "Imported on this phone. Choose Restore when you’re ready to replace the watch contents."
    }

    fun export(item: BackupItem, uri: Uri) = runOperation("Saving a copy",
        "Export failed. Discard the incomplete file and choose another location.") { node ->
        withContext(Dispatchers.IO) {
            require(item in files(node).items())
            BackupWire.verify(item.file)
            val stream = application.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
            stream.use { destination ->
                item.file.inputStream().use { source ->
                    if (source.copyTo(destination, 64 * 1024) != item.bytes) {
                        throw IOException()
                    }
                }
            }
        }
        "Backup exported."
    }

    fun restore(item: BackupItem) = runOperation("Restoring watch",
        "Restore couldn’t be confirmed. Open Pebble on the watch and check its state before retrying. Use a backup from compatible firmware.",
        restoring = true) { node ->
        withContext(Dispatchers.IO) {
            require(item in files(node).items())
            BackupWire.verify(item.file)
        }
        requireSupport(node)
        WatchUpdateTransfer(application).exchange(node, BackupWire.PATH, ::progress) { input, output, progress ->
            BackupWire.restore(input, output, item.file) { percent -> progress(percent) }
        }
        current.value = current.value.copy(restored = current.value.restored + 1)
        "Restored. Reopen Pebble on the watch if needed."
    }

    fun remove(item: BackupItem) = runOperation("Deleting local backup", "Couldn’t delete this backup.") { node ->
        withContext(Dispatchers.IO) {
            require(item in files(node).items() && item.file.delete())
        }
        "Removed from this phone."
    }
}
