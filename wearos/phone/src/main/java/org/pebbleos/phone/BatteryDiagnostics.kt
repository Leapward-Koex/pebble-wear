package org.pebbleos.phone

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.DataMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0)
    }

    fun start() {
        val node = owner ?: return
        if (current.value.stage != TestStage.IDLE) {
            return
        }
        val seconds = current.value.seconds
        current.value = current.value.copy(stage = TestStage.STARTING, error = "", updateRequired = false)
        job = viewModelScope.launch {
            try {
                val options = request(node, "read")
                if (options.getInt(SCHEMA, 0) != VERSION) {
                    current.value = current.value.copy(stage = TestStage.IDLE, updateRequired = true,
                        error = "Install the included watch update to run diagnostics.")
                    return@launch
                }
                val start = snapshot(node, BEGIN)
                if (start == null || !start.active) {
                    fail("Open the companion on your watch, wait for the Pebble face and try again while it’s awake.")
                    return@launch
                }
                val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
                while (true) {
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0) {
                        break
                    }
                    current.value = current.value.copy(stage = TestStage.RECORDING,
                        remaining = ((left + 999L) / 1000L).toInt())
                    delay(minOf(1000L, left))
                }
                current.value = current.value.copy(stage = TestStage.FINISHING, remaining = 0)
                val end = snapshot(node, END)
                if (end == null || end.session != start.session) {
                    fail("The emulator stopped or restarted. Open the watch app and start a new test.")
                    return@launch
                }
                val record = SavedDiagnostic(System.currentTimeMillis(), BuildConfig.VERSION_CODE, DiagnosticReport.between(start, end))
                val history = current.value.history.save(record)
                saved.edit().putString(node, history.encode()).apply()
                current.value = DiagnosticState(seconds = seconds, history = history, usage = current.value.usage)
            } catch (_: TimeoutCancellationException) {
                fail("The watch didn’t reply in time. Keep it nearby and try again.")
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                fail("The watch request was interrupted. Check the connection and try again.")
            } catch (_: IllegalArgumentException) {
                fail("The readings changed unexpectedly. Start a fresh test with the watch awake.")
            } catch (_: Exception) {
                fail("Couldn’t read your watch. Check the Wear OS connection and try again.")
            }
        }
    }

    private fun fail(message: String) {
        current.value = current.value.copy(stage = TestStage.IDLE, remaining = 0, error = message)
    }

    private suspend fun request(node: String, command: String, configure: DataMap.() -> Unit = {}): DataMap = withTimeout(12_000L) {
        require(prefs.getString("watch", null) == node)
        val reply = application.watchRequest(node, command, configure)
        require(prefs.getString("watch", null) == node)
        reply
    }

    private suspend fun snapshot(node: String, command: String): DiagnosticReading? {
        val reply = request(node, command)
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
            ambientMode = reply.getString(WatchOptions.AOD_MODE, "Unknown")
        )
    }

    companion object {
        val durations = listOf(10, 30, 60)
        private val counterKeys = listOf(ELAPSED_MS, RUNNING_MS, PARKS, CPU_MS, FLUSHES,
            GUEST_RUN_MS, GUEST_IDLE_MS, GUEST_TOTAL_MS, GUEST_SAMPLE_MS, GENERATED,
            DELIVERED, DRAWN, HOST_PACKETS, GUEST_PACKETS, HOST_BYTES, GUEST_BYTES, MOTION)
    }
}
