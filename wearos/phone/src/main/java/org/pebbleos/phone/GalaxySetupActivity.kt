package org.pebbleos.phone

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pebbleos.bridge.ui.Ui
import org.pebbleos.phone.GalaxyRun.Mode
import org.pebbleos.phone.GalaxyRun.Outcome
import org.pebbleos.phone.GalaxyRun.Stop
import org.pebbleos.phone.PhoneUi.*
import rikka.shizuku.Shizuku

/** Explicit, foreground setup for the phone's active Galaxy Watch7. Never runs during pairing. */
class GalaxySetupActivity : FragmentActivity() {
    companion object {
        const val WEARABLE = "com.samsung.android.app.watchmanager"
        private const val REQUEST = 7013
    }

    private data class App(val pkg: String, val label: String)
    private val bridge by lazy { getSharedPreferences("bridge", 0) }
    private val history by lazy { getSharedPreferences("galaxy-mirroring", 0) }
    private lateinit var node: String
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private var apps: List<App>? = null
    private var selected = listOf<App>()
    private var busy = false
    private var task: Job? = null
    private var message = ""
    private var details = ""
    private var diagnostics = ""
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST) {
            report(if (result == PackageManager.PERMISSION_GRANTED) "" else "Shizuku access denied.")
        }
    }
    private val refresh = Shizuku.OnBinderReceivedListener { render() }
    private val lost = Shizuku.OnBinderDeadListener { render() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        node = bridge.getString("watch", null).orEmpty()
        val root = Ui.column(this).apply { setBackgroundColor(getColor(PAPER)) }
        root.addView(toolbar(this, "Galaxy Watch7 mirroring") { finish() })
        body = Ui.column(this).apply { setPadding(dp(context, 20), dp(context, 10), dp(context, 20), dp(context, 24)) }
        scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Ui.insets(this, root)
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderReceivedListenerSticky(refresh)
        Shizuku.addBinderDeadListener(lost)
        if (state?.getString("node") == node) {
            message = if (state.getBoolean("busy")) "Setup interrupted. Check the switches in Galaxy Wearable."
                else state.getString("message").orEmpty()
            details = state.getString("details").orEmpty()
            diagnostics = state.getString("diagnostics").orEmpty()
        }
        lifecycleScope.launch {
            apps = withContext(Dispatchers.IO) { launchers() }
            val selection = if (state?.getString("node") == node) state.getStringArrayList("selected") else null
            selected = apps.orEmpty().filter { selection?.contains(it.pkg) == true }
            render()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("node", node)
        outState.putStringArrayList("selected", ArrayList(selected.map { it.pkg }))
        outState.putString("message", message)
        outState.putString("details", details)
        outState.putString("diagnostics", diagnostics)
        outState.putBoolean("busy", busy)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() { super.onResume(); render() }

    override fun onDestroy() {
        task?.cancel()
        Shizuku.removeRequestPermissionResultListener(permission)
        Shizuku.removeBinderReceivedListener(refresh)
        Shizuku.removeBinderDeadListener(lost)
        super.onDestroy()
    }

    private fun launchers(): List<App> {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val all = packageManager.queryIntentActivities(query, 0)
            .distinctBy { it.activityInfo.packageName }.mapNotNull {
                val info = it.activityInfo.applicationInfo
                val name = info.loadLabel(packageManager).toString().trim()
                if (GalaxyScreen.validLabel(name)) App(info.packageName, name) else null
            }
        val counts = all.groupingBy { it.label.lowercase() }.eachCount()
        return all.filter { counts[it.label.lowercase()] == 1 &&
            it.pkg !in setOf(packageName, WEARABLE, ShizukuRegistration.MANAGER_PACKAGE, PebbleRegistrationService.PEBBLE_PACKAGE) }
            .sortedBy { it.label.lowercase() }
    }

    private fun ledgerKey(app: App) = "$node/${app.pkg}"
    private fun saved(app: App) = history.getString(ledgerKey(app), null) == app.label
    private fun sameWatch() = node.isNotEmpty() && node == bridge.getString("watch", null)

    private fun action(label: String, primary: Boolean = false, click: () -> Unit) {
        val btn = button(this, label, if (primary) FOREST else SURFACE, if (primary) ON_PRIMARY else FOREST,
            if (primary) 0 else LINE, click)
        add(body, btn, 10)
    }

    private fun render() {
        if (isDestroyed || isFinishing) return
        body.removeAllViews()
        if (message.isNotEmpty()) {
            val notice = panel(this, MINT, 18, 16)
            add(notice, title(this, message, 16, INK), 0)
            if (details.isNotEmpty()) {
                Ui.gap(notice, 8)
                add(notice, text(this, details, 15, INK), 0)
            }
            if (diagnostics.isNotEmpty()) {
                Ui.gap(notice, 8)
                add(notice, button(this, "Show technical details", SURFACE, FOREST, 0) {
                    AlertDialog.Builder(this).setTitle("Last screen detected").setMessage(diagnostics)
                        .setPositiveButton("Done", null).show()
                }, 0)
            }
            notice.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            add(body, notice, 16)
        }
        if (busy) {
            action("Stop setup") { task?.cancel() }
            return
        }
        if (!sameWatch()) {
            add(body, text(this, "Select your watch in Pebble and reopen this page.", 16, INK), 12)
            return
        }
        add(body, text(this, "Keep phone notifications on. Only turn off mirroring for apps that use PebbleOS for both alerts and vibration.", 16, INK), 14)
        add(body, item(this, R.drawable.ic_watch, "Open Galaxy Wearable",
            "Watch settings → Notifications → App notifications") {
            open(packageManager.getLaunchIntentForPackage(WEARABLE))
        }, 24)

        add(body, title(this, "Shizuku helper · Experimental", 17, INK).apply { isAccessibilityHeading = true }, 6)
        add(body, text(this, "Check or change switches for the active watch. Select your Watch7 in Galaxy Wearable and use English menus.", 15, MUTED), 12)
        val restore = apps.orEmpty().filter(::saved)
        if (apps == null) {
            add(body, text(this, "Loading apps…", 15, MUTED), 8)
            return
        }
        val ready = GalaxyClient.ready()
        val actions = group(this)
        fun names(list: List<App>) = list.joinToString(limit = 3, truncated = "+${list.size - 3} more") { it.label }
        val selection = names(selected).ifEmpty { "Start with one app that sends duplicate alerts" }
        join(actions, item(this, R.drawable.ic_apps, "Choose apps", selection) { choose() })
        if (ready && restore.isNotEmpty()) {
            join(actions, item(this, R.drawable.ic_refresh, "Restore mirroring", "Changed by Pebble · ${names(restore)}") { choose(restore) })
        }
        add(body, actions, 14)
        if (!ready) {
            access()
            if (restore.isNotEmpty()) {
                add(body, text(this, "Reconnect Shizuku to restore switches changed by Pebble.", 14, MUTED), 8)
            }
            return
        }
        if (selected.isNotEmpty()) {
            action("Check switches", true) { review(Mode.CHECK, selected) }
            action("Turn off mirroring") { review(Mode.DISABLE, selected) }
        }
        add(body, text(this, "Shizuku connected. You can stop it after setup.", 14, MUTED), 8)
    }

    private fun access() {
        if (Build.VERSION.SDK_INT < 30) {
            add(body, text(this, "The helper needs Android 11 or newer. Use Galaxy Wearable to change switches manually.", 15, INK), 8)
            return
        }
        val version = ShizukuRegistration.version()
        val ask = version >= ShizukuRegistration.MIN_VERSION &&
            runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED &&
                !Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)
        val hint = when {
            version == 0 -> "Start Shizuku using wireless debugging, then return here."
            version < ShizukuRegistration.MIN_VERSION -> "Update Shizuku to version 13 or later, then start it."
            ask -> "Allow Shizuku access to read the visible controls in Galaxy Wearable. You’ll review each action first."
            runCatching { Shizuku.getUid() == Process.ROOT_UID }.getOrDefault(false) ->
                "Root mode is unsupported. Restart Shizuku using wireless debugging."
            else -> "In Shizuku, open Authorized applications and allow this app."
        }
        add(body, text(this, hint, 15, INK), 12)
        if (ask) {
            action("Allow Shizuku access", true) {
                runCatching { Shizuku.requestPermission(REQUEST) }
                    .onFailure { report("Couldn’t request access. Open Shizuku and try again.") }
            }
        } else {
            val launch = packageManager.getLaunchIntentForPackage(ShizukuRegistration.MANAGER_PACKAGE)
            val update = version in 1 until ShizukuRegistration.MIN_VERSION
            if (update || launch == null) {
                action(if (update) "Update Shizuku" else "Get Shizuku", true) {
                    open(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                }
            } else {
                action("Open Shizuku", true) { open(launch) }
            }
        }
    }

    private fun choose(restore: List<App>? = null) {
        val choices = restore ?: apps ?: return report("Loading phone apps. Try again shortly.")
        if (choices.isEmpty()) return report("No apps with unique names found. Use Galaxy Wearable to check directly.")
        val picked = if (restore == null) selected.toMutableSet() else restore.take(GalaxyRun.LIMIT).toMutableSet()
        val column = Ui.column(this)
        val inset = dp(this, 20)
        column.setPadding(inset, 0, inset, 0)
        val search = EditText(this).apply {
            hint = "Search apps"
            setSingleLine()
        }
        add(column, search, 8)
        val count = text(this, "", 14, MUTED)
        add(column, count, 6)
        val items = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        val height = (resources.configuration.screenHeightDp * 0.42f).toInt().coerceAtMost(360)
        column.addView(items, LinearLayout.LayoutParams(-1, dp(this, height), 1f))
        val dialog = AlertDialog.Builder(this).setTitle(if (restore == null) "Choose apps" else "Restore apps")
            .setView(column).setNegativeButton("Cancel", null).setPositiveButton(if (restore == null) "Save" else "Review", null).show()
        fun update() {
            count.text = when {
                items.count == 0 -> "No matches. Only unique app names are shown."
                picked.size == GalaxyRun.LIMIT -> "Limit reached. Deselect an app to add another."
                else -> "${picked.size} of ${GalaxyRun.LIMIT} selected · Only unique app names"
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = picked.isNotEmpty() || restore == null
        }
        fun filter(value: String) {
            val rows = choices.filter { it.label.contains(value, ignoreCase = true) }
            items.clearChoices()
            items.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, rows.map { it.label })
            rows.forEachIndexed { index, item -> if (item in picked) items.setItemChecked(index, true) }
            items.setOnItemClickListener { _, _, i, _ ->
                val item = rows[i]
                if (!picked.remove(item)) {
                    if (picked.size < GalaxyRun.LIMIT) picked.add(item) else items.setItemChecked(i, false)
                }
                update()
            }
        }
        search.doAfterTextChanged { filter(it.toString().trim()) }
        filter("")
        update()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            dialog.dismiss()
            if (restore != null) review(Mode.RESTORE, picked.toList()) else {
                selected = picked.toList()
                report("")
            }
        }
    }

    private fun review(mode: Mode, targets: List<App>) {
        if (busy || targets.isEmpty()) return
        val heading = when (mode) {
            Mode.CHECK -> "Check switches"
            Mode.DISABLE -> "Turn off mirroring"
            Mode.RESTORE -> "Restore mirroring"
        }
        val description = when (mode) {
            Mode.CHECK -> "Read only. No switches will change."
            Mode.DISABLE -> "Check that Pebble forwards these apps. Keep mirroring on for Wear OS delivery, Hybrid or Wear OS vibration, or you may miss alerts."
            Mode.RESTORE -> "Turn these Galaxy Wearable switches back on. If Pebble still forwards the same alerts, you may see duplicates."
        }
        val content = Ui.column(this)
        val inset = dp(this, 22)
        content.setPadding(inset, 0, inset, 0)
        add(content, title(this, "Check your Watch7 is active in Galaxy Wearable.", 15, INK), 8)
        add(content, text(this, description, 16, INK), 14)
        for (target in targets) {
            add(content, title(this, target.label, 16, INK), 0)
            add(content, text(this, target.pkg, 13, MUTED), 10)
        }
        add(content, text(this, "Shizuku reads visible controls for up to a minute. Keep your phone unlocked. If needed, open Watch settings → Notifications → App notifications.", 14, MUTED), 8)
        add(content, text(this, "Leave Galaxy Wearable to stop. Return here for results.", 14, MUTED), 0)
        AlertDialog.Builder(this).setTitle("$heading?")
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton("Cancel", null).setPositiveButton("Start") { _, _ -> begin(mode, targets) }.show()
    }

    private fun report(text: String, detail: String = "") {
        message = text
        details = detail
        diagnostics = ""
        render()
        scroll.scrollTo(0, 0)
    }

    private fun open(intent: Intent?): Boolean {
        if (intent != null && runCatching { startActivity(intent) }.isSuccess) return true
        report("Couldn’t open that app. Check that it’s installed.")
        return false
    }

    private fun begin(mode: Mode, targets: List<App>) {
        if (busy || !sameWatch()) return
        busy = true
        report("Starting Shizuku…")
        task = lifecycleScope.launch {
            var launched = false
            var finished = false
            var hintAt = Long.MAX_VALUE
            try {
                val available = withContext(Dispatchers.IO) { launchers() }
                if (!targets.all { it in available && (mode != Mode.RESTORE || saved(it)) }) {
                    report("The app list changed. Reopen setup and choose the apps again.")
                    return@launch
                }
                val issue = GalaxyClient.run(targets.map { it.label }.toTypedArray(), mode, {
                    if (lifecycle.currentState != Lifecycle.State.RESUMED) false else {
                        launched = open(packageManager.getLaunchIntentForPackage(WEARABLE))
                        hintAt = SystemClock.elapsedRealtime() + 4_000
                        launched
                    }
                }, ::sameWatch) { reply ->
                    finished = result(reply, mode, targets)
                    if (!finished && reply.getBoolean("wearable") && reply.getInt("switches") == 0 &&
                        SystemClock.elapsedRealtime() >= hintAt) {
                        hintAt = Long.MAX_VALUE
                        Toast.makeText(this@GalaxySetupActivity, "Open Watch settings → Notifications → App notifications.", Toast.LENGTH_LONG).show()
                    }
                }
                if (issue != null) report(issue)
                else if (!finished) report("Connection interrupted. Check the switches in Galaxy Wearable.", details)
            } catch (_: TimeoutCancellationException) {
                report("Timed out. Check Galaxy Wearable before trying again.", details)
            } catch (cancelled: CancellationException) {
                report("Stopped. Check the switches in Galaxy Wearable.", details)
                throw cancelled
            } catch (_: Exception) {
                report("Couldn’t verify the switches. Check Shizuku and Galaxy Wearable.", details)
            } finally {
                busy = false
                if (!isDestroyed && !isFinishing) {
                    render()
                    scroll.scrollTo(0, 0)
                    if (launched) Toast.makeText(this@GalaxySetupActivity, "Return to Pebble to review mirroring results.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun result(reply: Bundle, mode: Mode, targets: List<App>): Boolean {
        val stop = Stop.valueOf(requireNotNull(reply.getString("stop")))
        val outcomes = requireNotNull(reply.getStringArray("outcomes")).map(Outcome::valueOf)
        require(outcomes.size == targets.size)
        val changes = history.edit()
        details = targets.mapIndexed { index, app ->
            val state = when (outcomes[index]) {
                Outcome.ON -> {
                    if (mode == Mode.RESTORE) changes.remove(ledgerKey(app))
                    "On"
                }
                Outcome.OFF -> "Off"
                Outcome.CHANGED -> if (mode == Mode.RESTORE) {
                    changes.remove(ledgerKey(app))
                    "Restored"
                } else {
                    if (mode == Mode.DISABLE) changes.putString(ledgerKey(app), app.label)
                    "Turned off"
                }
                Outcome.UNVERIFIED -> "Check manually"
                Outcome.PENDING -> "Not checked"
            }
            "${app.label} · $state"
        }.joinToString("\n")
        changes.apply()
        message = when (stop) {
            Stop.RUNNING -> "Checking Galaxy Wearable…"
            Stop.COMPLETE -> if (mode == Mode.CHECK) "Switch check complete" else "Mirroring review complete"
            Stop.TIMEOUT -> "Timed out. Open App notifications manually and try again."
            Stop.LEFT -> "Stopped after leaving Galaxy Wearable."
            Stop.UNSUPPORTED -> "Couldn’t recognise Galaxy Wearable. Check the active watch and use English menus."
            Stop.AMBIGUOUS -> "Couldn’t identify a unique switch. Check the app manually."
            Stop.NOT_FOUND -> "Some apps weren’t visible. Start at the top of the full app list or check them manually."
            Stop.UNVERIFIED -> "Switch change unconfirmed. Check it manually before retrying."
            Stop.REJECTED -> "The screen changed or blocked navigation. Try the manual path below."
        }
        if (stop != Stop.COMPLETE && stop != Stop.RUNNING) {
            val screen = when {
                !reply.getBoolean("wearable") -> "No Galaxy window"
                reply.getBoolean("manager") -> "Watch7 Manager"
                else -> "Galaxy Wearable"
            }
            val last = when (reply.getString("last")) {
                "WATCH_SETTINGS" -> "Watch settings"
                "NOTIFICATIONS" -> "Notifications"
                "APP_NOTIFICATIONS", "SCROLL", "ABSENT", "CHANGE", "ALREADY" -> "App notifications"
                "AMBIGUOUS" -> "Multiple or unclear controls"
                else -> "Unrecognised screen"
            }
            diagnostics = "$screen · $last\n${reply.getInt("switches")} switches · ${reply.getInt("scrolls")} scrolls"
        }
        return stop != Stop.RUNNING
    }
}
