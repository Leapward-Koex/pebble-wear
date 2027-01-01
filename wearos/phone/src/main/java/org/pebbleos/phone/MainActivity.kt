package org.pebbleos.phone

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.view.doOnLayout
import androidx.fragment.app.FragmentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.AlertOptions
import org.pebbleos.bridge.WatchOptions
import org.pebbleos.bridge.ui.Ui
import org.pebbleos.phone.PhoneUi.*
import org.pebbleos.bridge.Wire
import org.pebbleos.bridge.AmbientStyle
import org.pebbleos.bridge.BackupWire
import org.pebbleos.bridge.DiagnosticWire
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class MainActivity : FragmentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var root: LinearLayout
    private var status: TextView? = null
    private var connection: TextView? = null
    private var message = ""
    private var page = "Overview"
    private val navigation = PhoneNavigation()
    private val watchSettingsPage get() = page in setOf("Display", "Controls", "Battery", "Recovery", "Notifications")
    private var diagnosticTab = 0
    private var manualInstall = false
    private var healthAccess: Set<String>? = null
    private var checkingAccess: Job? = null
    private var syncJob: Job? = null
    private var accessFailed = false
    private val watchName get() = prefs.getString("watchName", null).orEmpty().ifBlank { "Your watch" }
    private var findingWatch = false
    private var updatingWatch = false
    private var reports: ArrayList<String>? = null
    private var selectedReport: String? = null
    private val saveReport = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val content = selectedReport
        if (uri != null && content != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = contentResolver.openOutputStream(uri) ?: throw java.io.IOException()
                    stream.use { it.write(content.toByteArray()) }
                }
                report("File saved. You can attach it to a message.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report("Couldn’t save this report. Choose another location and try again.")
            }
        }
    }
    private val settingsModel by lazy { ViewModelProvider(this)[WatchSettingsModel::class.java] }
    private val watchOptions get() = settingsModel.state.value.options
    private var settingsNotice: TextView? = null
    private var settingsRefresh: View? = null
    private var settingsProgress: ProgressBar? = null
    private val watchUpdater by lazy { (application as PhoneApplication).watchUpdater }
    private val updateNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Android can run the foreground transfer even when notifications are declined.
    }
    private lateinit var backupScreen: BackupScreen
    private var updateObserver: Job? = null
    private var updateBanner: TextView? = null
    private var dashboard: PhoneUi.Item? = null
    private var renderedPage = ""
    private var availability: TextView? = null
    private var scrollPosition = 0
    private val diagnostics by lazy { ViewModelProvider(this)[BatteryDiagnostics::class.java] }
    private var diagnosticObserver: Job? = null
    private var countdown: TextView? = null
    private var progressLabel: TextView? = null
    private var transferHeading: TextView? = null
    private var progressBar: ProgressBar? = null
    private val pairing by lazy { ViewModelProvider(this)[PairingModel::class.java] }
    private var pairingObserver: Job? = null
    private var displayedPlan: PairingPlan? = null
    private var foreground = false
    private var directRegistrationNode: String? = null
    private val appName by lazy { applicationInfo.loadLabel(packageManager).toString() }
    private val pebblePackage = PebbleRegistrationService.PEBBLE_PACKAGE
    private val shizukuSetupGuide = "https://shizuku.rikka.app/guide/setup/#start-via-wireless-debugging"
    private val prefs by lazy { getSharedPreferences("bridge", 0) }
    private fun report(value: String?) {
        message = value ?: "Please try again."
        status?.apply { text = message; visibility = View.VISIBLE }
    }
    private val setup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val node = directRegistrationNode
        directRegistrationNode = null
        if (node != null && node == prefs.getString("watch", null) && prefs.getBoolean("relay", false)) {
            if (result.resultCode == RESULT_OK) {
                finishRegistration()
            } else if (page == "Setup") {
                report("Setup cancelled. You can connect with Shizuku here instead.")
            }
        }
    }
    private val permissions = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        when {
            granted.isEmpty() -> report("No additional health access granted. You can review permissions in Health Connect.")
            HealthSync.selectedSource(this) != null -> sync()
            else -> chooseSource(automatic = true)
        }
    }
    private val backgroundPermission = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        if ("android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" in granted) {
            HealthSync.schedule(this)
            report("Background sync enabled.")
        } else report("Background sync is off. You can still sync manually.")
        checkHealthAccess()
    }
    private val saveWatchApk = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { destination ->
        if (destination != null) {
            watchUpdater.saveWatchApk(destination)
        }
    }
    private val bridgeChanges = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "relayStatus" || key == "linked" || key == "pebbleConfirmed") {
            if (page == "Setup" || page == "Computer") {
                root.removeCallbacks(updateSetup)
                root.post(updateSetup)
            } else if (page == "Overview" || page == "Settings") {
                if (key == "linked" || key == "pebbleConfirmed") {
                    render()
                } else {
                    connection?.text = connectionStatus()
                }
            }
        }
    }

    private val updateSetup = Runnable {
        if (page == "Setup" || page == "Computer") {
            if (isLinked()) {
                message = ""
                if (page == "Computer") {
                    navigate("Setup")
                    return@Runnable
                }
            }
            if (page == "Setup" && displayedPlan != pairingPlan(pairing.state.value)) {
                render()
            } else {
                connection?.text = connectionStatus()
            }
        }
    }

    private fun observePairing() {
        pairing.setVisible(true)
        if (pairingObserver == null) {
            pairingObserver = lifecycleScope.launch {
                pairing.state.collect {
                    if (page == "Setup") {
                        render()
                    }
                }
            }
        }
    }

    private fun stopObservingPairing() {
        root.removeCallbacks(updateSetup)
        if (pairingObserver != null) {
            pairing.setVisible(false)
            pairingObserver?.cancel()
            pairingObserver = null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra("page") == "Update") navigate("Update")
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        prefs.registerOnSharedPreferenceChangeListener(bridgeChanges)
        RelayService.restoreIfEnabled(this)
        observeUpdate()
        when (page) {
            "Diagnostics" -> observeDiagnostics()
            "Setup" -> observePairing()
            "Notifications" -> launchMirroringSetup()
            "Computer" -> {
                if (isLinked()) {
                    navigate("Setup")
                } else {
                    render()
                }
            }
            "Health", "HealthData" -> {
                render()
                checkHealthAccess()
            }
            "Overview", "Settings" -> render()
        }
    }

    override fun onPause() {
        foreground = false
        stopObservingUpdate()
        stopObservingDiagnostics()
        stopObservingPairing()
        prefs.unregisterOnSharedPreferenceChangeListener(bridgeChanges)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        backupScreen.saveState(outState)
        outState.putStringArrayList("reports", reports)
        outState.putString("selectedReport", selectedReport)
        outState.putString("page", page)
        outState.putStringArrayList("trail", navigation.saveTrail())
        outState.putBundle("offsets", Bundle().apply {
            navigation.saveOffsets().forEach { (route, y) -> putInt(route, y) }
        })
        outState.putInt("diagnosticTab", diagnosticTab)
        outState.putBoolean("manualInstall", manualInstall)
        outState.putInt("scrollPosition", scrollPosition)
        outState.putString("directNode", directRegistrationNode)
        if (!findingWatch && !updatingWatch) {
            outState.putString("message", message)
        }
        super.onSaveInstanceState(outState)
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        settingsModel.select(prefs.getString("watch", null))
        DisplayEditor.listen(this, ::saveAppearance)
        AmbientEditor.listen(this) { values -> settingsModel.edit(AmbientStyle.KEY, values) }
        watchUpdater.select(prefs.getString("watch", null))
        backupScreen = BackupScreen(this, watchUpdater, settingsModel)
        backupScreen.restoreState(state)
        reports = state?.getStringArrayList("reports")
        selectedReport = state?.getString("selectedReport")
        page = PhoneNavigation.destination(state?.getString("page") ?: intent.getStringExtra("page"))
        val offsets = state?.getBundle("offsets")
        navigation.restore(page, state?.getStringArrayList("trail"),
            offsets?.keySet()?.associateWith { offsets.getInt(it) }.orEmpty())
        diagnosticTab = state?.getInt("diagnosticTab") ?: 0
        manualInstall = state?.getBoolean("manualInstall") ?: false
        directRegistrationNode = state?.getString("directNode")
        renderedPage = page
        scrollPosition = state?.getInt("scrollPosition") ?: 0
        message = state?.getString("message") ?: message
        root = Ui.column(this).apply { setBackgroundColor(getColor(PAPER)) }
        setContentView(root)
        Ui.insets(this, root)
        render()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        lifecycleScope.launch {
            var previous = settingsModel.state.value
            settingsModel.state.collect { settings ->
                val changed = previous.options != settings.options
                when {
                    page == "Settings" && changed -> render()
                    watchSettingsPage && (changed || settings.options == null && previous.failed != settings.failed) -> render()
                    watchSettingsPage -> showSettingsNotice(settings)
                }
                previous = settings
                launchMirroringSetup()
            }
        }
        lifecycleScope.launch {
            settingsModel.demoState.collect {
                if (page == "Notifications") render()
            }
        }
        lifecycleScope.launch {
            var last = watchUpdater.backups.state.value
            watchUpdater.backups.state.collect { state ->
                if (state.restored > last.restored) {
                    settingsModel.refresh()
                }
                if (watchSettingsPage && last.restoring != state.restoring) {
                    render()
                }
                if (page == "Backups") {
                    if (last.busy && state.busy && last.operation == state.operation) {
                        backupScreen.updateProgress(state)
                    } else {
                        render()
                    }
                }
                last = state
            }
        }
        if ((watchSettingsPage || page == "Settings") && prefs.contains("watch")) {
            settingsModel.refresh()
        }
    }
    private fun back() {
        if (page == "Overview") finish() else navigate(navigation.parent ?: "Overview")
    }

    private fun render() {
        val samePage = renderedPage == page
        renderedPage = page
        val focused = if (samePage) root.findFocus()?.tag else null
        root.removeAllViews()
        updateBanner = null
        availability = null
        dashboard = null
        status = null
        connection = null
        progressLabel = null
        transferHeading = null
        progressBar = null
        countdown = null
        val topLevel = page in PhoneNavigation.tabs
        val heading = when (page) {
            "Health" -> "Health"
            "HealthData" -> "Data & privacy"
            "Settings" -> "Settings"
            "About" -> "About"
            "Setup" -> "Watch setup"
            "Computer" -> "Computer setup"
            "Display" -> "Display"
            "Controls" -> "Controls & launcher"
            "Battery" -> "Battery"
            "Recovery" -> "Permissions & recovery"
            "Notifications" -> "Notifications"
            "Update" -> if (prefs.contains("watch")) "Watch update" else "Watch installation"
            "Backups" -> "Backup & restore"
            "Diagnostics" -> "Battery diagnostics"
            "Reports" -> "Crash reports"
            "Report" -> "Report details"
            else -> appName
        }
        val bar = if (topLevel) topBar(heading) else toolbar(this, heading, ::back)
        settingsRefresh = null
        settingsProgress = null
        if (watchSettingsPage && prefs.contains("watch")) {
            settingsRefresh = tool(this, R.drawable.ic_refresh, "Refresh watch settings", settingsModel::refresh)
            settingsProgress = ProgressBar(this).apply {
                val inset = dp(context, 13)
                setPadding(inset, inset, inset, inset)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            bar.addView(settingsRefresh)
            bar.addView(settingsProgress, LinearLayout.LayoutParams(dp(this, 48), dp(this, 48)))
        }
        root.addView(bar)
        if (page != "Update" && page != "Overview" && prefs.contains("watch")) {
            updateBanner = title(this, "", 15, FOREST).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(context, 48)
                background = tap(context, MINT, 0, 0)
                setOnClickListener { navigate("Update") }
            }
            root.addView(updateBanner, LinearLayout.LayoutParams(-1, -2))
            showTransferBanner(watchUpdater.state.value)
        }
        settingsNotice = null
        if (watchSettingsPage && prefs.contains("watch")) {
            settingsNotice = text(this, "", 14, FOREST).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(context, 48)
                setPadding(dp(context, 12), 0, dp(context, 12), 0)
                background = tap(context, MINT, 0, 0)
            }
            root.addView(settingsNotice, LinearLayout.LayoutParams(-1, -2))
            showSettingsNotice(settingsModel.state.value)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            doOnLayout {
                scrollTo(0, scrollPosition)
                scrollPosition = scrollY
                setOnScrollChangeListener { _, _, vertical, _, _ -> if (parent === root) scrollPosition = vertical }
            }
        }
        val inset = dp(this, maxOf(18, (resources.configuration.screenWidthDp - 560) / 2))
        body = Ui.column(this).apply { setPadding(inset, dp(context, 6), inset, dp(context, 24)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        status = text(this, message, 14, INK).apply {
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = surface(context, MINT, 14, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        }
        root.addView(status, root.indexOfChild(scroll), LinearLayout.LayoutParams(-1, -2))
        when (page) {
            "Setup" -> setupSteps()
            "Computer" -> computerSetup()
            "Health" -> health()
            "HealthData" -> healthData()
            "Settings" -> settings()
            "Backups" -> backupScreen.show(body)
            "Display", "Controls", "Battery", "Recovery" -> watchSettings()
            "Notifications" -> notifications()
            "Update" -> watchUpdate()
            "Diagnostics" -> batteryDiagnostics()
            "Reports" -> crashReports()
            "Report" -> previewReport()
            "About" -> about()
            else -> overview()
        }
        if (focused != null) root.findViewWithTag<View>(focused)?.requestFocus()
        if (!topLevel) return
        root.addView(View(this).apply { setBackgroundColor(getColor(LINE)) }, LinearLayout.LayoutParams(-1, dp(this, 1)))
        val nav = LinearLayout(this).apply { setBackgroundColor(getColor(SURFACE)); setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 2)) }
        val tabs = listOf(
            Triple("Overview", "Watch", R.drawable.nav_watch),
            Triple("Health", "Health", R.drawable.nav_health),
            Triple("Settings", "Settings", R.drawable.nav_settings),
        )
        for ((destination, label, glyph) in tabs) {
            nav.addView(tab(this, label, glyph, destination == page) { navigate(destination) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(nav)
    }

    private fun topBar(heading: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(context, 20), dp(context, 10), dp(context, 12), dp(context, 10))
        minimumHeight = dp(context, 72)
        if (page == "Overview") {
            addView(ImageView(context).apply { setImageResource(R.drawable.brand_pixels) },
                LinearLayout.LayoutParams(dp(context, 32), dp(context, 32)).apply { marginEnd = dp(context, 10) })
        }
        addView(title(context, heading, if (page == "Overview") 24 else 31, INK).apply {
            isAccessibilityHeading = true
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (page == "Overview" && prefs.contains("watch")) {
            addView(tool(context, R.drawable.ic_refresh, "Refresh watch status") { watchUpdater.refresh() })
        }
    }

    private fun action(label: String, primary: Boolean = false, fn: () -> Unit) {
        add(body, button(this, label, if (primary) FOREST else SURFACE, if (primary) ON_PRIMARY else FOREST, if (primary) 0 else LINE, fn), 10)
    }
    private fun row(name: String, detail: String = "", fn: (() -> Unit)? = null) {
        add(body, PhoneUi.row(this, name, detail, fn?.let { Runnable { it() } }), 8)
    }
    private fun section(label: String) {
        Ui.gap(body, 10)
        add(body, title(this, label, 17, INK).apply { isAccessibilityHeading = true }, 9)
    }
    private fun copy(value: String) { add(body, text(this, value, 16, MUTED), 16) }
    private fun rows(block: LinearLayout.() -> Unit) {
        add(body, group(this).apply(block), 8)
    }

    private fun LinearLayout.entry(icon: Int, name: String, detail: String = "", fn: () -> Unit) {
        join(this, item(context, icon, name, detail, fn))
    }

    private fun navigate(next: String, stopTest: Boolean = false) {
        if (page == "Diagnostics" && next != page) {
            val test = diagnostics.state.value
            if (test.phoneWakeId == null && test.stage != TestStage.IDLE && !stopTest) {
                AlertDialog.Builder(this).setTitle("Cancel the running test?")
                    .setMessage("Leaving this page stops the test and discards this run.")
                    .setNegativeButton("Keep testing", null)
                    .setPositiveButton("Cancel test") { _, _ -> navigate(next, stopTest = true) }.show()
                return
            }
            stopObservingDiagnostics()
            if (test.phoneWakeId == null) diagnostics.cancel()
        }
        if (page == "Setup" && next != page) {
            stopObservingPairing()
            pairing.reset()
        }
        if (next == "Diagnostics" && navigation.parent != next) diagnosticTab = 0
        if (next == "Update" && next != page) manualInstall = false
        scrollPosition = navigation.move(page, next, scrollPosition)
        page = next
        if (next != "Reports" && next != "Report") reports = null
        if (next != "Report") selectedReport = null
        message = ""
        if (next == "Diagnostics" && foreground) {
            observeDiagnostics()
            return
        }
        if (next == "Health" || next == "HealthData") checkHealthAccess()
        if (next == "Setup" && foreground) {
            observePairing()
        }
        if ((next == "Update" || next == "Overview" || next == "Setup") && foreground) {
            observeUpdate()
        }
        render()
        if ((watchSettingsPage || page == "Settings") && prefs.contains("watch")) {
            settingsModel.refresh()
        }
    }
    private fun isLinked() = prefs.getBoolean("relay", false) && RelayService.isLinked()
    private fun connectionStatus() = if (prefs.getBoolean("relay", false))
        prefs.getString("relayStatus", "Getting your phone ready…") ?: "Getting your phone ready…"
        else "Phone connection is off"
    private fun watchArt() = ImageView(this).apply {
        setImageResource(R.drawable.watch_hero)
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun overview() {
        val hero = panel(this, HERO, 26, 0).apply { clipToOutline = true }
        if (!prefs.contains("watch")) {
            hero.gravity = Gravity.CENTER
            hero.addView(watchArt(), LinearLayout.LayoutParams(dp(this, 200), dp(this, 242)))
            add(body, hero, 22)
            add(body, title(this, "PebbleOS on your wrist", 29, INK), 8)
            copy("Open $appName on your paired Wear OS watch. We’ll find it and help you connect the official Pebble app.")
            action("Find my watch", true) {
                navigate("Setup")
                chooseWatch()
            }
            rows {
                entry(R.drawable.ic_update, "Install the watch app", "First time? Save the APK and get instructions.") { navigate("Update") }
                entry(R.drawable.ic_link, "Pair a Wear OS watch") { openLink("https://support.google.com/wearos/answer/6056630") }
            }
            copy("You can also use PebbleOS on the watch without a phone connection.")
            return
        }
        val linked = isLinked()
        val enabled = prefs.getBoolean("relay", false)
        val summary = when {
            linked -> "Pebble linked"
            !enabled -> "Phone link off"
            prefs.getBoolean("pebbleConfirmed", false) -> "Pebble offline"
            prefs.getBoolean("pebbleAdded", false) -> "Waiting for Pebble"
            else -> "Setup incomplete"
        }
        val labels = Ui.column(this).apply {
            setPaddingRelative(dp(context, 19), dp(context, 22), 0, dp(context, 22))
        }
        add(labels, title(this, watchName, 27, HERO_INK).apply {
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }, 14)
        availability = text(this, "", 14, HERO_DETAIL)
        add(labels, availability, 5)
        add(labels, title(this, summary, 14, HERO_INK).apply { dot(linked) }, 0)
        hero.orientation = LinearLayout.HORIZONTAL
        hero.gravity = Gravity.CENTER_VERTICAL
        hero.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val artWidth = minOf(145, resources.configuration.screenWidthDp / 3)
        hero.minimumHeight = dp(this, artWidth * 14 / 10)
        hero.addView(watchArt(), LinearLayout.LayoutParams(dp(this, artWidth), -1).apply {
            marginEnd = dp(this@MainActivity, 12)
        })
        add(body, hero, 12)
        if (!linked) {
            val next = when {
                !enabled -> "Set up phone connection"
                prefs.getBoolean("pebbleConfirmed", false) -> "Reconnect Pebble"
                else -> "Continue setup"
            }
            action(next, true) { navigate("Setup") }
        }
        section("Quick settings")
        rows {
            entry(R.drawable.ic_display, "Display", "Watch face & always-on clock") { navigate("Display") }
            entry(R.drawable.ic_bell, "Notifications", "Delivery, vibration & test alert") { navigate("Notifications") }
            entry(R.drawable.ic_touch, "Controls & launcher", "Buttons, gestures & Wear OS apps") { navigate("Controls") }
        }
        section("Watch status")
        rows {
            dashboard = item(context, R.drawable.ic_update, "Watch update", "Checking…") { navigate("Update") }
            join(this, dashboard)
            entry(R.drawable.ic_external, if (pebbleInstalled()) "Open Pebble" else "Get the Pebble app",
                "Watch faces, apps & timeline", ::openPebble)
        }
        showDashboard(watchUpdater.state.value)
    }

    private fun TextView.dot(connected: Boolean) {
        val size = dp(context, 8)
        val dot = surface(context, LIME, 6, 0).apply {
            if (connected) setColor(context.getColor(R.color.pebble_success))
            setBounds(0, 0, size, size)
        }
        compoundDrawablePadding = dp(context, 8)
        setCompoundDrawablesRelative(dot, null, null, null)
    }

    private fun pairingPlan(progress: PairingProgress) = PairingPlan(
        selected = prefs.contains("watch"),
        enabled = prefs.getBoolean("relay", false),
        installed = pebbleInstalled(),
        stopped = pebbleStopped(),
        requested = prefs.getBoolean("pebbleAdded", false),
        confirmed = prefs.getBoolean("pebbleConfirmed", false),
        client = RelayService.hasClient(),
        linked = isLinked(),
        registeringAgain = progress.registeringAgain || progress.busy
    )

    private fun connectionPanel() {
        val details = panel(this, SURFACE, 19, 14)
        details.addView(title(this, "Phone connection", 16, INK))
        connection = text(this, connectionStatus(), 14, MUTED).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        add(details, connection, 4)
        add(body, details, 8)
    }

    private fun setupSteps() {
        val progress = pairing.state.value
        val watchName = prefs.getString("watchName", null).orEmpty().ifBlank { "Your Wear OS watch" }
        val plan = pairingPlan(progress)
        if (displayedPlan?.step != plan.step) scrollPosition = 0
        displayedPlan = plan
        val step = plan.step
        if (step == PairingStep.CONNECTED) {
            message = ""
            status?.visibility = View.GONE
        } else if (progress.notice.isNotBlank()) {
            status?.apply {
                text = progress.notice
                visibility = View.VISIBLE
            }
        }
        when (step) {
            PairingStep.FIND -> {
                setupCard(1, "Find your watch", "Open $appName on your paired Wear OS watch and keep it nearby.")
                if (findingWatch) {
                    busy("Looking for your watch…")
                } else {
                    action("Find my watch", true, ::chooseWatch)
                }
                row("Install the watch app", "Save the watch APK and see installation instructions.") { navigate("Update") }
                row("Pair a Wear OS watch", "Get help pairing with Android.") {
                    openLink("https://support.google.com/wearos/answer/6056630")
                }
                return
            }
            PairingStep.ENABLE -> {
                setupCard(2, "Connect $watchName", "Allow $appName to pass messages between the official Pebble app and your watch.")
                if (updatingWatch) {
                    busy("Contacting your watch…")
                } else {
                    action("Turn on connection", true) { setPhoneConnection(true) }
                }
            }
            PairingStep.INSTALL -> {
                setupCard(3, "Install Pebble", "Get the official Pebble app on this phone. Open it once, finish its welcome screens and come back here.")
                action("Get Pebble", true, ::openPebble)
            }
            PairingStep.OPEN_FIRST -> {
                setupCard(3, "Open Pebble first", "Finish the welcome screens in the official Pebble app. Then return here to add $watchName.")
                action("Open Pebble", true, ::openPebble)
            }
            PairingStep.REGISTER -> registrationStep(progress)
            PairingStep.FINISH -> {
                val heading = when {
                    plan.client -> "Connecting to $watchName"
                    plan.confirmed -> "Reconnect your watch"
                    else -> "Finish in Pebble"
                }
                val detail = when {
                    plan.client -> "Pebble reached this phone. Keep $appName open on your watch while it responds."
                    plan.confirmed -> "Open Devices in Pebble and select your existing watch. You only need Shizuku again if the entry is missing."
                    else -> "Request sent. In Pebble, open Devices and select the new QEMU 1 or Pebble Wear entry. Return here to check the connection."
                }
                setupCard(3, heading, detail)
                action("Open Pebble", true, ::openPebble)
                if (!updatingWatch) {
                    row("Watch missing from Devices?", "See ways to add the watch again.") {
                        message = ""
                        pairing.reset(registeringAgain = true)
                    }
                }
            }
            PairingStep.CONNECTED -> {
                setupCard(3, "Connected to $watchName", "The watch has responded to Pebble. You can stop Shizuku now.")
                action("Done", true) { navigate("Overview") }
                action("Open Pebble", false, ::openPebble)
            }
        }
        section("Connection")
        val locked = progress.busy || updatingWatch || findingWatch
        rows {
            join(this, item(context, R.drawable.ic_watch, watchName, if (locked) "Selected watch" else "Change watch",
                if (locked) null else Runnable { chooseWatch() }))
            if (plan.enabled) {
                connection = text(context, connectionStatus(), 14, MUTED).apply {
                    setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                join(this, connection)
            }
        }
        if (step == PairingStep.REGISTER || step == PairingStep.FINISH) {
            if (updatingWatch) {
                busy("Checking your watch and phone…")
            } else if (!progress.busy) {
                row("Repair connection", "Check the selected watch and retry the phone connection.") {
                    pairing.reset(progress.registeringAgain)
                    setPhoneConnection(true, repair = true)
                }
            }
        }
    }

    private fun setupCard(number: Int, heading: String, detail: String) {
        val track = LinearLayout(this)
        listOf("Watch", "Phone", "Pebble").forEachIndexed { index, label ->
            val step = Ui.column(this)
            val reached = index < number
            step.addView(View(this).apply { background = surface(context, if (reached) FOREST else LINE, 3, 0) },
                LinearLayout.LayoutParams(-1, dp(this, 5)))
            Ui.gap(step, 6)
            add(step, title(this, label, 13, if (reached) FOREST else MUTED).apply {
                isSelected = index == number - 1
                gravity = Gravity.CENTER
            }, 0)
            track.addView(step, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index != 0) marginStart = dp(this@MainActivity, 6)
            })
        }
        add(body, track, 23)
        add(body, title(this, heading, 28, INK).apply { isAccessibilityHeading = true }, 8)
        copy(detail)
    }

    private fun busy(label: String) {
        val progress = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val size = dp(this, 24)
        progress.addView(ProgressBar(this), LinearLayout.LayoutParams(size, size))
        progress.addView(text(this, label, 15, INK).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(this@MainActivity, 12) })
        add(body, progress, 16)
    }

    private fun registrationStep(progress: PairingProgress) {
        val direct = directSetupIntent()
        if (!hasPebbleReceiver()) {
            if (direct == null) {
                setupCard(3, "Update Pebble", "This version of the official Pebble app can’t add a virtual watch.")
                action("Get the latest Pebble app", true) { openLink("https://repebble.com/app") }
            } else {
                setupCard(3, "Add your watch to Pebble", "Confirm the connection in the official Pebble app.")
                action("Connect in Pebble", true) { openDirectSetup(direct) }
            }
            return
        }
        val manager = packageManager.getLaunchIntentForPackage(ShizukuRegistration.MANAGER_PACKAGE)
        val detail = when (progress.access) {
            ShizukuAccess.UNAVAILABLE -> when {
                manager == null -> "Install Shizuku on this phone to add the watch without a computer."
                Build.VERSION.SDK_INT >= 30 -> "Open Shizuku and start it using Wireless debugging. Return here when it says it’s running."
                else -> "Start Shizuku with a computer or root access, then return here."
            }
            ShizukuAccess.OUTDATED -> "Update Shizuku to version 13 or later, start it and return here."
            ShizukuAccess.BLOCKED -> "In Shizuku, open Authorized applications and allow $appName. Then return here."
            ShizukuAccess.ASK -> "Shizuku is running. Allow $appName to send a one-time request to the official Pebble app."
            ShizukuAccess.GRANTED -> "Shizuku is ready and access is granted. Send the request to add this watch to the official Pebble app."
        }
        setupCard(3, "Add your watch to Pebble", if (direct != null && !progress.canConnect)
            "Confirm the request in Pebble. You can also use Shizuku or a computer." else detail)
        if (direct == null) {
            copy(if (progress.canConnect) "You can stop Shizuku after linking."
                else "Shizuku lets $appName send a one-time setup request. You can stop it after linking.")
        }
        if (progress.busy) {
            busy(progress.task.label)
            action("Cancel") { pairing.reset(progress.registeringAgain) }
            return
        }
        if (updatingWatch) {
            return
        }
        val ready = progress.canConnect
        when {
            ready -> action("Connect with Shizuku", true) {
                message = ""
                pairing.connect()
            }
            direct != null -> action("Connect in Pebble", true) { openDirectSetup(direct) }
            progress.access == ShizukuAccess.OUTDATED || manager == null -> {
                action(if (manager == null) { "Get Shizuku" } else { "Update Shizuku" }, true) {
                    openLink("https://shizuku.rikka.app/download/")
                }
            }
            else -> action("Open Shizuku", true) { launchApp(manager) }
        }
        if (!ready) {
            if (direct != null) {
                section("Use Shizuku instead")
                copy(detail)
                if (manager == null || progress.access == ShizukuAccess.OUTDATED) {
                    action("Get Shizuku") { openLink("https://shizuku.rikka.app/download/") }
                } else action("Open Shizuku") { launchApp(manager) }
            }
            action("Check Shizuku again") {
                message = ""
                pairing.connect(checkOnly = true)
            }
            if (Build.VERSION.SDK_INT >= 30) {
                row("How to start Shizuku", "Use Wireless debugging on this phone.") { openLink(shizukuSetupGuide) }
            }
        } else if (direct != null) {
            action("Connect in Pebble") { openDirectSetup(direct) }
        }
        row("Use a computer", "Copy the setup command for this phone.") { navigate("Computer") }
    }

    private fun computerSetup() {
        section("1   On this phone")
        copy("Enable USB debugging in Developer options. Connect to a computer with Android Platform Tools and allow debugging when prompted.")
        section("2   On your computer")
        copy("Run this command in a terminal with ADB available.")
        val command = PebbleRegistrationService.computerCommand()
        add(body, text(this, command, 14, INK).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = surface(context, SURFACE, 14, 0)
            val inset = dp(context, 16)
            setPadding(inset, inset, inset, inset)
        }, 16)
        action("Copy setup command", true) {
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("Pebble setup", command))
            report("Setup command copied.")
        }
        section("3   Verify in Pebble")
        copy("In the Pebble app, open Devices and select QEMU 1 or Pebble Wear. Return here to check the link. You can then turn USB debugging off.")
        action("I’ve run the command", false, ::finishRegistration)
        connectionPanel()
    }

    private fun checkHealthAccess() {
        checkingAccess?.cancel()
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) return
        checkingAccess = lifecycleScope.launch {
            try {
                healthAccess = HealthConnectClient.getOrCreate(this@MainActivity).permissionController.getGrantedPermissions()
                accessFailed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                healthAccess = null
                accessFailed = true
            }
            if (page == "Health" || page == "HealthData") render()
        }
    }

    private fun health() {
        val available = HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE
        val source = HealthSync.selectedSource(this)
        val granted = healthAccess.orEmpty().intersect(HealthSync.permissions)
        val background = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" in healthAccess.orEmpty()
        val card = panel(this, SURFACE, 22, 20)
        val label = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        label.addView(icon(this, R.drawable.ic_heart, FOREST), LinearLayout.LayoutParams(dp(this, 24), dp(this, 24)))
        label.addView(title(this, "Health Connect", 15, FOREST), LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(this@MainActivity, 9)
        })
        add(card, label, 16)
        add(card, title(this, source?.let(::providerName) ?: "Bring your history to Pebble", 25, INK), 6)
        val detail = when {
            !available -> "Install or update Health Connect on this phone to import your activity."
            accessFailed -> "We couldn’t check your Health Connect permissions."
            healthAccess == null -> "Checking access…"
            source == null -> "Import up to 30 days of activity, heart rate and sleep. Pick one source to avoid duplicates."
            granted.isEmpty() -> "Access is off. Allow the measurements you’d like to share."
            else -> "Last 30 days · ${granted.size} of ${HealthSync.permissions.size} permissions granted"
        }
        add(card, text(this, detail, 15, MUTED), 16)
        fun primary(label: String, action: () -> Unit) = add(card, button(this, label, FOREST, ON_PRIMARY, 0, action), 0)
        when {
            !available -> primary("Get Health Connect") { openLink("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata") }
            accessFailed -> primary("Check access again", ::checkHealthAccess)
            healthAccess == null -> Unit
            granted.isEmpty() -> primary("Allow health access", ::grantHealth)
            source == null -> primary("Choose a source") { chooseSource() }
            else -> primary("Sync history now", ::sync)
        }
        add(body, card, 8)
        if (available && source != null && granted.isNotEmpty()) {
            section("Sync")
            rows {
                entry(R.drawable.ic_apps, "Data source", providerName(source)) { chooseSource() }
                entry(R.drawable.ic_refresh, "Background sync", if (background) "Allowed · About every 6 hours" else "Off · Tap to allow") {
                    if (background) openHealthSettings() else backgroundHealth()
                }
            }
        }
        section("Access")
        rows {
            if (prefs.contains("watch")) {
                entry(R.drawable.ic_watch, "Watch measurements", "Review access on $watchName", ::reviewWatchPermissions)
            }
            entry(R.drawable.ic_shield, "Data & privacy", "Permissions, storage & clearing history") { navigate("HealthData") }
        }
    }

    private fun openHealthSettings() {
        launchApp(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
    }

    private fun healthData() {
        val source = HealthSync.selectedSource(this)
        val available = HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE
        rows {
            entry(R.drawable.ic_info, "How your data is used", "What’s read and where it goes") {
                startActivity(Intent(context, HealthRationaleActivity::class.java))
            }
            if (available) {
                if (!healthAccess.orEmpty().containsAll(HealthSync.permissions)) {
                    entry(R.drawable.ic_heart, "Choose measurements", "Allow additional data types", ::grantHealth)
                }
                entry(R.drawable.ic_shield, "Health Connect settings", "Review or revoke access", ::openHealthSettings)
            }
            entry(R.drawable.ic_external, "Pebble export", "Keep export off in Pebble if this is your only watch.", ::openPebble)
        }
        if (prefs.contains("watch") || source != null) {
            section("Clear data")
            copy("Your original records stay in the health app.")
            rows {
                if (prefs.contains("watch")) {
                    entry(R.drawable.ic_watch, "Clear watch measurements", watchName) {
                        confirmWatchAction("Clear measurements on $watchName?", "This removes the health cache stored by $appName on the watch.",
                            "clearHealth", "Watch health cache cleared.")
                    }
                }
                if (source != null) {
                    entry(R.drawable.ic_phone, "Clear imported history", "From ${providerName(source)}") {
                        AlertDialog.Builder(context).setTitle("Clear imported history?")
                            .setMessage("This removes the shared copy. Your next manual or background sync can import it again.")
                            .setNegativeButton("Keep", null)
                            .setPositiveButton("Clear") { _, _ ->
                                lifecycleScope.launch {
                                    try {
                                        HealthSync.clear(this@MainActivity)
                                        report("Removal queued for your watch.")
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) { report(error.message) }
                                }
                            }.show()
                    }
                }
            }
        }
    }

    private fun settings() {
        val selected = prefs.contains("watch")
        val options = watchOptions
        val relay = prefs.getBoolean("relay", false)
        rows {
            if (!selected) {
                entry(R.drawable.ic_watch, "Set up a watch", "Find a paired Wear OS watch") { navigate("Setup") }
            } else {
                entry(R.drawable.ic_watch, watchName, "Switch watch", ::chooseWatch)
                join(this, toggle(context, "Phone connection", if (relay) "Link this phone to the watch" else "Using PebbleOS on its own", relay) {
                    if (!relay) navigate("Setup")
                    setPhoneConnection(!relay)
                })
                entry(R.drawable.ic_link, "Pebble app", if (isLinked()) "Connected" else "Set up or repair link") { navigate("Setup") }
            }
        }
        if (selected) {
            section("Your watch")
            rows {
                entry(R.drawable.ic_display, "Display", when (options?.getString(WatchOptions.AOD_MODE)) {
                    WatchOptions.AOD_MINIMAL -> "Always-on · Minimal clock"
                    WatchOptions.AOD_PEBBLE -> "Always-on · Dimmed face"
                    WatchOptions.AOD_OFF -> "Always-on · Blank"
                    else -> "Appearance & always-on"
                }) { navigate("Display") }
                entry(R.drawable.ic_bell, "Notifications", when (options?.getString(AlertOptions.MODE)) {
                    AlertOptions.PEBBLE -> "PebbleOS"
                    AlertOptions.WEAR -> "Wear OS"
                    AlertOptions.HYBRID -> "Hybrid"
                    else -> "Delivery & test alert"
                }) { navigate("Notifications") }
                entry(R.drawable.ic_touch, "Controls & launcher", when {
                    options?.containsKey(WatchOptions.TOUCH_ONLY) != true -> "Gestures & apps"
                    options.getBoolean(WatchOptions.TOUCH_ONLY) -> "Touch only"
                    else -> "Virtual buttons"
                }) { navigate("Controls") }
                entry(R.drawable.ic_battery, "Battery", "Performance & background apps") { navigate("Battery") }
                entry(R.drawable.ic_shield, "Permissions & recovery") { navigate("Recovery") }
            }
        }
        section("Maintenance")
        rows {
            entry(R.drawable.ic_update, if (selected) "Watch update" else "Install the watch app") { navigate("Update") }
            if (selected) {
                entry(R.drawable.ic_backup, "Backup & restore") { navigate("Backups") }
                entry(R.drawable.ic_activity, "Battery diagnostics") { navigate("Diagnostics") }
                entry(R.drawable.ic_list, "Crash reports", "Get recent failures from your watch") {
                    navigate("Reports")
                    fetchReports()
                }
            }
            entry(R.drawable.ic_info, "About & help", "${BuildConfig.VERSION_NAME}") { navigate("About") }
        }
    }

    private fun crashReports() {
        if (!prefs.contains("watch")) {
            copy("Choose a watch to get its crash reports.")
            action("Find my watch", true, ::chooseWatch)
            return
        }
        copy("Your watch keeps up to three reports. They may include song titles, notifications or other private text. Review a report before sharing it.")
        reports?.let { items ->
            if (items.isEmpty()) {
                row("No reports saved", "If Pebble froze or closed without a report, get the current log before restarting it.")
            } else {
                section("Newest first")
                val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())
                items.forEach { item ->
                    val header = item.substringBefore('\n')
                    val timestamp = header.substringBefore("  ")
                    val localTime = runCatching { formatter.format(Instant.parse(timestamp)) }.getOrDefault(timestamp)
                    row(header.substringAfter("  "), localTime) {
                        selectedReport = item
                        navigate("Report")
                    }
                }
            }
        }
        action("Refresh reports", reports.isNullOrEmpty()) { fetchReports() }
        action("Get current log") {
            val node = prefs.getString("watch", null) ?: return@action
            runWatchTask {
                val reply = watchRequest(node, WatchOptions.CURRENT_LOG)
                if (page != "Reports" || node != prefs.getString("watch", null)) return@runWatchTask
                val content = reply.getString(WatchOptions.CURRENT_LOG)
                when {
                    content == null || content.toByteArray().size > WatchOptions.REPORT_BYTES ->
                        report("Update $appName on your watch to get its current log.")
                    content.isEmpty() -> report("No current log. Open $appName on the watch and try again.")
                    else -> {
                        selectedReport = content
                        navigate("Report")
                    }
                }
            }
        }
        if (!reports.isNullOrEmpty()) row("Clear reports on watch") {
            AlertDialog.Builder(this).setTitle("Clear crash reports?")
                .setMessage("This removes all reports from your watch. Files saved on your phone will stay there.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ -> fetchReports(clear = true) }.show()
        }
    }
    private fun fetchReports(clear: Boolean = false) {
        val node = prefs.getString("watch", null) ?: return
        runWatchTask {
            val command = if (clear) WatchOptions.CLEAR_CRASH_REPORTS else WatchOptions.CRASH_REPORTS
            val reply = watchRequest(node, command)
            if (page != "Reports" || node != prefs.getString("watch", null)) return@runWatchTask
            val items = reply.getStringArrayList(WatchOptions.CRASH_REPORTS)
            if (items == null || items.size > WatchOptions.REPORT_COUNT ||
                items.any { it.isEmpty() || it.toByteArray().size > WatchOptions.REPORT_BYTES }) {
                report("Update $appName on your watch to get crash reports.")
                return@runWatchTask
            }
            reports = items
            message = if (clear) "Crash reports cleared." else ""
            render()
        }
    }
    private fun previewReport() {
        val content = selectedReport
        if (content == null) {
            action("Back to reports", true) { navigate("Reports") }
            return
        }
        action("Save text file", true) {
            try { saveReport.launch("pebble-log-${content.take(19).replace(':', '-')}.txt") }
            catch (_: android.content.ActivityNotFoundException) { report("File picker unavailable. Use Share text instead.") }
        }
        action("Share text") {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "$appName diagnostics")
                .putExtra(Intent.EXTRA_TEXT, content)
            startActivity(Intent.createChooser(send, "Share diagnostics"))
        }
        add(body, text(this, content, 13, INK).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }, 8)
    }

    private fun observeDiagnostics() {
        stopObservingDiagnostics()
        diagnostics.select(prefs.getString("watch", null))
        if (diagnostics.state.value.phoneWakeId != null) message = ""
        diagnosticObserver = lifecycleScope.launch {
            var prior = diagnostics.state.value
            diagnostics.state.collect { state ->
                if (prior.stage != TestStage.IDLE && state.stage == TestStage.IDLE &&
                    (prior.history != state.history || prior.phoneWakeReport != state.phoneWakeReport)) {
                    diagnosticTab = 2
                    scrollPosition = 0
                }
                prior = state
                if (state.stage == TestStage.RECORDING && countdown != null) {
                    showRemainingTime(state)
                } else {
                    render()
                }
            }
        }
    }

    private fun stopObservingDiagnostics() {
        diagnosticObserver?.cancel()
        diagnosticObserver = null
    }

    private fun showRemainingTime(state: DiagnosticState) {
        val phase = state.motionPhase
        if (state.phoneWakeId != null) {
            val seconds = (state.remaining % 60).toString().padStart(2, '0')
            countdown?.text = "${state.remaining / 60}:$seconds left"
            progressBar?.progress = DiagnosticWire.PHONE_WAKE_MS / 1000 - state.remaining
            return
        }
        if (phase == null) {
            countdown?.text = "${state.remaining} s left"
            progressBar?.progress = state.seconds - state.remaining
            return
        }
        val phaseName = when (phase) {
            DiagnosticWire.PHASE_NORMAL -> "A · Normal operation"
            DiagnosticWire.PHASE_LOCAL -> "B · Android sampling only"
            else -> "C · Sampling paused"
        }
        if (progressLabel?.text != phaseName) {
            progressLabel?.text = phaseName
        }
        countdown?.text = "${state.remaining} s left in ${phaseName.first()}"
        progressBar?.progress = (phase + 1) * (DiagnosticWire.PHASE_MS / 1000) - state.remaining
    }

    private fun batteryDiagnostics() {
        val node = prefs.getString("watch", null)
        if (node == null) {
            copy("Choose a paired Wear OS watch to run a test.")
            action("Find my watch", true) { navigate("Setup") }
            return
        }
        val watchName = prefs.getString("watchName", null).orEmpty().ifBlank { "Your watch" }
        val state = diagnostics.state.value
        val phoneWake = state.phoneWakeId != null
        if (state.stage != TestStage.IDLE) {
            val motion = state.motionPhase != null
            body.keepScreenOn = !phoneWake
            when (state.stage) {
                TestStage.STARTING -> busy(when {
                    phoneWake -> "Checking phone wakes on $watchName…"
                    motion -> "Starting motion test on $watchName…"
                    else -> "Reading initial counters on $watchName…"
                })
                TestStage.FINISHING -> busy("Collecting the final readings…")
                TestStage.RECORDING -> {
                    val hero = panel(this, HERO, 26, 19)
                    add(hero, title(this, if (phoneWake) "Phone wakes · $watchName" else watchName, 15, LIME), 8)
                    if (motion) {
                        progressLabel = title(this, "", 19, HERO_INK).apply {
                            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        }
                        add(hero, progressLabel, 6)
                    }
                    countdown = title(this, "", if (motion) { 26 } else { 34 }, HERO_INK)
                    add(hero, countdown, 12)
                    progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = when {
                            phoneWake -> DiagnosticWire.PHONE_WAKE_MS / 1000
                            motion -> 3 * DiagnosticWire.PHASE_MS / 1000
                            else -> state.seconds
                        }
                        progressTintList = android.content.res.ColorStateList.valueOf(getColor(LIME))
                    }
                    add(hero, progressBar, 2)
                    add(body, hero, 14)
                    showRemainingTime(state)
                }
                TestStage.IDLE -> Unit
            }
            if (phoneWake) {
                copy("Let the watch dim and keep the phone connected. You can leave this page. Find the report under Results in Battery diagnostics.")
            } else if (motion) {
                copy("Keep your wrist raised and leave the face untouched. Motion input returns automatically when the test ends or you cancel.")
            } else {
                copy("Keep the watch awake and use it normally. The test won’t change the watch’s screen timeout.")
            }
            action("Cancel test") { diagnostics.cancel() }
            return
        }
        if (state.error.isNotEmpty()) {
            report(state.error)
            if (phoneWake) {
                action("Check test again", true) { message = ""; diagnostics.startPhoneWake() }
                action("Cancel test") { message = ""; diagnostics.cancel() }
                return
            }
            if (state.updateRequired || state.motionUpdateRequired) {
                action("Watch update", true) { navigate("Update") }
            }
        }
        val history = state.history.primary?.let { DiagnosticHistoryView(body, state.history, diagnostics) }
        modes(listOf("Usage", "Tests", "Results"), diagnosticTab) {
            diagnosticTab = it
            scrollPosition = 0
            message = ""
            render()
        }
        when (diagnosticTab) {
            0 -> {
                PassiveUsageView(body, diagnostics).show(state.usage)
                if (state.usage.error.isNotBlank()) row("Watch update", "Check the installed version") { navigate("Update") }
                return
            }
            2 -> {
                state.phoneWakeReport?.let { report ->
                    row("Phone wakes", report.substringBefore('\n')) { showPhoneWakeReport(report) }
                }
                if (history == null && state.phoneWakeReport == null) {
                    section("No saved tests")
                    copy("Run a test to see the results here.")
                    action("Choose a test", true) { diagnosticTab = 1; render() }
                } else if (history != null) {
                    history.summary()
                    history.details()
                }
                return
            }
        }
        val wake = panel(this, SURFACE, 23, 18)
        add(wake, title(this, "Phone wakes · 10 min", 19, INK), 8)
        add(wake, text(this, "See what wakes PebbleOS while the watch is dim. Unplug the watch and leave it connected to your phone. The test saves counts and timings without message content.", 15, INK), 14)
        add(wake, button(this, "Start phone wake test", FOREST, ON_PRIMARY, 0) {
            message = ""
            scrollPosition = 0
            diagnostics.startPhoneWake()
        }, if (state.phoneWakeReport == null) 0 else 8)
        state.phoneWakeReport?.let { report ->
            add(wake, button(this, "View latest phone wake report", SURFACE, FOREST, LINE) {
                showPhoneWakeReport(report)
            }, 0)
        }
        add(body, wake, 14)
        val motion = panel(this, MINT, 23, 18)
        add(motion, title(this, "Motion test · 3 × ${DiagnosticWire.PHASE_MS / 1000} s", 19, INK), 8)
        add(motion, text(this, "Leave the same Pebble watchface open and keep your wrist raised. The test asks the watch to stay awake.", 15, INK), 10)
        add(motion, text(this, "A · Normal operation\nB · Android samples motion without sending it to PebbleOS\nC · The app stops sampling motion", 15, INK), 10)
        add(motion, text(this, "Pebble motion input pauses in B and C and resumes automatically.", 14, INK), 14)
        add(motion, button(this, "Start A/B/C motion test", FOREST, ON_PRIMARY, 0) {
            message = ""
            scrollPosition = 0
            diagnostics.startMotion()
        }, 0)
        add(body, motion, 14)
        section("Timed test")
        copy("Measure emulator CPU use while the watch face is still or while scrolling through menus.")
        val durations = BatteryDiagnostics.durations
        row("Test duration", "${state.seconds} seconds") {
            AlertDialog.Builder(this).setTitle("Test duration")
                .setSingleChoiceItems(durations.map { "$it seconds" }.toTypedArray(), durations.indexOf(state.seconds)) { dialog, which ->
                    dialog.dismiss()
                    diagnostics.duration(durations[which])
                }.show()
        }
        action("Start timed test") {
            message = ""
            scrollPosition = 0
            diagnostics.start()
        }
    }

    private fun showPhoneWakeReport(report: String) {
        AlertDialog.Builder(this).setTitle("Phone wakes")
            .setMessage(report)
            .setPositiveButton("Copy report") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Phone wakes", report))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                AlertDialog.Builder(this).setTitle("Clear the phone wake report?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> diagnostics.clearPhoneWakeReport() }.show()
            }
            .setNegativeButton("Close", null).show()
    }

    private fun showDashboard(state: WatchUpdateState) {
        availability?.apply {
            text = when {
                state.options != null -> "Wear OS online"
                state.checking -> "Checking Wear OS…"
                else -> "Wear OS offline"
            }
            dot(state.options != null)
        }
        dashboard?.heading?.text = state.summary
        dashboard?.subtitle?.text = when {
            state.checking && state.installed == null -> "Reading installed version…"
            state.options == null -> "Check the connection and try again"
            state.runtime.isNotBlank() -> "Emulator ${state.runtime.lowercase()}"
            else -> "Emulator status unavailable"
        }
    }

    private fun showTransferBanner(state: WatchUpdateState) {
        updateBanner?.apply {
            text = state.transferStatus
            visibility = if (text.isEmpty()) { View.GONE } else { View.VISIBLE }
        }
    }

    private fun observeUpdate() {
        val node = prefs.getString("watch", null)
        if (node == null && page != "Update") {
            return
        }
        updateObserver?.cancel()
        watchUpdater.open(node, showStatus = page == "Update" || page == "Overview")
        updateObserver = lifecycleScope.launch {
            var cached: DataMap? = null
            var wasUpdating = watchUpdater.state.value.run { progress != null || awaitingApproval }
            watchUpdater.state.collect { state ->
                if (node != prefs.getString("watch", null)) {
                    return@collect
                }
                if (node != null && state.options != null && state.options !== cached) {
                    cached = state.options
                    cacheWatchOptions(node, state.options, state.requestedAt)
                }
                val updating = state.progress != null || state.awaitingApproval
                when {
                    page == "Backups" && wasUpdating != updating -> render()
                    page == "Overview" -> showDashboard(state)
                    page != "Update" -> showTransferBanner(state)
                    state.progress != null && progressLabel != null -> showUpdateProgress(state.progress)
                    else -> render()
                }
                wasUpdating = updating
            }
        }
    }

    private fun stopObservingUpdate() {
        if (updateObserver != null) {
            updateObserver?.cancel()
            updateObserver = null
            watchUpdater.hide()
        }
    }

    private fun showUpdateProgress(percent: Int) {
        progressBar?.progress = percent
        transferHeading?.text = transferStage(watchUpdater.state.value)
        progressLabel?.text = "$percent% complete"
    }

    private fun transferStage(state: WatchUpdateState) = when {
        state.backingUp -> "Saving backup"
        state.progress == 100 -> "Verifying update"
        else -> "Sending update"
    }

    private fun watchApkExport(state: WatchUpdateState) {
        if (!state.bundled) {
            return
        }
        val first = !prefs.contains("watch")
        if (first) {
            add(body, title(this, "Install on your watch", 26, INK), 10)
            copy("Save the included watch app to this phone. You only need to install it manually once.")
        } else {
            copy("Save build ${state.bundledVersion} to this phone and send the file with a Wear OS sideloading app.")
        }
        if (state.saving) {
            busy("Saving watch APK…")
            return
        }
        action("Save watch APK · Build ${state.bundledVersion}", first) {
            try {
                saveWatchApk.launch("Pebble-Watch-${state.bundledVersion}.apk")
            } catch (_: android.content.ActivityNotFoundException) {
                report("No file picker available. Enable the Files app and try again.")
            }
        }
        if (state.saveNotice.isNotEmpty()) copy(state.saveNotice)
        if (first) {
            section("After saving")
            rows {
                join(this, PhoneUi.row(context, "1   Send the APK", "Use a Wear OS sideloading app on this phone to install the file on your paired watch.", null))
                join(this, PhoneUi.row(context, "2   Open $appName", "Start the app on your watch and keep it nearby.", null))
            }
        }
    }

    private fun sendUpdate() {
        if (settingsModel.state.value.unsent) {
            report("Finish saving watch settings before updating.")
            return
        }
        if (!watchUpdater.send()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("askedUpdateNotifications", false)
        ) {
            prefs.edit { putBoolean("askedUpdateNotifications", true) }
            updateNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun watchUpdate() {
        val state = watchUpdater.state.value
        if (!prefs.contains("watch")) {
            if (state.checking) busy("Checking the included watch app…")
            else if (state.bundled) watchApkExport(state)
            else copy("This phone build has no watch APK. Install the matching watch app separately.")
            action("Find my watch", !state.bundled) { navigate("Setup"); chooseWatch() }
            return
        }
        val installed = state.installed
        val card = panel(this, HERO, 22, 20)
        add(card, title(this, watchName, 15, LIME), 6)
        val heading = when {
            state.progress != null -> transferStage(state)
            state.awaitingApproval -> "Approve on watch"
            state.checking -> "Checking for updates"
            installed == null -> "Watch unavailable"
            installed <= 0 -> "Version unknown"
            state.interrupted -> "Transfer interrupted"
            state.canSend -> "Update available"
            !state.bundled -> "Watch version"
            installed > state.bundledVersion -> "Newer version installed"
            else -> "Up to date"
        }
        transferHeading = title(this, heading, 26, HERO_INK)
        add(card, transferHeading, 6)
        val build = when {
            installed == null || installed <= 0 -> if (state.bundled) "Included build ${state.bundledVersion}" else "No included APK"
            installed < state.bundledVersion -> "Installed $installed   →   Included ${state.bundledVersion}"
            else -> listOf(state.versionName, "Build $installed").filter { it.isNotBlank() }.joinToString(" · ")
        }
        add(card, text(this, build, 15, HERO_DETAIL), 0)
        add(body, card, 16)
        if (state.notice.isNotBlank() && (!state.awaitingApproval || state.options == null)) {
            report(state.notice)
        } else {
            message = ""
            status?.visibility = View.GONE
        }
        when {
            state.progress != null -> {
                progressLabel = title(this, "", 17, INK)
                progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
                add(body, progressLabel, 6)
                add(body, progressBar, 12)
                showUpdateProgress(state.progress)
                copy("Keep both devices nearby. You can use other apps while the update transfers.")
                action("Cancel transfer", false, watchUpdater::cancel)
                return
            }
            state.checking -> return
            state.awaitingApproval -> {
                copy("Open $appName on your watch to approve the installation. We’ll check the installed version automatically for up to two minutes.")
                action("Show on watch", true) { watchUpdater.refresh(review = true) }
            }
            installed == null -> Unit
            installed <= 0 -> copy("Install the latest watch APK manually once. Future updates can be sent here.")
            !state.bundled -> copy("This phone build doesn’t include a watch update.")
            installed >= state.bundledVersion -> Unit
            state.canSend -> {
                copy("Send the update from this phone, then approve installation on your watch. Open Pebble Full on the watch if the prompt doesn’t appear.")
                if (state.options?.getInt(BackupWire.SCHEMA) != BackupWire.VERSION) {
                    copy("The installed watch version can’t create a backup yet. Automatic backups start with the next update.")
                } else if (watchUpdater.backups.state.value.automatic) {
                    copy("A verified backup will be saved on this phone before the update is sent.")
                }
                action(if (state.interrupted) "Resume update" else "Update watch", true, ::sendUpdate)
            }
            else -> copy("This phone app doesn’t include a watch update. Install a version that includes the watch APK.")
        }
        action("Check again", !state.canSend && !state.awaitingApproval) { watchUpdater.refresh() }
        if (state.bundled) {
            if (manualInstall || (installed != null && installed <= 0)) watchApkExport(state)
            else row("Manual installation", "Save the watch APK to your phone") { manualInstall = true; render() }
        }
    }

    private fun launchMirroringSetup() {
        if (!foreground) return
        val node = prefs.getString("watch", null)
        if (!settingsModel.takeMirroringSetup(node) || node == null || page != "Notifications" ||
            watchUpdater.backups.state.value.restoring ||
            packageManager.getLaunchIntentForPackage(GalaxySetupActivity.WEARABLE) == null) return
        val options = watchOptions ?: return
        val mode = options.getString(AlertOptions.MODE)
        if (mode == AlertOptions.WEAR) {
            if (!GalaxySetupActivity.hasChanges(this, node)) return
        } else if (mode == AlertOptions.HYBRID && !options.getBoolean(AlertOptions.HYBRID_READY, false)) {
            report("Mirroring unchanged. Update Pebble on the watch and allow Hybrid messages first.")
            return
        } else if (!options.containsKey(AlertOptions.HYBRID_READY) && options.getString(AlertOptions.VIBRATION) == AlertOptions.WEAR) {
            report("Choose PebbleOS vibration before turning off mirroring. Wear OS vibration needs mirroring.")
            return
        } else if (!prefs.getBoolean("relay", false) || !options.getBoolean(WatchOptions.CONNECTION, true)) {
            report("Mirroring unchanged. Turn on Phone connection before setting up Pebble alerts.")
            return
        }
        startActivity(GalaxySetupActivity.setupIntent(this, options).putExtra(GalaxySetupActivity.ON_SWITCH, node))
    }

    private fun notifications() {
        val node = prefs.getString("watch", null)
        val options = watchOptions
        when {
            node == null -> {
                copy("Connect a watch to choose where notifications appear.")
                action("Find my watch", true) { navigate("Setup") }
            }
            watchUpdater.backups.state.value.restoring -> copy("Notification settings will refresh after the restore.")
            options == null -> settingsUnavailable()
            !options.containsKey(AlertOptions.MODE) -> {
                copy("Update Pebble Full on your watch to choose how PebbleOS handles notifications.")
                action("Watch update", true) { navigate("Update") }
            }
            else -> {
                fun ready(): Boolean {
                    if (node == prefs.getString("watch", null) && !watchUpdater.backups.state.value.restoring) return true
                    report("Check your selected watch and refresh settings.")
                    return false
                }
                NotificationScreen(body, options, ::openPebble) { key, write ->
                    if (ready()) editSetting(key, write)
                }.show(settingsModel.demoState.value) {
                    if (ready()) settingsModel.sendDemo(node)
                }
                return
            }
        }
        NotificationScreen.phoneSetup(body, node != null, ::openPebble)
    }

    private fun settingsUnavailable() {
        if (settingsModel.state.value.failed) {
            copy("Open $appName on $watchName and keep it nearby.")
        } else copy("Reading settings from $watchName…")
    }

    private fun watchSettings() {
        if (watchUpdater.backups.state.value.restoring) {
            copy("Restoring Pebble. Watch settings will refresh when it finishes.")
            return
        }
        val options = watchOptions
        if (!prefs.contains("watch")) {
            copy("Connect a watch first to change its display or battery settings.")
            action("Find my watch", true) { navigate("Setup") }
            return
        }
        if (options == null) {
            settingsUnavailable()
            return
        }
        when (page) {
            "Display" -> {
                appearanceSettings(options)
                alwaysOnSettings(options)
            }
            "Controls" -> controls(options)
            "Battery" -> battery(options)
            "Recovery" -> recovery()
        }
    }

    private fun modes(labels: List<String>, selected: Int, glyphs: List<Int> = emptyList(), pick: (Int) -> Unit) {
        val compact = resources.configuration.run { screenWidthDp / fontScale < 335 }
        val options = panel(this, SURFACE, 18, 5).apply {
            orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        labels.forEachIndexed { index, label ->
            val active = index == selected
            val tint = if (active) FOREST else MUTED
            val choice = title(this, label, 14, tint).apply {
                tag = "choice:$label"
                isSelected = active
                gravity = Gravity.CENTER
                minimumHeight = dp(context, 48)
                val pad = dp(context, 8)
                setPadding(pad, pad, pad, pad)
                background = tap(context, if (active) MINT else SURFACE, 14, 0)
                if (glyphs.isNotEmpty()) {
                    val glyph = context.getDrawable(glyphs[index])!!.mutate().apply { setTint(getColor(tint)) }
                    compoundDrawablePadding = dp(context, 6)
                    if (compact) setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, null, null, null)
                    else setCompoundDrawablesRelativeWithIntrinsicBounds(null, glyph, null, null)
                }
                isFocusable = true
                setOnClickListener { if (!active) pick(index) }
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = RadioButton::class.java.name
                        info.isCheckable = true
                        info.isChecked = active
                    }
                }
            }
            options.addView(choice, if (compact) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -1, 1f))
        }
        add(body, options, 12)
    }

    private fun controls(options: DataMap) {
        section("Input")
        if (options.containsKey(WatchOptions.TOUCH_ONLY)) {
            val touch = options.getBoolean(WatchOptions.TOUCH_ONLY, WatchOptions.DEFAULT_TOUCH_ONLY)
            modes(listOf("Virtual buttons", "Touch only"), if (touch) 1 else 0,
                listOf(R.drawable.ic_watch, R.drawable.ic_touch)) { choice ->
                editSetting(WatchOptions.TOUCH_ONLY) { putBoolean(WatchOptions.TOUCH_ONLY, choice == 1) }
            }
            if (!touch) {
                copy("Tap the bottom of the face to show buttons. Swipe up from the bottom for Wear OS apps.")
            } else {
                copy("Buttons and rotary scrolling are off. Hold the centre to open the Pebble menu.")
                if (options.containsKey(WatchOptions.GESTURE_UP)) {
                    section("Two-finger gestures")
                    rows {
                        gesturePicker(this, options, "Swipe up", WatchOptions.GESTURE_UP, WatchOptions.DEFAULT_GESTURE_UP)
                        gesturePicker(this, options, "Swipe down", WatchOptions.GESTURE_DOWN, WatchOptions.DEFAULT_GESTURE_DOWN)
                    }
                    val up = options.getString(WatchOptions.GESTURE_UP, WatchOptions.DEFAULT_GESTURE_UP)
                    val down = options.getString(WatchOptions.GESTURE_DOWN, WatchOptions.DEFAULT_GESTURE_DOWN)
                    if (up != "apps" && down != "apps") {
                        copy("Neither swipe opens the Wear OS launcher or its quick controls.")
                        action("Use swipe up for Wear OS apps") {
                            editSetting(WatchOptions.GESTURE_UP) { putString(WatchOptions.GESTURE_UP, "apps") }
                        }
                    } else copy("The launcher opens from any screen. Pebble shortcuts work on recognised watch faces.")
                } else {
                    copy("Swipe up with two fingers for Wear OS apps. Update your watch to customise both swipes.")
                }
            }
        } else row("Touch only", "Update your watch to use touch controls.") { navigate("Update") }
        launcherSettings(options)
    }

    private fun battery(options: DataMap) {
        section("Performance")
        val labels = listOf("Battery saver", "Balanced", "Smooth")
        val rates = listOf(10, 30, 36)
        val levels = arrayOf("saver", "balanced", "smooth")
        val index = levels.indexOf(options.getString(WatchOptions.DISPLAY, WatchOptions.DEFAULT_DISPLAY)).coerceAtLeast(0)
        modes(labels, index) { choice ->
            editSetting(WatchOptions.DISPLAY) { putString(WatchOptions.DISPLAY, levels[choice]) }
        }
        copy("Up to ${rates[index]} frames per second. Lower rates use less power.")
        if (options.containsKey(WatchOptions.ADAPTIVE_MOTION)) {
            val adaptiveMotion = options.getBoolean(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION)
            val detail = if (adaptiveMotion) {
                "Send fewer readings for gestures. Turn off if an app misses motion."
            } else {
                "Sending every motion reading for compatibility. Turn on to save battery."
            }
            add(body, toggle(this, "Adaptive motion", detail, adaptiveMotion) {
                editSetting(WatchOptions.ADAPTIVE_MOTION) {
                    putBoolean(WatchOptions.ADAPTIVE_MOTION, !adaptiveMotion)
                }
            }, 8)
        } else {
            row("Adaptive motion", "Update the watch app to use this battery setting.") { navigate("Update") }
        }
        section("When the screen is off")
        val keepRunning = options.getBoolean(WatchOptions.KEEP_RUNNING)
        add(body, toggle(this, "Keep all apps running", if (keepRunning) "Timers stay active and use more battery." else "Pebble returns to its watch face and sleeps when idle.", keepRunning) {
            editSetting(WatchOptions.KEEP_RUNNING) {
                putBoolean(WatchOptions.KEEP_RUNNING, !keepRunning)
            }
        }, 8)
        if (options.containsKey(WatchOptions.RUNNING_APPS)) {
            val selected = options.getStringArrayList(WatchOptions.RUNNING_APPS).orEmpty().sorted()
            val recent = options.getString(WatchOptions.ACTIVE_APP, "")
            val detail = when {
                selected.isEmpty() -> "None selected"
                else -> selected.joinToString()
            }
            if (keepRunning) {
                copy("Turn off Keep all apps running to choose individual apps.")
            } else {
                rows {
                    entry(R.drawable.ic_apps, "Keep selected apps running", detail) { chooseRunningApps(selected, recent) }
                    entry(R.drawable.ic_refresh, "Refresh last opened app", recent.ifBlank { "Open an app on your watch" }, settingsModel::refresh)
                }
            }
            section("Experimental")
            val adaptive = options.getBoolean(WatchOptions.ADAPTIVE_SLEEP)
            add(body, toggle(this, "Sleep sooner after phone activity",
                "Groups background watchface updates and sleeps sooner after replies and music updates. Turn off if sync becomes unreliable.", adaptive) {
                editSetting(WatchOptions.ADAPTIVE_SLEEP) {
                    putBoolean(WatchOptions.ADAPTIVE_SLEEP, !adaptive)
                }
            }, 8)
        }
        section("Usage")
        rows {
            entry(R.drawable.ic_activity, "Battery diagnostics", "Watch usage, tests & saved results") { navigate("Diagnostics") }
        }
    }

    private fun recovery() {
        section("Permissions")
        copy("Review sensors, notifications and alarms on $watchName.")
        action("Review on watch", true, ::reviewWatchPermissions)
        section("Recovery")
        rows {
            entry(R.drawable.ic_moon, "Pause Pebble session", "Open Pebble on the watch to resume.") {
                updateWatch("pause", "Session paused. Open Pebble on the watch to resume.")
            }
            entry(R.drawable.ic_apps, "Stop background app", "End the current Pebble background worker.") {
                updateWatch("stopWorker", "Background app stop requested.")
            }
            entry(R.drawable.ic_refresh, "Restart Pebble safely", "Return to Pebble’s home screen.") {
                confirmWatchAction("Restart Pebble safely?", "Pebble opens at its home screen. The last app and background worker won’t reopen.", "restart", "Restart requested.")
            }
        }
    }

    private fun chooseRunningApps(selected: List<String>, recent: String) {
        val names = (listOf(recent).filter { it.isNotBlank() } + selected).distinct()
        val choices = BooleanArray(names.size) { index -> names[index] in selected }
        val dialog = AlertDialog.Builder(this).setTitle("Keep selected apps running")
            .setNegativeButton("Cancel", null)
        if (names.isEmpty()) {
            dialog.setMessage("Open a Pebble app on your watch, then refresh watch settings here. The last app you opened will appear in this list.")
        } else {
            val labels = names.map { name ->
                if (name == recent) { "$name (last opened)" } else { name }
            }
            dialog.setMultiChoiceItems(labels.toTypedArray(), choices) { _, index, checked ->
                choices[index] = checked
            }.setPositiveButton("Save") { _, _ ->
                val allowed = names.filterIndexed { index, _ -> choices[index] }
                if (allowed.size <= WatchOptions.MAX_RUNNING_APPS) {
                    editSetting(WatchOptions.RUNNING_APPS) {
                        putStringArrayList(WatchOptions.RUNNING_APPS, ArrayList(allowed))
                    }
                } else {
                    report("Choose up to ${WatchOptions.MAX_RUNNING_APPS} apps.")
                }
            }
        }
        dialog.show()
    }

    private fun gesturePicker(group: LinearLayout, options: DataMap, label: String, key: String, default: String) {
        val actions = listOf("apps", "holdBack", "holdUp", "holdSelect", "holdDown", "menu", "none")
        val labels = arrayOf("Wear OS apps", "Hold Back · Quiet Time by default", "Hold Up", "Hold Select",
            "Hold Down", "Open Pebble menu", "Off")
        val selected = actions.indexOf(options.getString(key)).takeIf { it >= 0 } ?: actions.indexOf(default)
        join(group, PhoneUi.row(this, label, labels[selected]) {
            AlertDialog.Builder(this).setTitle(label)
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (selected != index) {
                        editSetting(key) { putString(key, actions[index]) }
                    }
                }.setNegativeButton("Cancel", null).show()
        })
    }

    private fun launcherSettings(options: DataMap) {
        if (!options.containsKey(WatchOptions.LAUNCHER_LAYOUT)) {
            return
        }
        section("Wear OS apps")
        val layouts = arrayOf(WatchOptions.LAUNCHER_GRID, WatchOptions.LAUNCHER_LIST)
        val selected = layouts.indexOf(options.getString(WatchOptions.LAUNCHER_LAYOUT, WatchOptions.DEFAULT_LAUNCHER_LAYOUT))
            .coerceAtLeast(0)
        modes(listOf("Grid", "List"), selected, listOf(R.drawable.ic_apps, R.drawable.ic_list)) { choice ->
            editSetting(WatchOptions.LAUNCHER_LAYOUT) { putString(WatchOptions.LAUNCHER_LAYOUT, layouts[choice]) }
        }
        if (layouts[selected] == WatchOptions.LAUNCHER_GRID && options.containsKey(WatchOptions.FREQUENT_APPS)) {
            val enabled = options.getBoolean(WatchOptions.FREQUENT_APPS, WatchOptions.DEFAULT_FREQUENT_APPS)
            add(body, toggle(this, "Show frequently used apps",
                "Suggest up to six apps based on what you open here.", enabled) {
                editSetting(WatchOptions.FREQUENT_APPS) {
                    putBoolean(WatchOptions.FREQUENT_APPS, !enabled)
                }
            }, 8)
        }
        copy("Touch and hold an app on your watch to pin or unpin it.")
    }

    private fun appearanceSettings(options: DataMap) {
        section("Watch face")
        if (!options.containsKey(WatchOptions.SCALING) || !options.containsKey(WatchOptions.COLOUR) ||
            !options.containsKey(WatchOptions.SPACING)) {
            row("Appearance", "Update your watch to adjust scaling, colour and grid lines.") { navigate("Update") }
            return
        }
        val face = options.getString(WatchOptions.ACTIVE_FACE).orEmpty()
        val profiles = options.getDataMap(WatchOptions.PROFILES)
        val profile = if (face.isNotBlank()) profiles?.getDataMap(face) else null
        val card = panel(this, SURFACE, 20, 18)
        val target = when {
            profile != null -> "Custom profile"
            face.isNotBlank() -> "Using watch default"
            else -> "Watch default"
        }
        add(card, title(this, target, 14, FOREST), 4)
        if (face.isNotBlank()) add(card, title(this, face, 24, INK), 4)
        add(card, text(this, DisplayStyle.read(profile ?: options).summary, 15, MUTED), 16)
        add(card, button(this, "Preview & edit appearance", FOREST, ON_PRIMARY, 0) {
            DisplayEditor.show(this, options)
        }, 0)
        add(body, card, 10)
        if (profiles == null) copy("Update the watch to save a style for each face.")
        else if (face.isBlank()) copy("Open a face on the watch and tap Refresh to edit its style.")
    }

    private fun saveAppearance(face: String, style: DisplayStyle?) {
        val latest = watchOptions ?: run {
            report("Refresh watch settings and try again.")
            return
        }
        val supportsGrid = DisplayStyle.supportsGrid(latest)
        if (style != null && (style.spacing > DisplayStyle.spacingLimit(latest) || style.customGrid && !supportsGrid)) {
            report("Update the watch to use these grid settings.")
            return
        }
        if (!latest.containsKey(WatchOptions.PROFILES) && face.isEmpty() && style != null && !supportsGrid) {
            editSetting(WatchOptions.SCALING) { putString(WatchOptions.SCALING, style.scaling) }
            editSetting(WatchOptions.COLOUR) { putString(WatchOptions.COLOUR, style.colour) }
            editSetting(WatchOptions.SPACING) { putInt(WatchOptions.SPACING, style.spacing) }
            return
        }
        editSetting(WatchOptions.APPEARANCE) {
            putString(WatchOptions.ACTIVE_FACE, face)
            if (style != null) {
                putDataMap(WatchOptions.APPEARANCE, DataMap().apply { style.writeTo(this, supportsGrid) })
            }
        }
    }

    private fun alwaysOnSettings(options: DataMap) {
        section("Always-on display")
        if (!options.containsKey(WatchOptions.AOD_MODE)) {
            copy("Update Pebble Full on your watch to change its always-on display.")
            return
        }
        val choices = arrayOf(WatchOptions.AOD_MINIMAL, WatchOptions.AOD_PEBBLE, WatchOptions.AOD_OFF)
        val mode = options.getString(WatchOptions.AOD_MODE, WatchOptions.DEFAULT_AOD_MODE)
        val selected = choices.indexOf(mode).coerceAtLeast(0)
        modes(listOf("Minimal clock", "Dimmed face", "Blank"), selected,
            listOf(R.drawable.ic_clock, R.drawable.ic_watch, R.drawable.ic_moon)) { choice ->
            editSetting(WatchOptions.AOD_MODE) { putString(WatchOptions.AOD_MODE, choices[choice]) }
        }
        if (mode != WatchOptions.AOD_OFF) copy("Turn on Always On Display in your watch’s system settings to see this when you lower your wrist.")
        if (choices[selected] == WatchOptions.AOD_MINIMAL) {
            if (options.containsKey(AmbientStyle.KEY)) {
                row("Customise clock", AmbientEditor.summary(options)) { AmbientEditor.show(this, options) }
                return
            }
            fun toggleDetail(label: String, key: String, defaultValue: Boolean) {
                val enabled = options.getBoolean(key, defaultValue)
                add(body, toggle(this, label, "", enabled) {
                    editSetting(key) { putBoolean(key, !enabled) }
                }, 8)
            }
            toggleDetail("Show date", WatchOptions.AOD_DATE, WatchOptions.DEFAULT_AOD_DATE)
            toggleDetail("Show watch battery percentage", WatchOptions.AOD_BATTERY, WatchOptions.DEFAULT_AOD_BATTERY)
        }
    }

    private fun reviewWatchPermissions() {
        updateWatch(WatchOptions.REVIEW_PERMISSIONS, "Request queued. Open $appName on $watchName to review access.")
    }

    private fun confirmWatchAction(title: String, detail: String, command: String, success: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> updateWatch(command, success) }.show()
    }

    private fun showSettingsNotice(settings: SettingsState) {
        val working = settings.saving || settings.refreshing
        settingsRefresh?.visibility = if (working) View.GONE else View.VISIBLE
        settingsProgress?.apply {
            contentDescription = if (settings.saving) "Saving changes to watch" else "Refreshing watch settings"
            visibility = if (working) View.VISIBLE else View.GONE
        }
        settingsNotice?.apply {
            visibility = if (settings.failed) View.VISIBLE else View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            text = if (settings.unsent) "Changes not saved · Tap to retry or discard" else "Watch unreachable · Tap to retry"
            setOnClickListener {
                when {
                    settings.failed && settings.unsent -> AlertDialog.Builder(this@MainActivity)
                        .setTitle("Changes not saved")
                        .setMessage("Keep the watch nearby and try again, or discard unsent changes and read settings from the watch.")
                        .setPositiveButton("Retry") { _, _ -> settingsModel.retry() }
                        .setNegativeButton("Discard") { _, _ -> settingsModel.discard() }
                        .setNeutralButton("Cancel", null).show()
                    else -> settingsModel.retry()
                }
            }
            isEnabled = !settings.saving && !settings.refreshing
        }
    }

    private fun cacheWatchOptions(node: String, result: DataMap, requestStarted: Long) {
        settingsModel.cache(node, result, requestStarted)
    }

    private fun editSetting(command: String, configure: DataMap.() -> Unit) {
        settingsModel.edit(command, DataMap().apply(configure))
    }

    private fun updateWatch(command: String, success: String) {
        val node = prefs.getString("watch", null) ?: run {
            report("Choose a watch first.")
            return
        }
        val origin = page
        runWatchTask {
            val started = android.os.SystemClock.elapsedRealtime()
            val result = watchRequest(node, command)
            if (node != prefs.getString("watch", null)) {
                return@runWatchTask
            }
            cacheWatchOptions(node, result, started)
            if (page == origin) {
                message = success
                render()
            }
        }
    }

    private fun runWatchTask(task: suspend () -> Unit) {
        if (updatingWatch) {
            report("A watch command is still running. Try again once it finishes.")
            return
        }
        updatingWatch = true
        if (page == "Setup") {
            message = ""
        } else {
            report("Contacting your watch…")
        }
        lifecycleScope.launch {
            try {
                withTimeout(15000) { task() }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                report("The watch didn’t respond. Open $appName on the watch and try again.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                report("Couldn’t reach the watch. Open $appName on the watch and check the Wear OS connection.")
            } finally {
                updatingWatch = false
                if (page == "Setup" && foreground) {
                    render()
                }
            }
        }
    }

    private fun setPhoneConnection(enabled: Boolean, repair: Boolean = false) {
        val node = prefs.getString("watch", null) ?: return
        if (updatingWatch || findingWatch) {
            return
        }
        if (!enabled) {
            if (!toggleBridge(false)) {
                return
            }
            render()
        }
        runWatchTask {
            val capabilities = Wearable.getCapabilityClient(this).getAllCapabilities(CapabilityClient.FILTER_REACHABLE).await()
            val configurable = capabilities[WatchOptions.CAPABILITY]?.nodes?.any { it.id == node } == true
            val legacy = capabilities["pebble_firmware"]?.nodes?.any { it.id == node } == true
            if (node != prefs.getString("watch", null)) {
                return@runWatchTask
            }
            if (configurable) {
                val reply = watchRequest(node, WatchOptions.CONNECTION) { putBoolean(WatchOptions.CONNECTION, enabled) }
                if (reply.containsKey(WatchOptions.CONNECTION) && reply.getBoolean(WatchOptions.CONNECTION) != enabled) {
                    report("The watch couldn’t change its connection. Open $appName on the watch and retry.")
                    return@runWatchTask
                }
            } else if (!legacy) {
                report(if (enabled) { "Open $appName on the selected watch, keep it nearby and retry." } else { "Phone connection is off. The watch is out of reach." })
                return@runWatchTask
            }
            if (node != prefs.getString("watch", null)) {
                return@runWatchTask
            }
            when {
                !enabled -> report("Phone connection turned off.")
                repair -> {
                    if (RelayService.retry(this)) {
                        report("Watch reached. Open Devices in Pebble and select the watch to reconnect.")
                    } else {
                        report("Couldn’t start the phone connection. Check the app’s permissions and retry.")
                    }
                }
                toggleBridge(true) -> message = ""
            }
            render()
        }
        if (page == "Setup") {
            render()
        }
    }
    private fun about() {
        val name = panel(this, SURFACE, 21, 18)
        name.gravity = Gravity.CENTER
        name.addView(ImageView(this).apply { setImageResource(R.drawable.brand_pixels) },
            LinearLayout.LayoutParams(dp(this, 54), dp(this, 54)))
        Ui.gap(name, 10)
        name.addView(title(this, appName, 25, INK).apply { gravity = Gravity.CENTER })
        name.addView(text(this, "${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}", 14, MUTED).apply { gravity = Gravity.CENTER })
        add(body, name, 12)
        section("Using PebbleOS")
        rows {
            entry(R.drawable.ic_touch, "Buttons & gestures", "Hold the centre of the face to open the Pebble menu.") {
                navigate(if (prefs.contains("watch")) "Controls" else "Setup")
            }
            entry(R.drawable.ic_apps, "Apps & watch faces", "Choose apps for your Pebble model. Phone features need the official Pebble app.", ::openPebble)
            if (prefs.getBoolean("pebbleAdded", false)) {
                entry(R.drawable.ic_watch, "Rename in Pebble", "Open Devices and choose Rename in the watch menu.", ::openPebble)
            }
        }
        section("Project")
        rows {
            entry(R.drawable.ic_external, "Pebble Wear by sidevesh", "$appName is an unofficial fullscreen build.") {
                openLink("https://github.com/sidevesh/pebble-wear")
            }
        }
    }

    private fun toggleBridge(value: Boolean): Boolean {
        if (value && com.google.android.gms.common.GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) != com.google.android.gms.common.ConnectionResult.SUCCESS) {
            report("Check that your watch is paired and Google Play services is up to date."); return false
        }
        return try {
            RelayService.enable(this, value)
            report(if (value) "Phone connection turned on." else "Phone connection turned off.")
            true
        } catch (error: IllegalStateException) {
            report("The phone connection could not start. Keep Pebble Full open and try again.")
            false
        } catch (error: SecurityException) {
            report("The phone connection could not start. Check app permissions and try again.")
            false
        }
    }
    private fun chooseWatch() {
        if (findingWatch || updatingWatch || (page == "Setup" && pairing.state.value.busy)) {
            return
        }
        findingWatch = true
        val origin = page
        if (page == "Setup") {
            message = ""
            render()
        } else {
            report("Looking for your watch…")
        }
        lifecycleScope.launch {
            try {
                val nodes = withTimeout(8000) {
                    val capabilities = Wearable.getCapabilityClient(this@MainActivity)
                        .getAllCapabilities(CapabilityClient.FILTER_REACHABLE).await()
                    (capabilities[WatchOptions.CAPABILITY]?.nodes.orEmpty() + capabilities["pebble_firmware"]?.nodes.orEmpty())
                        .distinctBy { it.id }.sortedBy { it.displayName }
                }
                if (page != origin) return@launch
                when (nodes.size) {
                    0 -> report("No watch found. Open $appName on the watch and check that it’s paired with this phone.")
                    1 -> selectWatch(nodes.first())
                    else -> {
                        report("Choose the watch you want to use.")
                        AlertDialog.Builder(this@MainActivity).setTitle("Choose your watch")
                            .setItems(nodes.map { it.displayName }.toTypedArray()) { _, index -> selectWatch(nodes[index]) }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                if (page == origin) report("The watch didn’t respond. Keep it nearby and try again.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (page == origin) report("Couldn’t search for your watch. Check Wear OS pairing and Google Play services.")
            } finally {
                findingWatch = false
                if (page == "Setup" && foreground) {
                    render()
                }
            }
        }
    }
    private fun selectWatch(node: Node, confirmed: Boolean = false) {
        val previous = prefs.getString("watch", null)
        if (previous != node.id) {
            if (watchUpdater.backups.state.value.busy || watchUpdater.state.value.progress != null || watchUpdater.state.value.awaitingApproval) {
                report("Finish the current backup or watch transfer before changing watches.")
                return
            }
            if (previous != null && !confirmed) {
                val unsaved = if (settingsModel.state.value.unsent) " Unsent settings will be discarded." else ""
                AlertDialog.Builder(this).setTitle("Switch to ${node.displayName}?")
                    .setMessage("This disconnects $watchName and resets the Pebble link on this phone.$unsaved")
                    .setNegativeButton("Keep current watch", null)
                    .setPositiveButton("Switch watch") { _, _ -> selectWatch(node, confirmed = true) }.show()
                return
            }
            if (prefs.getBoolean("relay", false) && !toggleBridge(false)) {
                return
            }
            pairing.reset()
            directRegistrationNode = null
            prefs.edit().remove("pebbleAdded").remove("pebbleConfirmed").remove("linked")
                .remove("relayStatus").remove("lastError").apply()
        }
        prefs.edit().putString("watch", node.id).putString("watchName", node.displayName).apply()
        settingsModel.select(node.id)
        watchUpdater.select(node.id)
        navigate(if (page == "Update") { "Update" } else { "Setup" })
    }

    private fun finishRegistration() {
        if (prefs.contains("watch") && prefs.getBoolean("relay", false)) {
            prefs.edit().putBoolean("pebbleAdded", true).apply()
        }
        pairing.reset()
        navigate("Setup")
    }

    private fun pebbleInstalled() = packageManager.getLaunchIntentForPackage(pebblePackage) != null

    private fun pebbleStopped(): Boolean = try {
        val info = packageManager.getApplicationInfo(pebblePackage, 0)
        info.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun openPebble() {
        val launch = packageManager.getLaunchIntentForPackage(pebblePackage)
        if (launch == null) {
            openLink("https://repebble.com/app")
        } else {
            launchApp(launch)
        }
    }

    private fun launchApp(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            report("The app is unavailable. Check that it’s installed and enabled.")
        } catch (_: SecurityException) {
            report("Android couldn’t open the app. Try opening it from your home screen.")
        }
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: android.content.ActivityNotFoundException) {
            report("Open this address in a browser: $url")
        }
    }

    private fun directSetupIntent(): Intent? {
        // The optional WearSetupActivity in the patched Pebble client always targets port 12344.
        if (Wire.PORT != 12344) {
            return null
        }
        val intent = Intent().setClassName(pebblePackage, "$pebblePackage.debug.WearSetupActivity")
        val activity = packageManager.resolveActivity(intent, 0)?.activityInfo ?: return null
        return intent.takeIf { activity.enabled && activity.exported }
    }

    private fun openDirectSetup(intent: Intent) {
        if (!RelayService.isListening()) {
            report("Wait for the phone connection to start or tap Repair connection.")
            return
        }
        directRegistrationNode = prefs.getString("watch", null) ?: return
        try {
            setup.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            directRegistrationNode = null
            report("Pebble’s setup screen is unavailable. Try Shizuku instead.")
        } catch (_: SecurityException) {
            directRegistrationNode = null
            report("Pebble blocked direct setup. Try Shizuku instead.")
        }
    }

    private fun hasPebbleReceiver(): Boolean = try {
        val receiver = packageManager.getReceiverInfo(PebbleRegistrationService.RECEIVER, 0)
        receiver.applicationInfo.enabled && receiver.enabled && receiver.exported
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun grantHealth() {
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) { report("Install or update Health Connect, then grant access here."); return }
        try { permissions.launch(HealthSync.permissions) }
        catch (error: android.content.ActivityNotFoundException) { report("Health Connect permission screen unavailable. Install or update Health Connect.") }
        catch (error: SecurityException) { report("Health access is unavailable. Check Health Connect permissions.") }
    }
    private fun chooseSource(automatic: Boolean = false) {
        lifecycleScope.launch {
            try {
                val sources = HealthSync.sources(this@MainActivity).toTypedArray()
                when {
                    sources.isEmpty() -> report("No supported records found. Allow a health app such as Samsung Health to share data with Health Connect.")
                    automatic && sources.size == 1 -> selectHealthSource(sources.single())
                    else -> AlertDialog.Builder(this@MainActivity)
                        .setTitle(if (sources.size == 1) "Health data source" else "Choose one app to avoid duplicates")
                        .setItems(sources.map(::providerName).toTypedArray()) { _, index ->
                            lifecycleScope.launch {
                                try { selectHealthSource(sources[index]) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { report("Couldn’t change the health data source. Try again.") }
                            }
                        }.setNegativeButton("Cancel", null).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) { report("Health Connect unavailable. Install or update it, then grant access.") }
        }
    }
    private suspend fun selectHealthSource(source: String) {
        if (source != HealthSync.selectedSource(this)) {
            HealthSync.clear(this)
            prefs.edit().putString("source", source).apply()
        }
        render()
        sync()
    }
    private fun providerName(packageName: String): String = when (packageName) {
        "com.sec.android.app.shealth" -> "Samsung Health"
        "com.google.android.apps.fitness" -> "Google Fit"
        "com.fitbit.FitbitMobile" -> "Fitbit"
        else -> try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            packageName
        }
    }
    private fun backgroundHealth() {
        try {
            val features = HealthConnectClient.getOrCreate(this).features
            if (features.getFeatureStatus(androidx.health.connect.client.HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) == androidx.health.connect.client.HealthConnectFeatures.FEATURE_STATUS_AVAILABLE)
                backgroundPermission.launch(setOf("android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"))
            else report("Background health reads unavailable. You can still sync manually.")
        } catch (error: Exception) { report("Health Connect unavailable. Install or update it to enable background sync.") }
    }
    private fun sync() {
        if (syncJob?.isActive == true) return
        report("Preparing health history…")
        syncJob = lifecycleScope.launch {
            try { report(HealthSync.sync(this@MainActivity, true)); HealthSync.schedule(this@MainActivity) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { report("Sync unavailable. ${error.message}") }
        }
    }
}
