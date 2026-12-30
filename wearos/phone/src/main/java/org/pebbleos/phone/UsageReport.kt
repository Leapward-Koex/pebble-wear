package org.pebbleos.phone

import org.pebbleos.bridge.UsageTotals
import org.pebbleos.bridge.UsageTotals.Metric
import org.pebbleos.bridge.UsageTotals.Metric.*
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal class UsageReport(private val totals: LongArray, private val build: Int) {
    init {
        require(UsageTotals.valid(totals))
    }

    private operator fun get(metric: Metric) = totals[metric.ordinal]
    private fun decimal(value: Double) = String.format(Locale.US, "%.1f", value)

    private fun duration(metric: Metric): String {
        val seconds = this[metric] / 1000
        val minutes = seconds / 60
        return when {
            seconds < 60 -> "$seconds s"
            minutes < 60 -> "$minutes min ${seconds % 60} s"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }

    val hasSamples get() = this[TRACKED] > 0
    val rate: String get() = when {
        !hasSamples -> "No readings yet"
        this[UNPLUGGED] < 30 * 60_000L -> "Measuring drain"
        this[DROP] == 0L -> "No drop observed"
        else -> "≈ ${decimal(this[DROP] * 3_600_000.0 / this[UNPLUGGED])}% per hour"
    }

    val summary: String get() = when {
        !hasSamples -> "Open Pebble on the watch and use it normally. Check back after 30 minutes off the charger."
        this[UNPLUGGED] < 30 * 60_000L -> "${duration(UNPLUGGED)} on battery. The estimate needs 30 minutes off the charger."
        else -> "Down ${this[DROP]}% over ${duration(UNPLUGGED)} on battery."
    }

    val background get() = "QEMU ran for ${duration(BACKGROUND_RUNNING)} outside active use."

    fun details(): String {
        val since = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(this[SINCE]))
        val wakes = this[USER_WAKES] + this[PHONE_WAKES] + this[ALARM_WAKES] +
            this[AMBIENT_WAKES] + this[BACKGROUND_WAKES] + this[OTHER_WAKES]
        val latency = if (this[RESUMES] > 0) {
            "${this[RESUME_MS] / this[RESUMES]} ms over ${this[RESUMES]} wakes"
        } else {
            "No warm wakes yet"
        }
        val frameRate = if (this[ACTIVE] >= 1_000) {
            "${decimal(this[FRAMES] * 1000.0 / this[ACTIVE])} FPS"
        } else {
            "Waiting for active use"
        }
        return """
            Watch build $build · Since $since
            ${duration(TRACKED)} observed
            Whole watch · $rate
            Down ${this[DROP]}% in ${duration(UNPLUGGED)} unplugged

            Display
            Active · ${duration(ACTIVE)}
            Minimal AOD · ${duration(MINIMAL)}
            Pebble AOD · ${duration(PEBBLE)}
            Off or outside Pebble · ${duration(HIDDEN)}

            QEMU
            Running · ${duration(RUNNING)}
            Parked · ${duration(PARKED)}
            $background

            $wakes QEMU wakes
            Interactive · ${this[USER_WAKES]}
            Phone · ${this[PHONE_WAKES]}
            Alarm · ${this[ALARM_WAKES]}
            Pebble AOD · ${this[AMBIENT_WAKES]}
            Background · ${this[BACKGROUND_WAKES]}
            Other · ${this[OTHER_WAKES]}

            Average interactive resume
            $latency

            Average presented frames
            $frameRate
            Includes time on static screens during active use.

            Battery drain includes all watch apps. Only observed intervals count. Restarts can leave gaps.
        """.trimIndent()
    }
}
