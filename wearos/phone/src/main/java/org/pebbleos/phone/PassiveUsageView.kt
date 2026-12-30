package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import org.pebbleos.phone.PhoneUi.*

internal class PassiveUsageView(private val body: LinearLayout, private val diagnostics: BatteryDiagnostics) {
    private val context = body.context

    fun show(state: UsageState) {
        val report = state.report
        if (report != null) {
            val summary = panel(context, HERO, 22, 18)
            val heading = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            heading.addView(icon(context, R.drawable.ic_battery, LIME),
                LinearLayout.LayoutParams(dp(context, 22), dp(context, 22)).apply { marginEnd = dp(context, 8) })
            heading.addView(title(context, "Watch battery", 16, LIME))
            add(summary, heading, 6)
            add(summary, title(context, report.rate, 28, HERO_INK), 6)
            add(summary, text(context, report.summary, 15, HERO_INK), 4)
            if (report.hasSamples) {
                add(summary, text(context, "Includes all apps during the time measured.", 14, HERO_DETAIL), 0)
            }
            add(body, summary, 10)
        }
        if (state.loading) {
            add(body, text(context, "Reading watch usage…", 15, MUTED), 8)
            return
        }
        if (state.error.isNotEmpty()) {
            add(body, text(context, state.error, 15, MUTED), 8)
        }
        if (report?.hasSamples == true) {
            add(body, row(context, "Usage breakdown", report.background) {
                details(report)
            }, 8)
        }
        add(body, button(context, "Refresh usage", SURFACE, FOREST, LINE) { diagnostics.refreshUsage() }, 8)
    }

    private fun details(report: UsageReport) {
        val description = report.details()
        AlertDialog.Builder(context)
            .setTitle("Usage breakdown")
            .setMessage(description)
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("Pebble watch usage", description))
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Reset") { _, _ ->
                AlertDialog.Builder(context)
                    .setTitle("Reset watch usage?")
                    .setMessage("This clears usage counters on the watch. Saved test reports stay on your phone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset") { _, _ -> diagnostics.refreshUsage(reset = true) }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
