package org.pebbleos.phone

import java.util.Locale
import kotlin.math.abs
import org.pebbleos.bridge.DiagnosticWire.*

internal data class DiagnosticReading(
    val session: Long,
    val build: Int,
    val active: Boolean,
    val counters: Map<String, Long>,
    val battery: Int?,
    val charging: Boolean,
    val thermal: Int,
    val saver: Boolean,
    val continuous: Boolean,
    val renderMode: String,
    val ambientMode: String,
    val adaptiveMotion: Boolean? = null
) {
    val motionSetting: String get() = when (adaptiveMotion) {
        true -> "On"
        false -> "Off · compatibility"
        null -> "Unavailable"
    }
}

internal class DiagnosticInterval(val start: DiagnosticReading, val end: DiagnosticReading) {
    fun delta(key: String): Long? {
        val before = start.counters[key] ?: return null
        val after = end.counters[key] ?: return null
        return if (before >= 0 && after >= before) { after - before } else { null }
    }

    fun count(key: String) = requireNotNull(delta(key))

    val elapsed = count(ELAPSED_MS)
    val running = count(RUNNING_MS)
    val parks = count(PARKS)
    val paused = parks > 0 || !end.active || elapsed - running > 100

    init {
        require(start.session > 0 && start.session == end.session && start.build == end.build)
        require(start.active)
        require(elapsed in 1_000L..300_000L && running <= elapsed + 50)
    }

    private val total = delta(GUEST_TOTAL_MS)
    private val guestRun = delta(GUEST_RUN_MS)
    private val guestIdle = delta(GUEST_IDLE_MS)
    private val guestWindow = delta(GUEST_SAMPLE_MS)
    // Guest analytics periodically resets these counters, even in a single session.
    val guestValid = total != null && total > 0 && guestRun != null && guestIdle != null &&
        guestWindow != null && guestWindow > 0 && abs(guestWindow - running) <= 1_000 &&
        abs(total - guestWindow) <= 300 && abs(guestRun + guestIdle - total) <= 3 &&
        guestRun <= total && guestIdle <= total

    fun guestPercent(key: String): String {
        if (!guestValid || total == null) {
            return "Unavailable"
        }
        return DiagnosticReport.percent(count(key), total)
    }
}

internal data class DiagnosticReport(
    val cpu: String,
    val interval: String,
    val note: String,
    val sections: Map<String, List<Pair<String, String>>>
) {
    fun asText(phoneBuild: Int): String = buildString {
        appendLine("Pebble battery diagnostics · phone build $phoneBuild")
        appendLine(interval)
        if (!MotionReport.isComparison(this@DiagnosticReport)) {
            appendLine("QEMU CPU (one core) · $cpu")
        }
        if (note.isNotEmpty()) {
            appendLine(note)
        }
        sections.forEach { (name, entries) ->
            appendLine()
            appendLine(name)
            entries.forEach { (label, value) -> appendLine("$label · $value") }
        }
    }.trimEnd()

    companion object {
        private const val UNAVAILABLE = "Unavailable"

        fun decimal(value: Double) = String.format(Locale.US, "%.1f", value)
        fun percent(value: Long, total: Long) = decimal(100.0 * value / total) + "%"
        fun seconds(millis: Long) = decimal(millis / 1000.0) + " s"

        private fun transition(before: String, after: String) =
            if (before == after) { before } else { "$before → $after" }

        fun thermal(level: Int) = when (level) {
            0 -> "Normal"
            1 -> "Light"
            2 -> "Moderate"
            3 -> "Severe"
            4 -> "Critical"
            5 -> "Emergency"
            6 -> "Shutdown"
            else -> UNAVAILABLE
        }

        fun battery(reading: DiagnosticReading): String {
            val level = reading.battery ?: return UNAVAILABLE
            return if (reading.charging) { "$level% charging" } else { "$level%" }
        }

        fun between(start: DiagnosticReading, end: DiagnosticReading) = with(DiagnosticInterval(start, end)) {
            val cpuMillis = delta(CPU_MS)
            val cpu = cpuMillis?.let { percent(it, elapsed) } ?: UNAVAILABLE
            fun rate(value: Long) = decimal(value * 1000.0 / elapsed)
            fun frames(key: String) = "${count(key)} · ${rate(count(key))} fps"
            fun traffic(packets: String, bytes: String) =
                "${count(packets)} packets · ${rate(count(packets))}/s · ${count(bytes)} bytes"
            fun onOff(value: Boolean) = if (value) { "On" } else { "Off" }
            val note = buildList {
                if (paused) {
                    add("QEMU paused during this test. CPU and rates include the paused time. Keep the watch awake for an active baseline.")
                }
                if (cpuMillis == null) {
                    add("Android did not provide QEMU process time.")
                }
                if (!guestValid) {
                    add("PebbleOS idle counters were unavailable or reset. Try another test with the watch awake.")
                }
            }.joinToString(" ")
            DiagnosticReport(
                cpu, "${seconds(elapsed)} measured · ${seconds(minOf(running, elapsed))} running", note,
                linkedMapOf(
                    "Processor" to listOf(
                        "QEMU CPU time" to (cpuMillis?.let { "$it ms" } ?: UNAVAILABLE),
                        "PebbleOS running" to guestPercent(GUEST_RUN_MS),
                        "PebbleOS waiting for interrupts" to guestPercent(GUEST_IDLE_MS),
                        "Translation cache flushes" to (delta(FLUSHES)?.toString() ?: UNAVAILABLE),
                        "Emulator pauses" to parks.toString()
                    ),
                    "Frames" to listOf(
                        "Guest refreshes" to frames(GENERATED),
                        "Delivered to Android" to frames(DELIVERED),
                        "Drawn by the watch app" to frames(DRAWN)
                    ),
                    "Emulator traffic" to listOf(
                        "Android → PebbleOS" to traffic(HOST_PACKETS, HOST_BYTES),
                        "PebbleOS → Android" to traffic(GUEST_PACKETS, GUEST_BYTES),
                        "Motion samples" to "${count(MOTION)} · ${rate(count(MOTION))}/s"
                    ),
                    "Watch conditions" to listOf(
                        "Watch build" to start.build.toString(),
                        "Battery" to transition(battery(start), battery(end)),
                        "Thermal status" to transition(thermal(start.thermal), thermal(end.thermal)),
                        "Power saver" to transition(onOff(start.saver), onOff(end.saver)),
                        "Display mode" to transition(start.renderMode, end.renderMode),
                        "Adaptive motion" to transition(start.motionSetting, end.motionSetting),
                        "Always-on mode" to transition(start.ambientMode, end.ambientMode),
                        "Continuous session" to transition(onOff(start.continuous), onOff(end.continuous))
                    )
                )
            )
        }
    }
}
