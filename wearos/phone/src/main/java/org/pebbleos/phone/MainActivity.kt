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
import androidx.core.view.doOnLayout
import androidx.fragment.app.FragmentActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.wearable.*
import kotlinx.coroutines.Job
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

class MainActivity : FragmentActivity() {
    private lateinit var body: LinearLayout
    private lateinit var root: LinearLayout
    private var status: TextView? = null
    private var connection: TextView? = null
    private var message = ""
    private var page = "Overview"
    private var notificationsParent = "Settings"
    private val watchSettingsPage get() = page == "Watch" || page == "Notifications"
    private var findingWatch = false
    private var updatingWatch = false
    private val settingsModel by lazy { ViewModelProvider(this)[WatchSettingsModel::class.java] }
    private val watchOptions get() = settingsModel.state.value.options
    private var settingsNotice: TextView? = null
    private val watchUpdater by lazy { ViewModelProvider(this)[WatchUpdater::class.java] }
    private lateinit var backupScreen: BackupScreen
    private var updateObserver: Job? = null
    private var updateBanner: TextView? = null
    private var dashboardTitle: TextView? = null
    private var dashboardDetail: TextView? = null
    private var renderedPage = ""
    private var scrollPosition = 0
    private val diagnostics by lazy { ViewModelProvider(this)[BatteryDiagnostics::class.java] }
    private var diagnosticObserver: Job? = null
    private var countdown: TextView? = null
    private var progressLabel: TextView? = null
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
            granted.isEmpty() -> report("Health access is off. You can grant it whenever you’re ready.")
            HealthSync.selectedSource(this) != null -> sync()
            else -> chooseSource(automatic = true)
        }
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
            } else if (page == "Overview") {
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

    override fun onResume() {
        super.onResume()
        foreground = true
        prefs.registerOnSharedPreferenceChangeListener(bridgeChanges)
        RelayService.restoreIfEnabled(this)
        observeUpdate()
        when (page) {
            "Diagnostics" -> observeDiagnostics()
            "Setup" -> observePairing()
            "Computer" -> {
                if (isLinked()) {
                    navigate("Setup")
                } else {
                    render()
                }
            }
            "Overview" -> render()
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
        outState.putString("page", page)
        outState.putString("notificationsParent", notificationsParent)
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
        page = (state?.getString("page") ?: intent.getStringExtra("page"))
            ?.takeUnless { it == "Apps" } ?: "Overview"
        notificationsParent = state?.getString("notificationsParent") ?: "Settings"
        if (page == "Shizuku") {
            page = "Setup"
        }
        directRegistrationNode = state?.getString("directNode")
        renderedPage = page
        scrollPosition = state?.getInt("scrollPosition") ?: 0
        message = state?.getString("message") ?: message
        root = Ui.column(this).apply { setBackgroundColor(getColor(PAPER)) }
        setContentView(root)
        Ui.insets(this, root)
        render()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (page) {
                    "Overview" -> finish()
                    "Computer" -> navigate("Setup")
                    "Notifications" -> navigate(notificationsParent)
                    "About", "Watch", "Update", "Diagnostics", "Backups" -> navigate("Settings")
                    else -> navigate("Overview")
                }
            }
        })
        lifecycleScope.launch {
            var previous = settingsModel.state.value.options
            settingsModel.state.collect { settings ->
                if (watchSettingsPage) {
                    if (previous != settings.options) {
                        render()
                    } else {
                        showSettingsNotice(settings)
                    }
                }
                previous = settings.options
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
        if (watchSettingsPage) {
            settingsModel.refresh()
        }
    }
    private fun render() {
        if (renderedPage != page) {
            renderedPage = page
            scrollPosition = 0
        }
        root.removeAllViews()
        updateBanner = null
        dashboardTitle = null
        dashboardDetail = null
        status = null
        connection = null
        progressLabel = null
        progressBar = null
        countdown = null
        val back = when (page) {
            "Computer" -> "Setup"
            "Setup" -> "Overview"
            "Notifications" -> notificationsParent
            "Watch", "About", "Update", "Diagnostics", "Backups" -> "Settings"
            else -> null
        }
        root.addView(topBar(back))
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
                setOnScrollChangeListener { _, _, vertical, _, _ -> scrollPosition = vertical }
            }
        }
        body = Ui.column(this).apply { setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 24)) }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val heading = when (page) {
            "Health" -> "Health history"
            "Settings" -> "Settings"
            "About" -> "About Pebble Full"
            "Setup" -> "Set up your watch"
            "Computer" -> "Set up with a computer"
            "Watch" -> "Watch behavior"
            "Notifications" -> "Notifications"
            "Update" -> "Watch update"
            "Backups" -> "Backup & restore"
            "Diagnostics" -> "Battery diagnostics"
            else -> null
        }
        if (heading != null) add(body, title(this, heading, 33, INK), 10)
        status = text(this, message, 14, INK).apply {
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = surface(context, MINT, 14, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        }
        add(body, status, 10)
        when (page) {
            "Setup" -> setupSteps()
            "Computer" -> computerSetup()
            "Health" -> health()
            "Settings" -> settings()
            "Backups" -> backupScreen.show(body)
            "Watch" -> watchSettings()
            "Notifications" -> notifications()
            "Update" -> watchUpdate()
            "Diagnostics" -> batteryDiagnostics()
            "About" -> about()
            else -> overview()
        }
        if (back != null) return
        root.addView(View(this).apply { setBackgroundColor(getColor(LINE)) }, LinearLayout.LayoutParams(-1, dp(this, 1)))
        val nav = LinearLayout(this).apply { setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 2)) }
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

    private fun topBar(back: String?) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(context, 20), dp(context, 5), dp(context, 20), dp(context, 5))
        minimumHeight = dp(context, 54)
        if (back == null) {
            addView(ImageView(context).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(context, 36), dp(context, 36)))
        } else {
            addView(icon(context, R.drawable.arrow_back, FOREST).apply {
                val inset = dp(context, 10)
                setPadding(inset, inset, inset, inset)
                background = tap(context, PAPER, 14, 0)
                contentDescription = "Back"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                setOnClickListener { navigate(back) }
            }, LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)))
        }
        addView(title(context, appName, 18, INK), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(context, 10) })
    }

    private fun action(label: String, primary: Boolean = false, fn: () -> Unit) {
        add(body, button(this, label, if (primary) FOREST else SURFACE, if (primary) ON_PRIMARY else FOREST, if (primary) 0 else LINE, fn), 10)
    }
    private fun row(name: String, detail: String = "", fn: (() -> Unit)? = null) {
        add(body, PhoneUi.row(this, name, detail, fn?.let { Runnable { it() } }), 8)
    }
    private fun section(label: String) {
        Ui.gap(body, 12)
        add(body, title(this, label, 17, INK), 8)
    }
    private fun copy(value: String) { add(body, text(this, value, 16, MUTED), 16) }
    private fun navigate(next: String) {
        if (page == "Diagnostics" && next != page) {
            stopObservingDiagnostics()
            diagnostics.cancel()
        }
        if (page == "Setup" && next != page) {
            stopObservingPairing()
            pairing.reset()
        }
        if (next == "Notifications") notificationsParent = if (page == "Watch") "Watch" else "Settings"
        page = next
        message = ""
        if (next == "Diagnostics" && foreground) {
            observeDiagnostics()
            return
        }
        if (next == "Setup" && foreground) {
            observePairing()
        }
        if ((next == "Update" || next == "Overview") && foreground) {
            observeUpdate()
        }
        render()
        if (watchSettingsPage) {
            settingsModel.refresh()
        }
    }
    private fun isLinked() = prefs.getBoolean("relay", false) && RelayService.isLinked()
    private fun connectionStatus() = if (prefs.getBoolean("relay", false))
        prefs.getString("relayStatus", "Getting your phone ready…") ?: "Getting your phone ready…"
        else "Phone connection is off"
    private fun overview() {
        val linked = isLinked()
        val hasWatch = prefs.contains("watch")
        val watchName = prefs.getString("watchName", null).orEmpty()
        val hero = panel(this, HERO, 28, 19)
        val summary = when {
            linked -> "Pebble app connected"
            hasWatch && prefs.getBoolean("pebbleConfirmed", false) -> "Pebble app disconnected"
            hasWatch && prefs.getBoolean("pebbleAdded", false) -> "Waiting for Pebble"
            else -> "Phone setup"
        }
        hero.addView(title(this, summary, 13, LIME))

        val banner = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val bannerText = Ui.column(this)
        add(bannerText, title(this, watchName.ifBlank { "Your watch" }, 34, HERO_INK), 4)
        connection = text(this, when {
            linked -> "Manage your Pebble from this phone."
            hasWatch -> connectionStatus()
            else -> "Connect for apps, notifications and health history."
        }, 15, HERO_DETAIL)
        bannerText.addView(connection)
        banner.addView(bannerText, LinearLayout.LayoutParams(0, -2, 1f))
        banner.addView(ImageView(this).apply {
            setImageResource(R.drawable.watch_hero)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(this, 96), dp(this, 110)).apply { marginStart = dp(this@MainActivity, 8) })
        add(hero, banner, 12)
        val label = if (linked) "Open Pebble app" else if (hasWatch) "Continue setup" else "Set up my watch"
        hero.addView(button(this, label, LIME, ON_LIME, 0) { if (linked) openPebble() else navigate("Setup") })
        add(body, hero, 12)

        if (hasWatch) {
            val card = panel(this, SURFACE, 19, 16).apply {
                background = tap(context, SURFACE, 19, LINE)
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                setOnClickListener { navigate("Update") }
            }
            val labels = Ui.column(this)
            dashboardTitle = title(this, "", 16, INK)
            dashboardDetail = text(this, "", 14, MUTED)
            add(labels, dashboardTitle, 3)
            add(labels, dashboardDetail, 0)
            card.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(icon(this, R.drawable.arrow_next, FOREST),
                LinearLayout.LayoutParams(dp(this, 18), dp(this, 18)).apply { marginStart = dp(this@MainActivity, 8) })
            add(body, card, 8)
            showDashboard(watchUpdater.state.value)
        }
        row("Health history", "Bring in activity and sleep from Health Connect.") { navigate("Health") }
        if (!linked) {
            row("Use without a phone", "Open Pebble Full on your watch to use PebbleOS on its own.")
        }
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
                    if (progress.canConnect && hasPebbleReceiver()) {
                        row("Retry with Shizuku", "Send another request if the watch is missing from Devices.") {
                            message = ""
                            pairing.reset(registeringAgain = true)
                            pairing.connect()
                        }
                        row("Use a computer", "Copy the setup command for this phone.") { navigate("Computer") }
                    } else {
                        row("Add watch again", "Use Shizuku or a computer if the entry is missing.") {
                            message = ""
                            pairing.reset(registeringAgain = true)
                        }
                    }
                }
            }
            PairingStep.CONNECTED -> {
                setupCard(3, "Connected to $watchName", "The watch has responded to Pebble. You can stop Shizuku now.")
                action("Open Pebble", true, ::openPebble)
                action("Done") { navigate("Overview") }
            }
        }
        section("Connection details")
        val locked = progress.busy || updatingWatch || findingWatch
        row(watchName, if (locked) { "Selected watch" } else { "Change watch" }, if (locked) { null } else { ::chooseWatch })
        if (plan.enabled) {
            connectionPanel()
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
        val feature = panel(this, MINT, 23, 18)
        add(feature, title(this, "Step $number of 3", 13, FOREST), 7)
        add(feature, title(this, heading, 23, INK), 5)
        feature.addView(text(this, detail, 15, MUTED))
        add(body, feature, 16)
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
        setupCard(3, "Add your watch to Pebble", detail)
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
        copy("With USB debugging enabled, connect this phone to a computer running ADB. Copy and run the command below, then open Devices in Pebble.")
        val command = PebbleRegistrationService.computerCommand()
        add(body, text(this, command, 14, INK).apply { setTextIsSelectable(true) }, 16)
        action("Copy setup command", true) {
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("Pebble setup", command))
            report("Setup command copied.")
        }
        action("I’ve run the command", false, ::finishRegistration)
        connectionPanel()
    }

    private fun health() {
        val available = HealthConnectClient.getSdkStatus(this) == HealthConnectClient.SDK_AVAILABLE
        val source = HealthSync.selectedSource(this)
        copy("Show the steps, sleep, and workouts your health app has already recorded.")
        if (!available) {
            row("Health Connect is needed", "Install or update Health Connect to import history.")
            action("Get Health Connect", true) { openLink("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata") }
        } else if (source == null) {
            copy("Choose one source when several apps have recorded the same activity.")
            action("Set up health history", true, ::grantHealth)
        } else {
            row("Health data source", providerName(source)) { chooseSource() }
            action("Sync history now", true, ::sync)
            row("Manage health access", "Choose which measurements Pebble can read.", ::grantHealth)
        }
        if (available && source != null) {
            section("Sync settings")
            row("Allow background sync", "Import history without opening the phone app.", ::backgroundHealth)
        }
        section("Permissions & privacy")
        if (prefs.contains("watch")) {
            row("On-watch measurements", "Review activity and heart-rate permissions on the watch.", ::reviewWatchPermissions)
        }
        row("How health data is used", "See what the app reads and where it goes.") {
            startActivity(Intent(this, HealthRationaleActivity::class.java))
        }
        row("Pebble’s Health Connect export", "If you use this virtual watch only, keep export off in the official Pebble app.", ::openPebble)
        if (prefs.contains("watch")) {
            row("Clear watch health cache", "Remove measurements stored by Pebble Full on this watch.") {
                confirmWatchAction("Clear watch health cache?", "This clears measurements stored by Pebble Full on the watch. Your health provider keeps its original records.", "clearHealth", "Watch health cache cleared.")
            }
        }
        if (source != null) {
            row("Clear imported history", "Remove the history shared from this phone.") {
                AlertDialog.Builder(this).setTitle("Clear imported history?")
                    .setMessage("Your health provider keeps its original records.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Clear") { _, _ ->
                        lifecycleScope.launch {
                            try { HealthSync.clear(this@MainActivity); report("Imported history cleared.") }
                            catch (error: Exception) { report(error.message) }
                        }
                    }.show()
            }
        }
    }
    private fun settings() {
        val watchName = prefs.getString("watchName", null)
        row(if (watchName == null) "Set up a watch" else "Selected watch", watchName ?: "Connect your Wear OS watch to this phone.") {
            if (watchName == null) navigate("Setup") else chooseWatch()
        }
        if (prefs.contains("watch")) {
            val relay = prefs.getBoolean("relay", false)
            add(body, toggle(this, "Phone connection", if (relay) "On" else "Off", relay) { setPhoneConnection(!relay) }, 8)
        }
        notificationsRow()
        row("Watch behavior", "Touch controls, app launcher, display appearance and background activity.") { navigate("Watch") }
        row("Watch update", "Check the installed version and send an update from this phone.") { navigate("Update") }
        row("Backup & restore", "Save Pebble data locally, export to Drive or restore a backup.") {
            if (prefs.contains("watch")) {
                navigate("Backups")
            } else {
                navigate("Setup")
            }
        }
        row("Battery diagnostics", "Review battery use, compare motion settings or run a timed test.") { navigate("Diagnostics") }
        section("Help")
        if (watchName != null) {
            row("Pebble connection setup", "Check or repair the link to the official Pebble app.") { navigate("Setup") }
        }
        if (prefs.getBoolean("pebbleAdded", false)) {
            row("Name in Pebble", "In Devices, use Rename in the watch’s menu.", ::openPebble)
        }
        row("About Pebble Full", "Version and compatibility.") { navigate("About") }
    }
    private fun observeDiagnostics() {
        stopObservingDiagnostics()
        diagnostics.select(prefs.getString("watch", null))
        diagnosticObserver = lifecycleScope.launch {
            diagnostics.state.collect { state ->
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
        if (state.stage != TestStage.IDLE) {
            val motion = state.motionPhase != null
            body.keepScreenOn = true
            when (state.stage) {
                TestStage.STARTING -> busy(if (motion) { "Starting motion test on $watchName…" } else { "Reading initial counters on $watchName…" })
                TestStage.FINISHING -> busy("Collecting the final readings…")
                TestStage.RECORDING -> {
                    val hero = panel(this, HERO, 26, 19)
                    add(hero, title(this, watchName, 15, LIME), 8)
                    if (motion) {
                        progressLabel = title(this, "", 19, HERO_INK).apply {
                            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        }
                        add(hero, progressLabel, 6)
                    }
                    countdown = title(this, "", if (motion) { 26 } else { 34 }, HERO_INK)
                    add(hero, countdown, 12)
                    progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = if (motion) { 3 * DiagnosticWire.PHASE_MS / 1000 } else { state.seconds }
                        progressTintList = android.content.res.ColorStateList.valueOf(getColor(LIME))
                    }
                    add(hero, progressBar, 2)
                    add(body, hero, 14)
                    showRemainingTime(state)
                }
                TestStage.IDLE -> Unit
            }
            if (motion) {
                copy("Keep your wrist raised and leave the face untouched. Motion input returns automatically when the test ends or you cancel.")
            } else {
                copy("Keep the watch awake and use it normally. The test won’t change the watch’s screen timeout.")
            }
            action("Cancel test") { diagnostics.cancel() }
            return
        }
        if (state.error.isNotEmpty()) {
            report(state.error)
            if (state.updateRequired || state.motionUpdateRequired) {
                action("Watch update", true) { navigate("Update") }
            }
        }
        val history = state.history.primary?.let { DiagnosticHistoryView(body, state.history, diagnostics) }
        history?.summary()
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
        PassiveUsageView(body, diagnostics).show(state.usage)
        section("Single timed test")
        if (history == null) {
            copy("Test a still watchface or scroll through menus to measure emulator activity.")
        }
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
        if (history == null) {
            copy("This measures CPU work and emulator activity. Battery percentage changes too slowly to estimate runtime from a short test.")
            return
        }
        history.details()
        copy("QEMU measures Android CPU time. PebbleOS measures time running or waiting inside the emulator. Repeated or skipped refreshes can produce fewer visible frames.")
    }

    private fun showDashboard(state: WatchUpdateState) {
        dashboardTitle?.text = state.summary
        dashboardDetail?.text = when {
            state.checking && state.installed == null -> "Reading the watch build and emulator status."
            state.options == null -> "Check the Wear OS connection and installed version."
            state.runtime.isNotBlank() -> "Wear OS connected · Emulator ${state.runtime.lowercase()}"
            else -> "Wear OS connected · Emulator status unavailable"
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
        progressLabel?.text = if (watchUpdater.state.value.backingUp) {
            "Backing up watch · $percent%"
        } else if (percent == 100) {
            "Sent 100% · Waiting for the watch to verify the update…"
        } else {
            "Sending update · $percent%"
        }
    }

    private fun watchApkExport(state: WatchUpdateState) {
        if (!state.bundled) {
            return
        }
        section("Manual installation")
        copy("For the first install, save watch build ${state.bundledVersion} to your phone and send it with a Wear OS sideloading app. Future updates can be sent here.")
        if (state.saving) {
            busy("Saving watch APK…")
            return
        }
        action("Save included watch APK") {
            try {
                saveWatchApk.launch("Pebble-Watch-${state.bundledVersion}.apk")
            } catch (_: android.content.ActivityNotFoundException) {
                report("No file picker available. Enable the Files app and try again.")
            }
        }
        if (state.saveNotice.isNotEmpty()) {
            copy(state.saveNotice)
        }
    }

    private fun watchUpdate() {
        val state = watchUpdater.state.value
        if (!prefs.contains("watch")) {
            copy("Select a watch to check for updates. The Pebble phone connection can stay off.")
            action("Find my watch", true, ::chooseWatch)
            watchApkExport(state)
            return
        }
        val watchName = prefs.getString("watchName", null).orEmpty().ifBlank { "Your watch" }
        val installed = state.installed
        val version = when {
            installed == null -> "Version unavailable"
            installed <= 0 -> "Version unknown"
            state.versionName.isBlank() -> "Build $installed"
            else -> "${state.versionName} (build $installed)"
        }
        row(watchName, version)
        if (state.bundled) {
            row("Included watch app", "Build ${state.bundledVersion}")
        }
        if (state.notice.isNotBlank()) {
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
                copy("Keep both devices nearby. You can use other pages in the app while this transfers. If interrupted, tap Update watch to resume.")
                action("Cancel transfer", false, watchUpdater::cancel)
                return
            }
            state.checking -> {
                copy("Checking your watch…")
                watchApkExport(state)
                return
            }
            installed == null -> copy("The watch needs to be connected to this phone through Wear OS.")
            installed <= 0 -> copy("This watch app predates phone updates. Sideload the latest Pebble Full watch APK once, then refresh here. Future updates can be sent from this phone.")
            !state.bundled -> copy("This phone app doesn’t include a watch update.")
            installed == state.bundledVersion -> copy("Your watch is up to date. It confirmed the installed version.")
            installed > state.bundledVersion -> copy("Your watch already has a newer version of Pebble Full.")
            state.awaitingApproval -> {
                section("Waiting for approval")
                copy("Open Pebble Full on your watch and approve the installation. Once it finishes, refresh to confirm the installed version.")
                action("Show on watch", true) { watchUpdater.refresh(review = true) }
            }
            state.canSend -> {
                copy("Send the update from this phone, then approve installation on your watch. Open Pebble Full on the watch if the prompt doesn’t appear.")
                if (state.options?.getInt(BackupWire.SCHEMA) != BackupWire.VERSION) {
                    copy("The installed watch version can’t create a backup yet. Automatic backups start with the next update.")
                } else if (watchUpdater.backups.state.value.automatic) {
                    copy("A verified backup will be saved on this phone before the update is sent.")
                }
                action("Update watch", true) {
                    if (settingsModel.state.value.unsent) {
                        report("Finish saving watch settings before updating.")
                    } else {
                        watchUpdater.send()
                    }
                }
            }
            else -> copy("This phone app doesn’t include a watch update. Install a version that includes the watch APK.")
        }
        action("Refresh") { watchUpdater.refresh() }
        watchApkExport(state)
    }

    private fun notificationsRow() {
        row("Notifications", "PebbleOS alerts, wrist raise, vibration and Wear OS mirroring.") { navigate("Notifications") }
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
            options == null -> copy("Your notification settings will appear once the watch connects.")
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
            }
        }
        section("Phone setup")
        if (packageManager.getLaunchIntentForPackage(GalaxySetupActivity.WEARABLE) != null) {
            row("Galaxy Watch7 mirroring", "Check or change app switches in Galaxy Wearable with Shizuku.") {
                startActivity(Intent(this, GalaxySetupActivity::class.java))
            }
        }
        row("Pebble app", "Manage which apps forward alerts to PebbleOS.", ::openPebble)
        val companions = listOf(
            "Galaxy Wearable" to "com.samsung.android.app.watchmanager",
            "Google Pixel Watch" to "com.google.android.apps.wear.companion"
        )
        for ((name, app) in companions) {
            val launch = packageManager.getLaunchIntentForPackage(app) ?: continue
            row(name, "Open Notifications to manage app mirroring.") { launchApp(launch) }
        }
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
            copy("Your watch settings will appear here once connected.")
            return
        }
        notificationsRow()
        section("Input")
        if (options.containsKey(WatchOptions.TOUCH_ONLY)) {
            val touchOnly = options.getBoolean(WatchOptions.TOUCH_ONLY, WatchOptions.DEFAULT_TOUCH_ONLY)
            add(body, toggle(this, "Touch only", "Send taps and swipes across the whole face to Pebble. Disable virtual buttons and rotary scrolling.", touchOnly) {
                editSetting(WatchOptions.TOUCH_ONLY) {
                    putBoolean(WatchOptions.TOUCH_ONLY, !touchOnly)
                }
            }, 8)
            if (touchOnly) {
                copy("Briefly hold the centre of the face to open the Pebble menu. You’ll feel a tick if touch vibration is enabled. Turn Touch only off for older apps that need buttons.")
                if (options.containsKey(WatchOptions.GESTURE_UP)) {
                    gesturePicker(options, "Two-finger swipe up", WatchOptions.GESTURE_UP, WatchOptions.DEFAULT_GESTURE_UP)
                    gesturePicker(options, "Two-finger swipe down", WatchOptions.GESTURE_DOWN, WatchOptions.DEFAULT_GESTURE_DOWN)
                    copy("Pebble shortcuts work on a recognised watch face. Hold Back uses your Pebble Quick Launch setting, usually Quiet Time. Choose Wear OS apps for access to the launcher and quick controls from any screen.")
                } else {
                    copy("Swipe up with two fingers for Wear OS apps. Update your watch to customise both swipes.")
                }
            }
        } else {
            copy("Update Pebble Full on the watch to enable Touch only.")
        }
        launcherSettings(options)
        appearanceSettings(options)
        section("Battery & performance")
        val labels = arrayOf("Battery saver · up to 10 fps", "Balanced · up to 30 fps", "Smooth · up to 36 fps")
        val modes = arrayOf("saver", "balanced", "smooth")
        val index = modes.indexOf(options.getString(WatchOptions.DISPLAY, WatchOptions.DEFAULT_DISPLAY)).coerceAtLeast(0)
        row("Display smoothness", labels[index]) {
            AlertDialog.Builder(this).setTitle("Display smoothness")
                .setSingleChoiceItems(labels, index) { dialog, checked ->
                    dialog.dismiss()
                    editSetting(WatchOptions.DISPLAY) {
                        putString(WatchOptions.DISPLAY, modes[checked])
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        if (options.containsKey(WatchOptions.ADAPTIVE_MOTION)) {
            val adaptiveMotion = options.getBoolean(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION)
            val detail = if (adaptiveMotion) {
                "Send fewer motion readings when apps only need gestures. Turn off if an app or watchface misses movement."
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
        val keepRunning = options.getBoolean(WatchOptions.KEEP_RUNNING)
        add(body, toggle(this, "Keep apps running with screen off", if (keepRunning) "Timers stay active and use more battery." else "Pebble returns to its watch face and sleeps when idle.", keepRunning) {
            editSetting(WatchOptions.KEEP_RUNNING) {
                putBoolean(WatchOptions.KEEP_RUNNING, !keepRunning)
            }
        }, 8)
        if (options.containsKey(WatchOptions.RUNNING_APPS)) {
            val selected = options.getStringArrayList(WatchOptions.RUNNING_APPS).orEmpty().sorted()
            val recent = options.getString(WatchOptions.ACTIVE_APP, "")
            val detail = when {
                keepRunning -> "All apps currently stay awake. Switch off the option above to use this list."
                selected.isEmpty() -> "No exceptions. Open an app on Pebble and refresh settings to add it."
                else -> selected.joinToString()
            }
            row("Keep selected apps running", detail) { chooseRunningApps(selected, recent) }
            val adaptive = options.getBoolean(WatchOptions.ADAPTIVE_SLEEP)
            add(body, toggle(this, "Sleep sooner after phone activity",
                "Experimental. Shortens the wait after messages while Pebble is awake. Turn off if sync becomes unreliable.", adaptive) {
                editSetting(WatchOptions.ADAPTIVE_SLEEP) {
                    putBoolean(WatchOptions.ADAPTIVE_SLEEP, !adaptive)
                }
            }, 8)
        }
        alwaysOnSettings(options)
        section("Session & recovery")
        row("Pause Pebble session", "Resume by opening Pebble on the watch.") { updateWatch("pause", "Session paused. Open Pebble on the watch to resume.") }
        row("Stop background app", "End the current Pebble background worker.") { updateWatch("stopWorker", "Background app stop requested.") }
        row("Restart Pebble safely", "Return to Pebble’s home screen.") {
            confirmWatchAction("Restart Pebble safely?", "Pebble opens at its home screen. The last app and background worker won’t reopen.", "restart", "Restart requested.")
        }
        row("Watch permissions", "Review sensor, notification, and alarm access on the watch.", ::reviewWatchPermissions)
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

    private fun gesturePicker(options: DataMap, label: String, key: String, default: String) {
        val actions = listOf("apps", "holdBack", "holdUp", "holdSelect", "holdDown", "menu", "none")
        val labels = arrayOf("Wear OS apps", "Hold Back · Quiet Time by default", "Hold Up", "Hold Select",
            "Hold Down", "Open Pebble menu", "Off")
        val selected = actions.indexOf(options.getString(key)).takeIf { it >= 0 } ?: actions.indexOf(default)
        row(label, labels[selected]) {
            AlertDialog.Builder(this).setTitle(label)
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (selected != index) {
                        editSetting(key) { putString(key, actions[index]) }
                    }
                }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun launcherSettings(options: DataMap) {
        if (!options.containsKey(WatchOptions.LAUNCHER_LAYOUT)) {
            return
        }
        section("Wear OS apps")
        val layouts = arrayOf(WatchOptions.LAUNCHER_GRID, WatchOptions.LAUNCHER_LIST)
        val labels = arrayOf("Grid · 3 icons across", "Classic list")
        val selected = layouts.indexOf(options.getString(WatchOptions.LAUNCHER_LAYOUT, WatchOptions.DEFAULT_LAUNCHER_LAYOUT))
            .coerceAtLeast(0)
        row("App launcher", labels[selected]) {
            AlertDialog.Builder(this).setTitle("App launcher")
                .setSingleChoiceItems(labels, selected) { dialog, index ->
                    dialog.dismiss()
                    if (index != selected) {
                        editSetting(WatchOptions.LAUNCHER_LAYOUT) {
                            putString(WatchOptions.LAUNCHER_LAYOUT, layouts[index])
                        }
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        if (layouts[selected] == WatchOptions.LAUNCHER_GRID && options.containsKey(WatchOptions.FREQUENT_APPS)) {
            val enabled = options.getBoolean(WatchOptions.FREQUENT_APPS, WatchOptions.DEFAULT_FREQUENT_APPS)
            add(body, toggle(this, "Show frequently used apps",
                "Show up to six apps you often open from this launcher. Your watch learns from those launches without needing usage access.", enabled) {
                editSetting(WatchOptions.FREQUENT_APPS) {
                    putBoolean(WatchOptions.FREQUENT_APPS, !enabled)
                }
            }, 8)
        }
        copy("Touch and hold an app on your watch to pin or unpin it.")
    }

    private fun appearanceSettings(options: DataMap) {
        section("Display appearance")
        if (!options.containsKey(WatchOptions.SCALING) || !options.containsKey(WatchOptions.COLOUR) ||
            !options.containsKey(WatchOptions.SPACING)) {
            copy("Update Pebble Full on your watch to adjust scaling, colour and grid lines.")
            return
        }
        row("Preview & presets", "Default · " + DisplayStyle.read(options).summary) {
            DisplayEditor.show(this, options)
        }
        val profiles = options.getDataMap(WatchOptions.PROFILES)
        if (profiles != null) {
            val name = options.getString(WatchOptions.ACTIVE_FACE).orEmpty()
            val detail = when {
                name.isBlank() -> "Open a face on the watch, then tap Refresh above."
                profiles.containsKey(name) -> "Last seen · $name uses a custom profile."
                else -> "Last seen · $name uses the default style."
            }
            copy("$detail Choose Apply to in the editor to set a style for one face.")
        } else {
            copy("Update your watch to create a different profile for each watch face.")
        }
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
        copy("To use Minimal or Pebble, turn on Always On Display in your watch’s system settings.")
        val modes = arrayOf(WatchOptions.AOD_MINIMAL, WatchOptions.AOD_PEBBLE, WatchOptions.AOD_OFF)
        val labels = arrayOf("Minimal · Simple clock (default)", "Pebble · Dimmed watch face", "Off · Blank screen")
        val mode = options.getString(WatchOptions.AOD_MODE, WatchOptions.DEFAULT_AOD_MODE)
        val selected = modes.indexOf(mode).coerceAtLeast(0)
        row("Display mode", labels[selected]) {
            AlertDialog.Builder(this).setTitle("Always-on display")
                .setSingleChoiceItems(labels, selected) { dialog, checked ->
                    dialog.dismiss()
                    if (checked != selected) {
                        editSetting(WatchOptions.AOD_MODE) {
                            putString(WatchOptions.AOD_MODE, modes[checked])
                        }
                    }
                }.setNegativeButton("Cancel", null).show()
        }
        if (modes[selected] == WatchOptions.AOD_MINIMAL) {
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
        updateWatch(WatchOptions.REVIEW_PERMISSIONS, "Open Pebble on the watch to review access.")
    }

    private fun confirmWatchAction(title: String, detail: String, command: String, success: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> updateWatch(command, success) }.show()
    }

    private fun showSettingsNotice(settings: SettingsState) {
        settingsNotice?.apply {
            text = when {
                settings.failed && settings.unsent -> "Changes not saved · Tap to retry or discard"
                settings.failed -> "Watch unreachable · Tap to retry"
                settings.saving -> "Saving changes to watch…"
                settings.refreshing -> "Refreshing watch settings…"
                else -> "Synced with watch · Refresh"
            }
            setOnClickListener {
                when {
                    settings.failed && settings.unsent -> AlertDialog.Builder(this@MainActivity)
                        .setTitle("Changes not saved")
                        .setMessage("Keep the watch nearby and try again, or discard unsent changes and read settings from the watch.")
                        .setPositiveButton("Retry") { _, _ -> settingsModel.retry() }
                        .setNegativeButton("Discard") { _, _ -> settingsModel.discard() }
                        .setNeutralButton("Cancel", null).show()
                    settings.failed -> settingsModel.retry()
                    else -> settingsModel.refresh()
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
        row("Version", BuildConfig.VERSION_NAME)
        row("Project", "Unofficial fullscreen build of Pebble Wear by sidevesh. Source project: github.com/sidevesh/pebble-wear")
        row("Using your watchface", "Briefly hold the centre of the face for the Pebble menu. Hold Back for your Pebble shortcut. Tap the bottom to toggle controls and swipe up from there for Wear OS apps. With Touch only, swipe up with two fingers instead.")
        row("App compatibility", "Choose apps that support your Pebble watch model. Apps with settings or a phone component need the official Pebble app.")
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
    private fun selectWatch(node: Node) {
        val previous = prefs.getString("watch", null)
        if (previous != node.id) {
            if (watchUpdater.backups.state.value.busy || watchUpdater.state.value.progress != null) {
                report("Finish the current backup or watch transfer before changing watches.")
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
                permissions.launch(setOf("android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"))
            else report("Background health reads unavailable. You can still sync manually.")
        } catch (error: Exception) { report("Health Connect unavailable. Install or update it to enable background sync.") }
    }
    private fun sync() {
        report("Syncing measured health history…")
        lifecycleScope.launch {
            try { report(HealthSync.sync(this@MainActivity, true)); HealthSync.schedule(this@MainActivity) }
            catch (error: Exception) { report("Sync unavailable. ${error.message}") }
        }
    }
}
