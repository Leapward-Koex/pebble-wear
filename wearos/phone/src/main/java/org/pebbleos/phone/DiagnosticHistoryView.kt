package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.LinearLayout
import android.widget.Toast
import org.pebbleos.phone.PhoneUi.*

internal class DiagnosticHistoryView(
    private val body: LinearLayout,
    private val history: DiagnosticHistory,
    private val diagnostics: BatteryDiagnostics
) {
    private val context: Context = body.context
    private val primary = requireNotNull(history.primary)
    private val secondary = history.secondary

    fun summary() {
        val hero = panel(context, HERO, 26, 19)
        add(hero, title(context, "QEMU CPU · one core", 15, LIME), 8)
        if (secondary == null) {
            add(hero, title(context, primary.report.cpu, 34, HERO_INK), 6)
            add(hero, text(context, primary.report.interval, 15, HERO_DETAIL), 4)
            add(hero, text(context, primary.time, 14, HERO_DETAIL), 0)
        } else {
            columns(hero, 4, "A · ${primary.time}", "B · ${secondary.time}", 14, HERO_DETAIL)
            columns(hero, 6, primary.report.cpu, secondary.report.cpu, 25, HERO_INK)
            columns(hero, 0, primary.report.interval, secondary.report.interval, 14, HERO_DETAIL)
        }
        add(body, hero, 12)
        listOfNotNull(primary, secondary).forEachIndexed { index, record ->
            if (record.report.note.isNotEmpty()) {
                val prefix = when {
                    secondary == null -> ""
                    index == 0 -> "Test A · "
                    else -> "Test B · "
                }
                add(body, text(context, prefix + record.report.note, 15, MUTED), 10)
            }
        }
        if (history.records.size > 1) {
            add(body, PhoneUi.row(context, "Saved tests · ${history.records.size}", primary.time) {
                choose(false)
            }, 8)
            add(body, PhoneUi.row(context, "Compare with", secondary?.time ?: "Select another test") {
                choose(true)
            }, 8)
            if (secondary != null) {
                add(body, button(context, "End comparison", SURFACE, FOREST, LINE) {
                    diagnostics.showTest(history.selected, false)
                }, 8)
            }
        }
        val label = if (secondary == null) { "Copy report" } else { "Copy both reports" }
        add(body, button(context, label, FOREST, ON_PRIMARY, 0) { copyReports(false) }, 10)
    }

    private fun choose(compare: Boolean) {
        val indices = history.records.indices.filter { !compare || it != history.selected }
        val labels = indices.map { index ->
            val record = history.records[index]
            "${record.time}\n${record.report.cpu} CPU · ${record.report.interval.substringBefore(" measured")}"
        }
        val selected = if (compare) { history.reference } else { history.selected }
        val heading = if (compare) { "Choose test B" } else { "View saved test" }
        AlertDialog.Builder(context).setTitle(heading)
            .setSingleChoiceItems(labels.toTypedArray(), indices.indexOf(selected ?: -1)) { dialog, which ->
                dialog.dismiss()
                diagnostics.showTest(indices[which], compare)
            }.show()
    }

    private fun copyReports(all: Boolean) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Pebble battery diagnostics", history.asText(all)))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    fun details() {
        val comparison = secondary?.report
        primary.report.sections.forEach { (heading, entries) ->
            add(body, title(context, heading, 17, INK), 8)
            val details = panel(context, SURFACE, 20, 16)
            val otherValues = comparison?.sections?.get(heading)?.toMap().orEmpty()
            if (comparison != null) {
                columns(details, 10, "Test A", "Test B", 15, FOREST)
            }
            entries.forEachIndexed { index, (label, value) ->
                add(details, text(context, label, 14, MUTED), 2)
                val margin = if (index == entries.lastIndex) { 0 } else { 14 }
                if (comparison == null) {
                    add(details, title(context, value, 17, INK), margin)
                } else {
                    columns(details, margin, value, otherValues[label] ?: "Unavailable", 16, INK)
                }
            }
            add(body, details, 16)
        }
        add(body, text(context, "The last ${DiagnosticHistory.LIMIT} successful tests for this watch are saved on your phone.", 14, MUTED), 8)
        if (history.records.size > 1) {
            add(body, button(context, "Copy all saved reports", SURFACE, FOREST, LINE) { copyReports(true) }, 8)
        }
        add(body, button(context, "Clear saved tests", SURFACE, FOREST, LINE) {
            AlertDialog.Builder(context).setTitle("Clear saved tests?")
                .setMessage("This deletes all saved reports for this watch from your phone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ -> diagnostics.clearHistory() }.show()
        }, 8)
    }

    private fun columns(parent: LinearLayout, margin: Int, left: String, right: String, size: Int, colour: Int) {
        val row = LinearLayout(context)
        row.addView(title(context, left, size, colour), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(title(context, right, size, colour), LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(context, 10)
        })
        add(parent, row, margin)
    }
}
