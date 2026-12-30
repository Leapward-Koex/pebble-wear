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
    private val motion = MotionReport.isComparison(primary.report)
    private val comparable = history.records.indices.filter { index ->
        index != history.selected && MotionReport.isComparison(history.records[index].report) == motion
    }

    fun summary() {
        val hero = panel(context, HERO, 26, 19)
        val heading = if (motion) { "QEMU CPU · A → B → C" } else { "QEMU CPU · one core" }
        add(hero, title(context, heading, 15, LIME), 8)
        if (motion) {
            listOfNotNull(primary, secondary).forEachIndexed { index, record ->
                val label = if (secondary == null) { record.time } else { "Run ${index + 1} · ${record.time}" }
                add(hero, text(context, label, 14, HERO_DETAIL), 4)
                add(hero, title(context, MotionReport.cpuSummary(record.report), 20, HERO_INK), 6)
            }
            add(hero, text(context, "Normal → Android only → Sampling off", 14, HERO_DETAIL), 0)
        } else if (secondary == null) {
            add(hero, title(context, primary.report.cpu, 34, HERO_INK), 6)
            add(hero, text(context, primary.report.interval, 15, HERO_DETAIL), 4)
            add(hero, text(context, primary.time, 14, HERO_DETAIL), 0)
        } else {
            columns(hero, 4, "A · ${primary.time}", "B · ${secondary.time}", 14, HERO_DETAIL)
            columns(hero, 6, primary.report.cpu, secondary.report.cpu, 25, HERO_INK)
            columns(hero, 0, primary.report.interval, secondary.report.interval, 14, HERO_DETAIL)
        }
        add(body, hero, 12)
        val label = if (secondary == null) { "Copy report" } else { "Copy both reports" }
        add(body, button(context, label, FOREST, ON_PRIMARY, 0) { copyReports(false) }, 10)
        listOfNotNull(primary, secondary).forEachIndexed { index, record ->
            if (record.report.note.isNotEmpty()) {
                val prefix = when {
                    secondary == null -> ""
                    motion -> "Run ${index + 1} · "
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
            if (comparable.isNotEmpty()) {
                val prompt = if (motion) { "Select another motion test" } else { "Select another timed test" }
                add(body, PhoneUi.row(context, "Compare with", secondary?.time ?: prompt) {
                    choose(true)
                }, 8)
            }
            if (secondary != null) {
                add(body, button(context, "End comparison", SURFACE, FOREST, LINE) {
                    diagnostics.showTest(history.selected, false)
                }, 8)
            }
        }
    }

    private fun choose(compare: Boolean) {
        val indices = if (compare) { comparable } else { history.records.indices.toList() }
        val labels = indices.map { index ->
            val record = history.records[index]
            if (MotionReport.isComparison(record.report)) {
                "${record.time} · A/B/C\n${MotionReport.cpuSummary(record.report)}"
            } else {
                "${record.time}\n${record.report.cpu} CPU · ${record.report.interval.substringBefore(" measured")}"
            }
        }
        val selected = if (compare) { history.reference } else { history.selected }
        val heading = if (compare) { "Choose a comparison" } else { "View saved test" }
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
            if (comparison != null && !motion) {
                columns(details, 10, "Test A", "Test B", 15, FOREST)
            }
            entries.forEachIndexed { index, (label, value) ->
                add(details, text(context, label, 14, MUTED), 2)
                val margin = if (index == entries.lastIndex) { 0 } else { 14 }
                if (comparison == null) {
                    add(details, title(context, value, 17, INK), margin)
                } else if (motion) {
                    add(details, title(context, "Run 1 · $value", 15, INK), 4)
                    add(details, title(context, "Run 2 · ${otherValues[label] ?: "Unavailable"}", 15, FOREST), margin)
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
