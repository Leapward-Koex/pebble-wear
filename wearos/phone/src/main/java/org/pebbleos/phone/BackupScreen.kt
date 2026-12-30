package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import org.pebbleos.phone.PhoneUi.*
import java.text.DateFormat

internal class BackupScreen(
    private val activity: FragmentActivity,
    private val updater: WatchUpdater,
    private val settings: WatchSettingsModel
) {
    private val backups get() = updater.backups
    private val prefs = activity.getSharedPreferences("bridge", 0)
    private val watch get() = prefs.getString("watch", null)
    private var target: String? = null
    private var slot: String? = null
    private var savedAt = 0L
    private val updating get() = updater.state.value.run { progress != null || awaitingApproval }
    private var progress: ProgressBar? = null
    private var progressTitle: TextView? = null
    private val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    private val picker = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (canUse(uri)) {
            backups.importBackup(requireNotNull(uri))
        }
    }
    private val exporter = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (canUse(uri)) {
            val item = backups.state.value.items.firstOrNull { it.slot.name == slot && it.saved == savedAt }
            if (item == null) {
                backups.report("Backup changed. Select the file again.")
            } else {
                backups.export(item, requireNotNull(uri))
            }
        }
    }

    fun saveState(state: Bundle) {
        state.putString("backupNode", target)
        state.putString("backupSlot", slot)
        state.putLong("backupTime", savedAt)
    }

    fun restoreState(state: Bundle?) {
        target = state?.getString("backupNode")
        slot = state?.getString("backupSlot")
        savedAt = state?.getLong("backupTime") ?: 0L
    }

    private fun canUse(uri: Uri?): Boolean {
        if (uri == null) {
            return false
        }
        if (target == null || watch != target || uri.scheme != "content" || updating) {
            backups.report("Watch or file selection changed. Try again.")
            return false
        }
        return true
    }

    private fun pick(item: BackupItem? = null) {
        target = watch
        slot = item?.slot?.name
        savedAt = item?.saved ?: 0L
        try {
            if (item == null) {
                picker.launch(arrayOf("*/*"))
            } else {
                exporter.launch("Pebble-" + item.saved + ".pwb")
            }
        } catch (_: ActivityNotFoundException) {
            backups.report("Enable the Files app to choose a location.")
        }
    }

    fun updateProgress(state: BackupState) {
        progressTitle?.text = when {
            state.progress == 100 && state.restoring -> "Waiting for the watch to complete the restore…"
            state.progress == 100 -> "Verifying backup…"
            else -> state.operation + (state.progress?.let { " · $it%" } ?: "…")
        }
        progress?.apply {
            isIndeterminate = state.progress == null
            this.progress = state.progress ?: 0
        }
    }

    private fun restore(item: BackupItem) {
        val node = watch
        val name = prefs.getString("watchName", null) ?: "your watch"
        AlertDialog.Builder(activity).setTitle("Replace Pebble on $name?")
            .setMessage("The backup from ${date.format(item.saved)} will replace current Pebble apps, watchfaces, data and settings. Changes since then will be lost. Restore only a backup you trust. Keep both devices nearby until it finishes.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Replace and restart") { _, _ ->
                if (watch == node && !settings.state.value.unsent && !updating) {
                    backups.restore(item)
                } else {
                    backups.report("Finish syncing settings and check your selected watch before restoring.")
                }
            }.show()
    }

    fun show(body: LinearLayout) {
        val state = backups.state.value
        val watchName = prefs.getString("watchName", null) ?: "your watch"
        fun note(value: String) = add(body, text(activity, value, 15, MUTED), 12)
        if (state.busy) {
            progressTitle = title(activity, "", 18, INK)
            progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
            add(body, progressTitle, 12)
            add(body, progress, 16)
            updateProgress(state)
            if (state.restoring) {
                note("Keep both devices nearby. Pebble will restart when the restore completes.")
            } else {
                note("Keep both devices nearby. You can use other pages while this finishes.")
            }
            return
        }
        if (updating) {
            note("Finish the watch update first, then return to backups.")
            return
        }
        if (state.notice.isNotBlank()) {
            add(body, title(activity, state.notice, 16, INK), 12)
        }
        note("Save the Pebble apps, watchfaces, data and settings from $watchName. The emulator pauses briefly for a snapshot. Build 28 or later is required on the watch.")
        add(body, button(activity, "Back up now", FOREST, ON_PRIMARY, 0) {
            if (settings.state.value.unsent) {
                backups.report("Finish saving your watch settings before backing up.")
            } else {
                backups.save()
            }
        }, 10)
        add(body, toggle(activity, "Back up before updating", "If a supported backup fails, the update waits.", state.automatic) {
            backups.automatic(!state.automatic)
        }, 14)
        note("The latest manual, pre-update and imported copies stay separate on this phone. Export to Files or Google Drive before uninstalling. Backups can contain private data and are unencrypted.")
        add(body, button(activity, "Import from Files or Drive", SURFACE, FOREST, LINE) { pick() }, 14)
        note("Import checks a .pwb file and saves it here. Your watch only changes after you confirm Restore.")
        for (item in state.items) {
            val card = panel(activity, SURFACE, 20, 16)
            add(card, title(activity, item.slot.label, 17, INK), 4)
            add(card, text(activity, date.format(item.saved) + " · " + Formatter.formatShortFileSize(activity, item.bytes), 15, MUTED), 10)
            add(card, button(activity, "Export to Files or Drive", FOREST, ON_PRIMARY, 0) { pick(item) }, 6)
            add(card, button(activity, "Restore to watch", PAPER, FOREST, LINE) { restore(item) }, 6)
            add(card, button(activity, "Delete local copy", SURFACE, MUTED, 0) {
                AlertDialog.Builder(activity).setTitle("Delete this backup from the phone?")
                    .setMessage("The watch and exported copies will stay unchanged.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Delete") { _, _ -> backups.remove(item) }.show()
            }, 0)
            add(body, card, 12)
        }
    }
}
