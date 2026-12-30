package org.pebbleos.phone

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.DataMap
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
    val history: DiagnosticHistory = DiagnosticHistory(),
    val usage: UsageState = UsageState()
)

internal class BatteryDiagnostics(private val application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("bridge", 0)
    private val saved = application.getSharedPreferences("diagnosticHistoryV1", 0)
    private val current = MutableStateFlow(DiagnosticState())
    val state = current.asStateFlow()
    private var owner: String? = null
    private var job: Job? = null
    private var usageJob: Job? = null

    fun select(node: String?) {
        if (owner != node) {
            cancel()
            usageJob?.cancel()
            owner = node
            val encoded = node?.let { saved.getString(it, null) }.orEmpty()
            current.value = DiagnosticState(history = DiagnosticHistory.decode(encoded))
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
                    UsageState(error = "Install the included watch update to see everyday battery use.")
                } else {
                    UsageState(report = UsageReport(totals, reply.getInt(WatchOptions.WATCH_VERSION_CODE)))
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
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0, motionPhase = null)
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
                current.value = DiagnosticState(seconds = seconds, history = history, usage = current.value.usage)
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
