package org.pebbleos.phone

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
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
    private var apps: List<App>? = null
    private var selected = listOf<App>()
    private var busy = false
    private var task: Job? = null
    private var message = ""
    private var details = ""
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST) {
            message = if (result == PackageManager.PERMISSION_GRANTED) "Shizuku access granted."
                else "Access denied. Allow this app in Shizuku under Authorized applications."
            render()
        }
    }
    private val refresh = Shizuku.OnBinderReceivedListener { render() }
    private val lost = Shizuku.OnBinderDeadListener { render() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        node = bridge.getString("watch", null).orEmpty()
        val root = Ui.column(this).apply { setBackgroundColor(getColor(PAPER)) }
        val back = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16), dp(context, 6), dp(context, 16), dp(context, 6))
            addView(icon(context, R.drawable.arrow_back, FOREST).apply {
                val inset = dp(context, 11)
                setPadding(inset, inset, inset, inset)
            }, LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)))
            addView(title(context, "Notifications", 18, INK))
            setOnClickListener { finish() }
        }
        root.addView(back)
        body = Ui.column(this).apply { setPadding(dp(context, 20), dp(context, 10), dp(context, 20), dp(context, 24)) }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Ui.insets(this, root)
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderReceivedListenerSticky(refresh)
        Shizuku.addBinderDeadListener(lost)
        if (state?.getString("node") == node) {
            message = if (state.getBoolean("busy")) "Setup interrupted. Check the switches in Galaxy Wearable."
                else state.getString("message").orEmpty()
            details = state.getString("details").orEmpty()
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

    private fun action(label: String, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
        val btn = button(this, label, if (primary) FOREST else SURFACE, if (primary) ON_PRIMARY else FOREST,
            if (primary) 0 else LINE, click)
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else .5f
        add(body, btn, 10)
    }

    private fun render() {
        if (isDestroyed || isFinishing) return
        body.removeAllViews()
        add(body, title(this, "Galaxy Watch7", 33, INK), 4)
        add(body, text(this, "Notification mirroring  ·  Experimental", 16, FOREST), 16)
        if (message.isNotEmpty()) {
            val notice = panel(this, MINT, 16, 15)
            add(notice, title(this, message, 16, INK), 0)
            if (details.isNotEmpty()) add(notice, text(this, "\n$details", 14, INK), 0)
            notice.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            add(body, notice, 14)
        }
        if (busy) {
            action("Stop setup") { task?.cancel() }
            return
        }
        if (!sameWatch()) {
            add(body, text(this, "Select your watch in Pebble and reopen this page.", 16, INK), 12)
            return
        }
        val guide = panel(this, SURFACE, 18, 16)
        add(guide, title(this, "Keep one alert per message", 17, INK), 6)
        add(guide, text(this, "Choose apps already forwarded by Pebble. Shizuku can turn off their Galaxy Wearable switches while leaving phone alerts on.", 15, INK), 10)
        add(guide, text(this, "First select your Watch7 in Galaxy Wearable. The helper uses the active watch and English menus.", 14, MUTED), 0)
        add(body, guide, 14)
        val ready = GalaxyClient.ready()
        if (ready) {
            add(body, title(this, "Shizuku connected  ·  No root", 15, FOREST), 10)
        } else {
            val version = ShizukuRegistration.version()
            val ask = version >= 13 && runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED &&
                !Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)
            val hint = when {
                Build.VERSION.SDK_INT < 30 -> "This helper needs Android 11 or newer."
                version == 0 -> "Start Shizuku on this phone using wireless debugging."
                version < 13 -> "Update Shizuku to version 13 or later."
                ask -> "Allow Shizuku access to inspect the switches you choose."
                runCatching { Shizuku.getUid() == Process.ROOT_UID }.getOrDefault(false) -> "Restart Shizuku with wireless debugging. Root mode is disabled here."
                else -> "In Shizuku, open Authorized applications and allow this app."
            }
            add(body, text(this, hint, 15, INK), 8)
            if (ask && Build.VERSION.SDK_INT >= 30) {
                action("Allow Shizuku access", true) {
                    runCatching { Shizuku.requestPermission(REQUEST) }.onFailure { report("Couldn’t request access. Open Shizuku and try again.") }
                }
            } else if (Build.VERSION.SDK_INT >= 30) {
                val launch = packageManager.getLaunchIntentForPackage(ShizukuRegistration.MANAGER_PACKAGE)
                action(if (launch == null) "Get Shizuku" else "Open Shizuku", true) {
                    open(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                }
            }
        }
        val selection = selected.joinToString { it.label }.ifEmpty { "Start with one app that gives you two alerts." }
        add(body, row(this, "Choose apps", selection) { choose() }, 12)
        val enabled = ready && selected.isNotEmpty()
        action("Check switches", true, enabled) { review(Mode.CHECK, selected) }
        action("Turn off mirroring", enabled = enabled) { review(Mode.DISABLE, selected) }
        val restore = apps.orEmpty().filter(::saved)
        if (restore.isNotEmpty()) {
            add(body, title(this, "Changed by Pebble", 17, INK), 4)
            add(body, text(this, restore.joinToString { it.label }, 15, MUTED), 8)
            action("Restore mirroring", enabled = ready) { choose(restore) }
        }
        add(body, row(this, "Open Galaxy Wearable", "Watch settings → Notifications → App notifications") {
            open(packageManager.getLaunchIntentForPackage(WEARABLE))
        }, 8)
    }

    private fun choose(restore: List<App>? = null) {
        val choices = restore ?: apps ?: return report("Loading phone apps. Try again shortly.")
        val picked = if (restore == null) selected.toMutableSet() else restore.take(GalaxyRun.LIMIT).toMutableSet()
        val column = Ui.column(this)
        val inset = dp(this, 20)
        column.setPadding(inset, 0, inset, 0)
        val search = EditText(this).apply { hint = "Search apps"; setSingleLine() }
        add(column, search, 8)
        val count = text(this, "", 14, MUTED)
        add(column, count, 6)
        val items = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        column.addView(items, LinearLayout.LayoutParams(-1, dp(this, 310)))
        val dialog = AlertDialog.Builder(this).setTitle(if (restore == null) "Choose apps" else "Restore apps")
            .setView(column).setNegativeButton("Cancel", null).setPositiveButton(if (restore == null) "Save" else "Review", null).show()
        fun update() {
            count.text = "${picked.size} of ${GalaxyRun.LIMIT} selected · Only unique app names"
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
        val title = when (mode) {
            Mode.CHECK -> "Check switches"
            Mode.DISABLE -> "Turn off mirroring"
            Mode.RESTORE -> "Restore mirroring"
        }
        val description = when (mode) {
            Mode.CHECK -> "Read only. No switches will change."
            Mode.DISABLE -> "Turn off only the listed apps for the active watch. Confirm Pebble already forwards them."
            Mode.RESTORE -> "Turn these Galaxy Wearable switches back on."
        }
        val names = targets.joinToString("\n") { "• ${it.label}  (${it.pkg})" }
        AlertDialog.Builder(this).setTitle("$title?")
            .setMessage("$description\n\n$names\n\nShizuku will read Galaxy Wearable’s visible controls for up to a minute. If needed, open Watch settings → Notifications → App notifications. Leave the screen unlocked. Return here for results or leave Galaxy Wearable to stop.")
            .setNegativeButton("Cancel", null).setPositiveButton("Start") { _, _ -> begin(mode, targets) }.show()
    }

    private fun report(text: String, detail: String = "") {
        message = text
        details = detail
        render()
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
            details += "\n$screen · $last\n${reply.getInt("switches")} switches · ${reply.getInt("scrolls")} scrolls"
        }
        return stop != Stop.RUNNING
    }
}
