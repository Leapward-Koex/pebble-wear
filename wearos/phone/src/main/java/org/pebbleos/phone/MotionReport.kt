package org.pebbleos.phone

import kotlin.math.abs
import org.pebbleos.bridge.DiagnosticWire.*
import org.pebbleos.phone.DiagnosticReport.Companion.decimal
import org.pebbleos.phone.DiagnosticReport.Companion.seconds

internal object MotionReport {
    private const val CPU_SECTION = "CPU · A → B → C"
    private const val QEMU = "QEMU · one core"
    private const val MISSING = "—"

    fun isComparison(report: DiagnosticReport) = CPU_SECTION in report.sections

    fun cpuSummary(report: DiagnosticReport) =
        report.sections[CPU_SECTION]?.firstOrNull { it.first == QEMU }?.second ?: report.cpu

    private fun DiagnosticInterval.cpu(key: String) = delta(key)?.let { 100.0 * it / elapsed }

    private fun DiagnosticInterval.androidCpu(): Double? {
        val app = cpu(APP_CPU_MS) ?: return null
        val service = cpu(SERVICE_CPU_MS) ?: return null
        return app + service
    }

    private fun percent(value: Double?) = value?.let { decimal(it) + "%" } ?: MISSING

    private fun change(before: Double?, after: Double?): String {
        if (before == null || after == null) {
            return MISSING
        }
        val difference = after - before
        return when {
            abs(difference) < 0.05 -> "0.0"
            difference > 0 -> "+" + decimal(difference)
            else -> decimal(difference)
        }
    }

    private fun DiagnosticInterval.samples(key: String): String {
        val samples = delta(key) ?: return MISSING
        return "${samples} (${decimal(samples * 1000.0 / elapsed)}/s)"
    }

    private fun gestures(flags: Long?) = when (flags) {
        0L -> "None"
        1L -> "Shake"
        2L -> "Double tap"
        3L -> "Both"
        else -> MISSING
    }

    fun create(phases: List<Pair<DiagnosticReading, DiagnosticReading>>): DiagnosticReport {
        require(phases.size == 3)
        val windows = phases.map { (start, end) -> DiagnosticInterval(start, end) }
        val (normal, local, off) = windows
        val readings = phases.flatMap { listOf(it.first, it.second) }
        require(readings.all { it.session == normal.start.session && it.build == normal.start.build })
        require(readings.zipWithNext().all { (before, after) ->
            after.counters.getValue(ELAPSED_MS) >= before.counters.getValue(ELAPSED_MS)
        })
        val measured = windows.sumOf { it.elapsed }
        val total = off.end.counters.getValue(ELAPSED_MS) - normal.start.counters.getValue(ELAPSED_MS)

        fun series(format: DiagnosticInterval.() -> String) = windows.joinToString(" → ", transform = format)
        fun transitions(format: (DiagnosticReading) -> String): String {
            val values = readings.map(format)
            return values.filterIndexed { index, value -> index == 0 || value != values[index - 1] }
                .joinToString(" → ")
        }

        val controls = buildList {
            if (readings.any { it.adaptiveMotion != normal.start.adaptiveMotion }) {
                add("Adaptive motion changed during the comparison.")
            }
            if (windows.any { it.paused } || normal.start.counters[PARKS] != off.end.counters[PARKS]) {
                add("QEMU paused during the comparison.")
            }
            if (windows.any { abs(it.elapsed - PHASE_MS) > 1_000 }) {
                add("One or more phases missed the 15 s target.")
            }
            if (windows.any { it.delta(SENSOR_SAMPLES) == null }) {
                add("Accelerometer callback counts are unavailable.")
            }
            if (normal.count(MOTION) == 0L || normal.delta(SENSOR_SAMPLES) == 0L) {
                add("A had no motion baseline. Try a face that uses motion.")
            }
            if (local.delta(SENSOR_SAMPLES) == 0L) {
                add("B received no accelerometer samples.")
            }
            if (local.count(MOTION) != 0L || off.count(MOTION) != 0L) {
                add("Motion still reached PebbleOS during B or C.")
            }
            if ((off.delta(SENSOR_SAMPLES) ?: 0L) > 0) {
                add("The watch app still received accelerometer samples during C.")
            }
        }

        fun difference(before: DiagnosticInterval, after: DiagnosticInterval): String {
            if (controls.isNotEmpty()) {
                return "Inconclusive"
            }
            val qemu = change(before.cpu(CPU_MS), after.cpu(CPU_MS))
            val android = change(before.androidCpu(), after.androidCpu())
            return "QEMU $qemu · Android $android"
        }

        val note = buildList {
            add("A runs normally. B keeps sampling without forwarding motion. C stops accelerometer sampling in the watch app.")
            addAll(controls)
            if (windows.any { it.cpu(CPU_MS) == null || it.androidCpu() == null || !it.guestValid }) {
                add("A dash marks an unavailable or reset reading.")
            }
            if (readings.any { it.thermal != normal.start.thermal || it.saver != normal.start.saver }) {
                add("Thermal or power saver settings changed during the test.")
            }
            if (total > measured) {
                add("Measurements exclude ${seconds(total - measured)} between phases.")
            }
        }.joinToString(" ")
        return DiagnosticReport(
            percent(normal.cpu(CPU_MS)), "Motion A/B/C · ${seconds(measured)} measured", note,
            linkedMapOf(
                "CPU change in percentage points" to listOf(
                    "A → B · Stop forwarding" to difference(normal, local),
                    "B → C · Stop sampling" to difference(local, off)
                ),
                CPU_SECTION to listOf(
                    QEMU to series { percent(cpu(CPU_MS)) },
                    "Android · app + service" to series { percent(androidCpu()) },
                    "Watch app" to series { percent(cpu(APP_CPU_MS)) },
                    "Firmware service" to series { percent(cpu(SERVICE_CPU_MS)) },
                    "PebbleOS running" to series { if (guestValid) { guestPercent(GUEST_RUN_MS) } else { MISSING } }
                ),
                "Motion · A → B → C" to listOf(
                    "Adaptive motion" to transitions { it.motionSetting },
                    "Accelerometer callbacks" to series { samples(SENSOR_SAMPLES) },
                    "Samples sent to PebbleOS" to series { samples(MOTION) },
                    "On-demand requests" to series { delta(PEEK_REQUESTS)?.toString() ?: MISSING },
                    "Raw stream requested" to transitions { reading ->
                        when (val period = reading.counters[ACCEL_PERIOD_US]?.takeIf { it >= 0 }) {
                            null -> MISSING
                            0L -> "Off"
                            else -> decimal(1_000_000.0 / period) + " Hz"
                        }
                    },
                    "Gestures requested" to transitions { gestures(it.counters[GESTURES]) }
                ),
                "Activity · A → B → C" to listOf(
                    "Measured" to series { seconds(elapsed) },
                    "QEMU running" to series { seconds(running) },
                    "QEMU CPU time" to series { delta(CPU_MS)?.let { "$it ms" } ?: MISSING },
                    "Guest refreshes" to series { samples(GENERATED) },
                    "Frames delivered" to series { samples(DELIVERED) },
                    "Frames drawn" to series { samples(DRAWN) },
                    "Android → PebbleOS packets" to series { samples(HOST_PACKETS) },
                    "PebbleOS → Android packets" to series { samples(GUEST_PACKETS) }
                ),
                "Watch conditions" to listOf(
                    "Watch build" to normal.start.build.toString(),
                    "Battery" to transitions(DiagnosticReport::battery),
                    "Thermal status" to transitions { DiagnosticReport.thermal(it.thermal) },
                    "Power saver" to transitions { if (it.saver) { "On" } else { "Off" } },
                    "Display mode" to transitions { it.renderMode }
                )
            )
        )
    }
}
