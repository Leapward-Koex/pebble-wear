package org.pebbleos.phone

import android.app.AlertDialog
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.gms.wearable.DataMap
import org.pebbleos.bridge.AlertOptions
import org.pebbleos.bridge.ui.Ui
import org.pebbleos.phone.PhoneUi.*

internal class NotificationScreen(
    private val body: LinearLayout,
    private val options: DataMap,
    private val openPebble: () -> Unit,
    private val edit: (String, DataMap.() -> Unit) -> Unit
) {
    private val context = body.context
    private val mode = options.getString(AlertOptions.MODE, AlertOptions.PEBBLE)
    private val vibration = options.getString(AlertOptions.VIBRATION, AlertOptions.PEBBLE)

    fun show(demo: AlertDemo, sendDemo: () -> Unit) {
        choice("Notification delivery", AlertOptions.MODE, linkedMapOf(
            AlertOptions.PEBBLE to "PebbleOS · Recommended",
            AlertOptions.WEAR to "Wear OS only",
            AlertOptions.HYBRID to "Hybrid · PebbleOS when open and awake"
        ))
        val guide = panel(context, MINT, 18, 16)
        val (heading, detail) = when {
            mode == AlertOptions.WEAR -> "Use watch mirroring" to
                "Turn on app mirroring in Galaxy Wearable or Google Pixel Watch. PebbleOS skips recognised messages from the Pebble app."
            mode == AlertOptions.HYBRID -> "Use both systems" to
                "Keep watch mirroring on. PebbleOS also shows alerts when open and awake, so you may see two copies then."
            vibration == AlertOptions.WEAR -> "Wear OS handles vibration" to
                "Keep watch mirroring on for Wear OS to vibrate. You may see two copies. To avoid duplicates, choose PebbleOS vibration and turn off mirroring for the same apps."
            else -> "Avoid duplicate alerts" to
                "Keep phone notifications on. For apps you want in PebbleOS, enable forwarding in Pebble and turn off mirroring in Galaxy Wearable or Google Pixel Watch."
        }
        add(guide, title(context, heading, 17, INK), 5)
        add(guide, text(context, detail, 15, INK), 0)
        add(body, guide, 12)
        val label = if (demo.running) "Sending demo…" else "Send demo notification"
        add(body, button(context, label, FOREST, ON_PRIMARY, 0, sendDemo).apply {
            isEnabled = !demo.running
        }, 6)
        val result = demo.message.ifEmpty { "Uses current watch settings. Skips app exceptions." }
        add(body, text(context, result, 14, if (demo.message.isEmpty()) MUTED else FOREST).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 16)
        if (mode == AlertOptions.WEAR) return

        add(body, title(context, "PebbleOS alerts", 17, INK), 8)
        if (options.containsKey(AlertOptions.WEAR_APPS)) {
            val apps = options.getStringArrayList(AlertOptions.WEAR_APPS).orEmpty()
            val recent = options.getStringArrayList(AlertOptions.RECENT).orEmpty().filter(AlertOptions::validName)
            if (apps.isEmpty() && recent.isEmpty()) {
                add(body, row(context, "Choose apps in Pebble",
                    "For Wear OS only, turn off forwarding for those apps in Pebble and keep watch mirroring on.",
                    openPebble), 8)
            } else {
                val summary = if (apps.isEmpty()) "Choose recent apps or add one by name"
                    else apps.joinToString(limit = 3, truncated = "+${apps.size - 3} more")
                add(body, row(context, "Wear OS only for selected apps", summary) { chooseApps(apps, recent) }, 8)
            }
        }
        choice("Vibration", AlertOptions.VIBRATION, linkedMapOf(
            AlertOptions.PEBBLE to "PebbleOS",
            AlertOptions.WEAR to "Wear OS · Requires mirroring",
            AlertOptions.OFF to "Off · Mute PebbleOS only"
        ))
        if (mode == AlertOptions.PEBBLE) {
            val buzz = if (vibration == AlertOptions.PEBBLE) {
                " Wear OS can buzz on arrival even during Pebble Quiet Time. Use Do Not Disturb on the watch to silence it."
            } else ""
            switch(AlertOptions.RAISE, "Show on wrist raise",
                "Hold alerts for up to a minute while the watch sleeps.$buzz")
        }
        switch(AlertOptions.DND, "Respect Do Not Disturb",
            "Skip new PebbleOS alerts when the watch is in Do Not Disturb mode.")
        switch(AlertOptions.DISMISS, "Follow phone dismissals",
            "Forward dismissals from the Pebble app to PebbleOS. The watch’s Dismiss action can still clear alerts on your phone.")
    }

    private fun choice(label: String, key: String, choices: Map<String, String>) {
        if (!options.containsKey(key)) return
        val values = choices.keys.toList()
        val selected = values.indexOf(options.getString(key)).coerceAtLeast(0)
        val labels = choices.values.toTypedArray()
        add(body, row(context, label, labels[selected]) {
            AlertDialog.Builder(context).setTitle(label)
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (index != selected) edit(key) { putString(key, values[index]) }
                }.setNegativeButton("Cancel", null).show()
        }, 8)
    }

    private fun switch(key: String, label: String, detail: String) {
        if (!options.containsKey(key)) return
        val checked = options.getBoolean(key, true)
        add(body, toggle(context, label, detail, checked) {
            edit(key) { putBoolean(key, !checked) }
        }, 8)
    }

    private fun chooseApps(selected: List<String>, recent: List<String>) {
        val content = Ui.column(context)
        val pad = dp(context, 20)
        content.setPadding(pad, 0, pad, 0)
        add(content, text(context, "Only alerts that include an app name can match. For other apps, turn off forwarding in Pebble and keep watch mirroring on.", 15, MUTED), 8)
        val field = EditText(context).apply {
            hint = "App name"
            setSingleLine()
        }
        add(content, field, 8)
        val apps = (selected + recent).distinctBy { it.lowercase() }
        val choices = apps.associateWith { app ->
            CheckBox(context).apply {
                text = app
                minimumHeight = dp(context, 48)
                isChecked = app in selected
                add(content, this, 0)
            }
        }
        val dialog = AlertDialog.Builder(context).setTitle("Wear OS only")
            .setView(ScrollView(context).apply { addView(content) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val names = ArrayList(choices.filterValues { it.isChecked }.keys)
            val manual = field.text.toString().trim()
            if (manual.isNotEmpty() && names.none { it.equals(manual, ignoreCase = true) }) {
                if (!AlertOptions.validName(manual)) {
                    field.error = "Enter a shorter app name as shown by Pebble."
                    return@setOnClickListener
                }
                names.add(manual)
            }
            if (names.size > AlertOptions.MAX_APPS) {
                field.error = "Choose up to ${AlertOptions.MAX_APPS} apps."
                field.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            edit(AlertOptions.WEAR_APPS) { putStringArrayList(AlertOptions.WEAR_APPS, names) }
        }
    }
}
