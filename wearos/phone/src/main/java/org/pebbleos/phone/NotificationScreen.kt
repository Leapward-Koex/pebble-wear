package org.pebbleos.phone

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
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
    companion object {
        private const val PIXEL_WATCH = "com.google.android.apps.wear.companion"

        @JvmStatic
        fun phoneSetup(body: LinearLayout, selected: Boolean, openPebble: () -> Unit, options: DataMap = DataMap()) {
            val context = body.context
            val manager = context.packageManager
            val links = group(context)
            fun shortcut(icon: Int, name: String, detail: String, launch: Intent) {
                join(links, item(context, icon, name, detail) {
                    try {
                        context.startActivity(launch)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "Check that $name is installed and enabled.", Toast.LENGTH_LONG).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(context, "Open $name from your home screen.", Toast.LENGTH_LONG).show()
                    }
                })
            }
            add(body, title(context, "Phone setup", 17, INK).apply { isAccessibilityHeading = true }, 8)
            join(links, item(context, R.drawable.ic_phone, "Pebble app", "Choose which apps forward alerts", openPebble))
            val galaxy = manager.getLaunchIntentForPackage(GalaxySetupActivity.WEARABLE)
            if (galaxy != null) {
                shortcut(R.drawable.ic_watch, "Galaxy Wearable", "Watch settings → Notifications → App notifications", galaxy)
            }
            manager.getLaunchIntentForPackage(PIXEL_WATCH)?.let {
                shortcut(R.drawable.ic_watch, "Google Pixel Watch", "Manage mirroring in Notifications", it)
            }
            if (selected && galaxy != null) {
                shortcut(R.drawable.ic_settings, "Galaxy Watch7 mirroring", "Set up or restore app switches with Shizuku",
                    GalaxySetupActivity.setupIntent(context, options))
            }
            add(body, links, 12)
        }
    }

    private val context = body.context
    private val mode = options.getString(AlertOptions.MODE, AlertOptions.PEBBLE)
    private val vibration = options.getString(AlertOptions.VIBRATION, AlertOptions.PEBBLE)
    private val updated = options.containsKey(AlertOptions.HYBRID_READY)

    fun show(demo: AlertDemo, sendDemo: () -> Unit) {
        val delivery = group(context)
        choice(delivery, R.drawable.ic_bell, "Notification delivery", AlertOptions.MODE, linkedMapOf(
            AlertOptions.PEBBLE to "PebbleOS only",
            AlertOptions.WEAR to "Wear OS only",
            AlertOptions.HYBRID to if (updated) "Hybrid · PebbleOS when open or showing AOD" else "Hybrid · PebbleOS when open and awake"
        ))
        if (mode != AlertOptions.WEAR) {
            choice(delivery, R.drawable.ic_watch, "Vibration", AlertOptions.VIBRATION, linkedMapOf(
                AlertOptions.PEBBLE to "PebbleOS",
                AlertOptions.WEAR to if (updated) "Wear OS · Watch vibration" else "Wear OS · Requires mirroring",
                AlertOptions.OFF to if (updated) "Off" else "Off · Mute PebbleOS only"
            ))
        }
        add(body, delivery, 10)
        val guidance = when {
            mode == AlertOptions.WEAR ->
                "Wear OS handles alerts through watch mirroring. Check the switches for any apps you still want to hear from."
            !updated && mode == AlertOptions.HYBRID ->
                "Keep mirroring on until you update the watch. This version needs it for alerts outside Pebble."
            !updated && vibration == AlertOptions.WEAR ->
                "This watch version needs mirroring for Wear OS vibration. Update the watch or choose PebbleOS vibration."
            mode == AlertOptions.HYBRID && !options.getBoolean(AlertOptions.HYBRID_READY) ->
                "Allow notifications for Pebble on the watch and enable the Hybrid messages channel. Test a background alert before turning off mirroring."
            mode == AlertOptions.HYBRID ->
                "Pebble shows alerts while open or on AOD. Otherwise it posts a Wear OS card on the watch. Keep Pebble connected and forwarding. Turn off watch mirroring for those apps once to avoid duplicates."
            else ->
                "Keep phone alerts and Pebble forwarding on. Turn off watch mirroring for the same apps to prevent duplicate alerts."
        }
        add(body, text(context, guidance, 15, MUTED), 16)
        if (context.packageManager.getLaunchIntentForPackage(GalaxySetupActivity.WEARABLE) != null) {
            add(body, text(context, "With Shizuku connected, PebbleOS only and Hybrid turn off mirroring for saved apps. Wear OS only restores switches Pebble changed. Keep your Watch7 selected in Galaxy Wearable.", 14, MUTED), 12)
        }
        val label = if (demo.running) "Sending demo…" else "Send demo notification"
        add(body, button(context, label, FOREST, ON_PRIMARY, 0, sendDemo).apply {
            isEnabled = !demo.running
            alpha = if (demo.running) .65f else 1f
        }, 6)
        val result = demo.message.ifEmpty { "Tests watch delivery only. App exceptions are skipped." }
        add(body, text(context, result, 14, if (demo.message.isEmpty()) MUTED else FOREST).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, 22)
        if (mode != AlertOptions.WEAR) pebbleAlerts()
        phoneSetup(body, true, openPebble, options)
    }

    private fun pebbleAlerts() {
        val alerts = group(context)
        if (options.containsKey(AlertOptions.WEAR_APPS)) {
            val apps = options.getStringArrayList(AlertOptions.WEAR_APPS).orEmpty()
            val recent = options.getStringArrayList(AlertOptions.RECENT).orEmpty().filter(AlertOptions::validName)
            if (apps.isNotEmpty() || recent.isNotEmpty()) {
                val summary = if (apps.isEmpty()) "Choose recent apps or add one by name"
                    else apps.joinToString(limit = 3, truncated = "+${apps.size - 3} more")
                join(alerts, row(context, "Wear OS only for selected apps", summary) { chooseApps(apps, recent) })
            }
        }
        if (mode == AlertOptions.PEBBLE) {
            switch(alerts, AlertOptions.RAISE, "Show on wrist raise",
                "Hold alerts for up to a minute when the screen is off. Alerts can wake Pebble’s always-on display right away.")
        }
        switch(alerts, AlertOptions.DND, "Respect Do Not Disturb", "Skip new alerts while the watch is in this mode.")
        switch(alerts, AlertOptions.DISMISS, "Follow phone dismissals",
            "Clear alerts dismissed on your phone. Watch actions can still dismiss phone alerts.")
        if (alerts.childCount == 0) return
        add(body, title(context, "PebbleOS alerts", 17, INK).apply { isAccessibilityHeading = true }, 8)
        val buzz = if (updated) vibration != AlertOptions.OFF else mode == AlertOptions.PEBBLE && vibration == AlertOptions.PEBBLE
        add(body, alerts, if (buzz) 8 else 22)
        if (buzz) {
            add(body, text(context, "Wear OS can buzz during Pebble Quiet Time for held alerts and always-on display alerts. Use Do Not Disturb on the watch to silence them.", 14, MUTED), 22)
        }
    }

    private fun choice(parent: LinearLayout, icon: Int, label: String, key: String, choices: Map<String, String>) {
        if (!options.containsKey(key)) return
        val values = choices.keys.toList()
        val selected = values.indexOf(options.getString(key)).coerceAtLeast(0)
        val labels = choices.values.toTypedArray()
        join(parent, item(context, icon, label, labels[selected]) {
            AlertDialog.Builder(context).setTitle(label)
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (index != selected) edit(key) { putString(key, values[index]) }
                }.setNegativeButton("Cancel", null).show()
        })
    }

    private fun switch(parent: LinearLayout, key: String, label: String, detail: String) {
        if (!options.containsKey(key)) return
        val checked = options.getBoolean(key, true)
        join(parent, toggle(context, label, detail, checked) {
            edit(key) { putBoolean(key, !checked) }
        })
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
