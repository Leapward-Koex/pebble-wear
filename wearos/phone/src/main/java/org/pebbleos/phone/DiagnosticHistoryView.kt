package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.LinearLayout
import android.widget.ScrollView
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
        val result = panel(context, SURFACE, 20, 18)
        val heading = if (motion) "Motion test" else "Timed test"
        add(result, title(context, "$heading · Emulator CPU", 16, FOREST), 6)
        if (motion) {
            listOfNotNull(primary, secondary).forEachIndexed { index, record ->
                val label = if (secondary == null) record.time else "Run ${index + 1} · ${record.time}"
                add(result, text(context, label, 14, MUTED), 4)
                add(result, title(context, MotionReport.cpuSummary(record.report), 22, INK), 6)
            }
            add(result, text(context, "A · Normal → B · Android only → C · Sampling off", 14, MUTED), 4)
        } else if (secondary == null) {
            add(result, title(context, primary.report.cpu, 32, INK), 4)
            add(result, text(context, primary.report.interval, 15, INK), 4)
            add(result, text(context, primary.time, 14, MUTED), 4)
        } else {
            columns(result, 4, "A · ${primary.time}", "B · ${secondary.time}", 14, MUTED)
            columns(result, 6, primary.report.cpu, secondary.report.cpu, 24, INK)
            columns(result, 4, primary.report.interval, secondary.report.interval, 14, MUTED)
        }
        add(result, text(context, "Percentages show how much of one CPU core the emulator used.", 14, MUTED), 8)
        if (!motion) {
            notes(result)
        } else if (listOfNotNull(primary, secondary).any { record ->
            record.report.sections.values.any { rows -> rows.any { it.second == "Inconclusive" } }
        }) {
            add(result, title(context, "Inconclusive motion test. See the report for details.", 15, FOREST), 10)
        }
        val label = if (secondary == null) "View report" else "View comparison"
        add(result, button(context, label, MINT, FOREST, 0, ::showReport), 0)
        add(body, result, 10)
    }

    private fun notes(parent: LinearLayout) {
        listOfNotNull(primary, secondary).forEachIndexed { index, record ->
            if (record.report.note.isNotEmpty()) {
                val prefix = when {
                    secondary == null -> ""
                    motion -> "Run ${index + 1} · "
                    index == 0 -> "Test A · "
                    else -> "Test B · "
                }
                add(parent, text(context, prefix + record.report.note, 14, MUTED), 10)
            }
        }
    }

    fun details() {
        val actions = group(context)
        if (history.records.size > 1) {
            join(actions, item(context, R.drawable.ic_clock, "Saved tests · ${history.records.size}", primary.time) {
                choose(false)
            })
            if (comparable.isNotEmpty()) {
                val prompt = if (motion) "Choose a motion test" else "Choose a timed test"
                join(actions, row(context, "Compare with another test", secondary?.time ?: prompt) {
                    choose(true)
                })
            }
            if (secondary != null) {
                join(actions, row(context, "End comparison", "") {
                    diagnostics.showTest(history.selected, false)
                })
            }
        }
        join(actions, row(context, "Manage saved tests", "Your last ${DiagnosticHistory.LIMIT} motion and timed tests for this watch stay on this phone.") {
            manage()
        })
        add(body, actions, 12)
    }

    private fun manage() {
        val copy = if (history.records.size > 1) "Copy all saved reports" else "Copy report"
        AlertDialog.Builder(context).setTitle("Motion and timed tests")
            .setItems(arrayOf(copy, "Clear saved tests")) { _, index ->
                if (index == 0) {
                    copyReports(true)
                } else {
                    AlertDialog.Builder(context).setTitle("Clear saved tests?")
                        .setMessage("This deletes saved motion and timed tests for this watch from your phone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Clear") { _, _ -> diagnostics.clearHistory() }.show()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun choose(compare: Boolean) {
        val indices = if (compare) { comparable } else { history.records.indices.toList() }
        val labels = indices.map { index ->
            val record = history.records[index]
            if (MotionReport.isComparison(record.report)) {
                "${record.time} · Motion\n${MotionReport.cpuSummary(record.report)}"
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
            }.setNegativeButton("Cancel", null).show()
    }

    private fun copyReports(all: Boolean) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Pebble battery diagnostics", history.asText(all)))
        Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun showReport() {
        val comparison = secondary?.report
        val report = panel(context, PAPER, 20, 16)
        listOfNotNull(primary, secondary).forEachIndexed { index, record ->
            val name = when {
                comparison == null -> ""
                motion -> "Run ${index + 1} · "
                index == 0 -> "Test A · "
                else -> "Test B · "
            }
            add(report, title(context, name + record.time, 15, INK), 2)
            val metric = if (motion) MotionReport.cpuSummary(record.report) else record.report.cpu
            add(report, text(context, "Emulator CPU · $metric", 15, INK), 2)
            add(report, text(context, record.report.interval, 14, MUTED), 10)
        }
        notes(report)
        primary.report.sections.forEach { (heading, entries) ->
            add(report, title(context, heading, 17, INK), 8)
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
            add(report, details, 16)
        }
        val copy = if (comparison == null) "Copy report" else "Copy both"
        AlertDialog.Builder(context)
            .setTitle(if (comparison == null) "Test report" else "Test comparison")
            .setView(ScrollView(context).apply { addView(report) })
            .setPositiveButton(copy) { _, _ -> copyReports(false) }
            .setNegativeButton("Close", null)
            .show()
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
