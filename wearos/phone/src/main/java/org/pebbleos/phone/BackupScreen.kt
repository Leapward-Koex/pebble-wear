package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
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

    private val watchName get() = prefs.getString("watchName", null).orEmpty().ifBlank { "your watch" }

    private fun describe(item: BackupItem): String {
        val verb = if (item.slot == BackupSlot.IMPORT) "Imported" else "Saved"
        return "$verb ${date.format(item.saved)} · ${Formatter.formatShortFileSize(activity, item.bytes)}"
    }

    private fun restore(item: BackupItem) {
        val node = watch
        AlertDialog.Builder(activity).setTitle("Replace Pebble on $watchName?")
            .setMessage("${item.slot.label}\n${describe(item)}\n\nThis replaces the watch’s Pebble apps, watchfaces, data and settings. Changes since the backup will be lost. Only restore a file you trust.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Replace and restart") { _, _ ->
                if (watch == node && !settings.state.value.unsent && !updating) {
                    backups.restore(item)
                } else {
                    backups.report("Finish syncing settings and check your selected watch before restoring.")
                }
            }.show()
    }

    private fun actions(item: BackupItem) {
        val labels = arrayOf("Export to Files or Drive", "Restore to $watchName", "Delete local copy")
        AlertDialog.Builder(activity).setTitle(item.slot.label)
            .setItems(labels) { _, index ->
                when (index) {
                    0 -> pick(item)
                    1 -> restore(item)
                    2 -> AlertDialog.Builder(activity).setTitle("Delete this backup from the phone?")
                        .setMessage("${item.slot.label}\n${describe(item)}\n\nYour watch and exported copies will stay unchanged.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ -> backups.remove(item) }.show()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    fun show(body: LinearLayout) {
        val state = backups.state.value
        fun note(value: String) = add(body, text(activity, value, 14, MUTED), 14)
        if (watch == null) {
            note("Select a watch in Settings to manage its backups.")
            return
        }
        if (state.busy) {
            val transfer = panel(activity, SURFACE, 18, 18)
            add(transfer, title(activity, watchName, 14, MUTED), 6)
            progressTitle = title(activity, "", 18, INK)
            progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                progressTintList = ColorStateList.valueOf(activity.getColor(FOREST))
            }
            add(transfer, progressTitle, 12)
            add(transfer, progress, 0)
            add(body, transfer, 12)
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
            val notice = panel(activity, MINT, 16, 14)
            add(notice, text(activity, state.notice, 15, INK), 0)
            notice.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            add(body, notice, 12)
        }

        val latest = state.items.firstOrNull { it.slot != BackupSlot.IMPORT }
        val summary = panel(activity, HERO, 22, 18)
        add(summary, title(activity, watchName, 15, LIME), 6)
        val heading = if (latest == null) {
            "Back up your watch"
        } else {
            val time = DateUtils.getRelativeTimeSpanString(latest.saved, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            "Last backup · $time"
        }
        add(summary, title(activity, heading, 21, HERO_INK), 6)
        add(summary, text(activity, "Save Pebble apps, watchfaces, data and settings on this phone. Your watch pauses briefly.", 15, HERO_DETAIL), 16)
        add(summary, button(activity, "Back up now", LIME, ON_LIME, 0) {
            if (settings.state.value.unsent) {
                backups.report("Finish saving your watch settings before backing up.")
            } else {
                backups.save()
            }
        }, 0)
        add(body, summary, 12)
        add(body, toggle(activity, "Back up before updating", "The update waits if the backup fails.", state.automatic) {
            backups.automatic(!state.automatic)
        }, 20)

        add(body, title(activity, "On this phone", 17, INK).apply { isAccessibilityHeading = true }, 8)
        if (state.items.isNotEmpty()) note("Choose a backup to restore, export or delete it.")
        val files = group(activity)
        for (item in state.items) {
            val icon = when (item.slot) {
                BackupSlot.MANUAL -> R.drawable.ic_backup
                BackupSlot.UPDATE -> R.drawable.ic_update
                BackupSlot.IMPORT -> R.drawable.ic_phone
            }
            join(files, PhoneUi.item(activity, icon, item.slot.label, describe(item)) { actions(item) })
        }
        join(files, item(activity, R.drawable.ic_external, "Import from Files or Drive",
            "Check and save a .pwb file. Restore it separately.") { pick() })
        add(body, files, 10)
        note("This phone keeps the latest copy of each type. Backups can contain private data and are unencrypted. Export to a trusted location before uninstalling.")
        if (latest == null) note("Creating and restoring backups requires watch build 28 or later.")
    }
}
