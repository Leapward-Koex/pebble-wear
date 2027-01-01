package org.pebbleos.phone

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.DataMap
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.DiagnosticWire.*
import org.pebbleos.bridge.UsageTotals
import org.pebbleos.bridge.WatchOptions

internal enum class TestStage { IDLE, STARTING, RECORDING, FINISHING }

internal data class UsageState(
    val report: UsageReport? = null,
    val phoneWakeSupported: Boolean? = null,
    val loading: Boolean = false,
    val error: String = ""
)

internal data class DiagnosticState(
    val stage: TestStage = TestStage.IDLE,
    val seconds: Int = 10,
    val remaining: Int = 0,
    val error: String = "",
    val updateRequired: Boolean = false,
    val motionUpdateRequired: Boolean = false,
    val motionPhase: Int? = null,
    val phoneWakeId: String? = null,
    val phoneWakeReport: String? = null,
    val history: DiagnosticHistory = DiagnosticHistory(),
    val usage: UsageState = UsageState()
)

internal class BatteryDiagnostics(private val application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("bridge", 0)
    private val saved = application.getSharedPreferences("diagnosticHistoryV1", 0)
    private val wakes = application.getSharedPreferences("phoneWakeTestsV1", 0)
    private val current = MutableStateFlow(DiagnosticState())
    val state = current.asStateFlow()
    private var owner: String? = null
    private var job: Job? = null
    private var usageJob: Job? = null

    fun select(node: String?) {
        if (owner != node) {
            job?.cancel()
            usageJob?.cancel()
            owner = node
            val encoded = node?.let { saved.getString(it, null) }.orEmpty()
            current.value = DiagnosticState(history = DiagnosticHistory.decode(encoded),
                phoneWakeId = node?.let { wakes.getString("id:$it", null) },
                phoneWakeReport = node?.let { wakes.getString("report:$it", null) })
        }
        if (current.value.phoneWakeId != null) {
            if (current.value.stage == TestStage.IDLE) startPhoneWake()
            return
        }
        refreshUsage()
    }

    fun refreshUsage(reset: Boolean = false) {
        val node = owner ?: return
        val state = current.value
        if (state.stage != TestStage.IDLE || state.usage.loading) {
            return
        }
        current.value = state.copy(usage = UsageState(loading = true))
        usageJob = viewModelScope.launch {
            val usage = try {
                val command = if (reset) { UsageTotals.RESET } else { "read" }
                val reply = request(node, command) { putBoolean(UsageTotals.PAYLOAD, true) }
                val totals = reply.getLongArray(UsageTotals.PAYLOAD)
                if (totals == null) {
                    UsageState(error = "Install the included watch update to see everyday battery use.", phoneWakeSupported = false)
                } else {
                    UsageState(report = UsageReport(totals, reply.getInt(WatchOptions.WATCH_VERSION_CODE)),
                        phoneWakeSupported = reply.supportsPhoneWakes())
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                val message = if (reset) {
                    "Couldn’t confirm the reset. Refresh to check the counters."
                } else {
                    "Couldn’t read watch usage. Check the connection and refresh."
                }
                UsageState(error = message)
            }
            currentCoroutineContext().ensureActive()
            current.value = current.value.copy(usage = usage)
        }
    }

    fun duration(seconds: Int) {
        if (current.value.stage == TestStage.IDLE && seconds in durations) {
            current.value = current.value.copy(seconds = seconds)
        }
    }

    fun showTest(index: Int, compare: Boolean) {
        val state = current.value
        val history = state.history
        if (state.stage != TestStage.IDLE || index !in history.records.indices) {
            return
        }
        current.value = state.copy(history = if (compare && index != history.selected) {
            history.copy(reference = index)
        } else {
            history.copy(selected = index, reference = null)
        })
    }

    fun clearHistory() {
        val node = owner ?: return
        if (current.value.stage == TestStage.IDLE) {
            saved.edit().remove(node).apply()
            current.value = current.value.copy(history = DiagnosticHistory())
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        val node = owner
        val id = current.value.phoneWakeId
        if (node != null && id != null && wakes.getString("id:$node", null) == id) {
            wakes.edit().remove("id:$node").remove("started:$node").apply()
            viewModelScope.launch {
                runCatching {
                    withTimeout(3_000L) {
                        application.watchRequest(node, PHONE_WAKE_CANCEL) { putString(TEST_ID, id) }
                    }
                }
            }
        }
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0, motionPhase = null,
            phoneWakeId = null, error = "")
    }

    private fun DataMap.supportsPhoneWakes() = getInt(SCHEMA, 0) == VERSION && getBoolean(PHONE_WAKE_TEST, false)

    fun startPhoneWake() {
        val node = owner ?: return
        val state = current.value
        if (state.stage != TestStage.IDLE) return
        val id = state.phoneWakeId ?: UUID.randomUUID().toString()
        current.value = state.copy(stage = TestStage.STARTING, phoneWakeId = id, error = "",
            updateRequired = false, motionUpdateRequired = false)
        job = viewModelScope.launch {
            try {
                val starting = state.phoneWakeId == null
                if (starting) {
                    usageJob?.join()
                    val supported = current.value.usage.phoneWakeSupported ?: request(node, "read").supportsPhoneWakes()
                    if (!supported) {
                        current.value = current.value.copy(phoneWakeId = null)
                        fail("Install the included watch update to test phone wakes.", updateRequired = true)
                        return@launch
                    }
                    // Recover by ID even if the phone exits before the start reply arrives.
                    wakes.edit().putString("id:$node", id).putLong("started:$node", System.currentTimeMillis()).apply()
                }
                suspend fun send(command: String): DataMap {
                    val reply = request(node, command) { putString(TEST_ID, id) }
                    require(reply.supportsPhoneWakes() && reply.getString(TEST_ID) == id)
                    return reply
                }
                var reply = send(if (starting) PHONE_WAKE_START else PHONE_WAKE_STATUS)
                if (!reply.containsKey(TEST_ERROR) && !reply.containsKey(PHONE_WAKE_REPORT)) {
                    val remaining = reply.getLong(REMAINING_MS, -1L)
                    require(remaining in 1L..PHONE_WAKE_MS.toLong())
                    // Only the phone countdown changes until the watch's window has elapsed.
                    countdown(remaining, null)
                    current.value = current.value.copy(stage = TestStage.FINISHING)
                    // Allow for a small difference between the phone and watch clocks.
                    delay(500L)
                    reply = send(PHONE_WAKE_STATUS)
                }
                finishPhoneWake(node, reply)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                if (wakes.getString("id:$node", null) == id) {
                    fail("Couldn’t retrieve the test. Bring the watch nearby and retry.")
                } else {
                    current.value = current.value.copy(phoneWakeId = null)
                    fail("Couldn’t reach the watch. Check the Wear OS connection and try again.")
                }
            }
        }
    }

    private fun finishPhoneWake(node: String, reply: DataMap) {
        val change = wakes.edit().remove("id:$node").remove("started:$node")
        val error = reply.getString(TEST_ERROR)
        var dated = current.value.phoneWakeReport
        if (error == null) {
            val report = requireNotNull(reply.getString(PHONE_WAKE_REPORT))
            require(report.isNotBlank())
            val start = Date(wakes.getLong("started:$node", System.currentTimeMillis()))
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(start)
            dated = "Started $date\n$report"
            change.putString("report:$node", dated)
        }
        change.apply()
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0,
            phoneWakeId = null, phoneWakeReport = dated, error = error.orEmpty())
    }

    fun clearPhoneWakeReport() {
        val node = owner ?: return
        wakes.edit().remove("report:$node").apply()
        current.value = current.value.copy(phoneWakeReport = null)
    }

    fun start() = startTest(motion = false)

    fun startMotion() = startTest(motion = true)

    private fun startTest(motion: Boolean) {
        val node = owner ?: return
        if (current.value.stage != TestStage.IDLE) {
            return
        }
        val seconds = current.value.seconds
        current.value = current.value.copy(stage = TestStage.STARTING, error = "", updateRequired = false,
            motionUpdateRequired = false, motionPhase = if (motion) { PHASE_NORMAL } else { null })
        job = viewModelScope.launch {
            try {
                val options = request(node, "read")
                if (options.getInt(SCHEMA, 0) != VERSION) {
                    fail("Install the included watch update to run diagnostics.", updateRequired = true)
                    return@launch
                }
                if (motion && !options.getBoolean(MOTION_TEST, false)) {
                    fail("Install the included watch update to run the motion test.", motionUpdateRequired = true)
                    return@launch
                }
                val report = if (motion) {
                    withTimeout(80_000L) { motionComparison(node) }
                } else {
                    timedTest(node, seconds)
                } ?: return@launch
                currentCoroutineContext().ensureActive()
                val record = SavedDiagnostic(System.currentTimeMillis(), BuildConfig.VERSION_CODE, report)
                val history = current.value.history.save(record)
                saved.edit().putString(node, history.encode()).apply()
                current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0, motionPhase = null, history = history)
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                fail("The watch didn’t reply in time. Keep it nearby and try again.")
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                fail("The watch request was interrupted. Check the connection and try again.")
            } catch (_: IllegalArgumentException) {
                currentCoroutineContext().ensureActive()
                fail("The readings changed unexpectedly. Start a fresh test with the watch awake.")
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                fail("Couldn’t read your watch. Check the Wear OS connection and try again.")
            }
        }
    }

    private suspend fun timedTest(node: String, seconds: Int): DiagnosticReport? {
        val start = reading(request(node, BEGIN))
        if (start == null || !start.active) {
            fail("Open the companion on your watch, wait for the Pebble face and try again while it’s awake.")
            return null
        }
        countdown(seconds * 1000L, null)
        current.value = current.value.copy(stage = TestStage.FINISHING, remaining = 0)
        val end = reading(request(node, END))
        if (end == null || end.session != start.session) {
            fail("The emulator stopped or restarted. Open the watch app and start a new test.")
            return null
        }
        return DiagnosticReport.between(start, end)
    }

    private suspend fun countdown(remaining: Long, phase: Int?) {
        val started = SystemClock.elapsedRealtime()
        val deadline = started + remaining
        val nextPoll = if (phase == null) { deadline } else { minOf(deadline, started + 4_000L) }
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val left = (deadline - now).coerceAtLeast(0L)
            current.value = current.value.copy(stage = TestStage.RECORDING,
                remaining = ((left + 999L) / 1000L).toInt(), motionPhase = phase)
            if (now >= nextPoll) {
                return
            }
            delay(minOf(1_000L, nextPoll - now))
        }
    }

    private suspend fun motionComparison(node: String): DiagnosticReport? {
        val id = UUID.randomUUID().toString()
        var finished = false
        try {
            var command = MOTION_START
            while (true) {
                val reply = request(node, command) { putString(TEST_ID, id) }
                require(reply.getInt(SCHEMA, 0) == VERSION && reply.getString(TEST_ID) == id)
                reply.getString(TEST_ERROR)?.let { message ->
                    finished = true
                    fail(message)
                    return null
                }
                reply.getDataMapArrayList(READINGS)?.let { snapshots ->
                    finished = true
                    require(snapshots.size == 6)
                    return MotionReport.create(snapshots.chunked(2).mapIndexed { phase, pair ->
                        require(pair.all { it.getInt(PHASE, -1) == phase })
                        requireNotNull(reading(pair.first())) to requireNotNull(reading(pair.last()))
                    })
                }
                val phase = reply.getInt(PHASE, -1)
                val remaining = reply.getLong(REMAINING_MS, -1L)
                require(phase in PHASE_NORMAL..PHASE_OFF && remaining in 0L..PHASE_MS.toLong())
                countdown(remaining, phase)
                if (current.value.remaining == 0) {
                    if (phase == PHASE_OFF) {
                        current.value = current.value.copy(stage = TestStage.FINISHING)
                    }
                    delay(500L)
                }
                command = MOTION_STATUS
            }
        } finally {
            if (!finished) {
                // Target the original watch even if the user has just selected another one.
                withContext(NonCancellable) {
                    runCatching {
                        withTimeout(3_000L) {
                            application.watchRequest(node, MOTION_CANCEL) { putString(TEST_ID, id) }
                        }
                    }
                }
            }
        }
    }

    private fun fail(message: String, updateRequired: Boolean = false, motionUpdateRequired: Boolean = false) {
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0, error = message,
            motionPhase = null, updateRequired = updateRequired, motionUpdateRequired = motionUpdateRequired)
    }

    private suspend fun request(node: String, command: String, configure: DataMap.() -> Unit = {}): DataMap = withTimeout(12_000L) {
        require(prefs.getString("watch", null) == node)
        val reply = application.watchRequest(node, command, configure)
        require(prefs.getString("watch", null) == node)
        reply
    }

    private fun reading(reply: DataMap): DiagnosticReading? {
        require(reply.getInt(SCHEMA, 0) == VERSION)
        if (!reply.containsKey(SESSION)) {
            return null
        }
        return DiagnosticReading(
            session = reply.getLong(SESSION),
            build = reply.getInt(WatchOptions.WATCH_VERSION_CODE),
            active = reply.getBoolean(ACTIVE),
            counters = counterKeys.filter { reply.containsKey(it) }.associateWith { reply.getLong(it, -1L) },
            battery = reply.getInt(BATTERY, -1).takeIf { it in 0..100 },
            charging = reply.getBoolean(CHARGING),
            thermal = reply.getInt(THERMAL, -1),
            saver = reply.getBoolean(SAVER),
            continuous = reply.getBoolean(CONTINUOUS),
            renderMode = reply.getString(WatchOptions.DISPLAY, "Unknown"),
            ambientMode = reply.getString(WatchOptions.AOD_MODE, "Unknown"),
            adaptiveMotion = if (reply.containsKey(WatchOptions.ADAPTIVE_MOTION)) {
                reply.getBoolean(WatchOptions.ADAPTIVE_MOTION)
            } else {
                null
            }
        )
    }

    companion object {
        val durations = listOf(10, 30, 60)
        private val counterKeys = listOf(ELAPSED_MS, RUNNING_MS, PARKS, CPU_MS, FLUSHES,
            GUEST_RUN_MS, GUEST_IDLE_MS, GUEST_TOTAL_MS, GUEST_SAMPLE_MS, GENERATED,
            DELIVERED, DRAWN, HOST_PACKETS, GUEST_PACKETS, HOST_BYTES, GUEST_BYTES, MOTION,
            APP_CPU_MS, SERVICE_CPU_MS, SENSOR_SAMPLES, ACCEL_PERIOD_US, GESTURES, PEEK_REQUESTS)
    }
}
