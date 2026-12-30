package org.pebbleos.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pebbleos.bridge.DiagnosticWire.*

class MotionReportTest {
    private fun reading(elapsed: Long, qemu: Long, app: Long, service: Long, samples: Long, sent: Long) =
        DiagnosticReading(
            session = 11, build = 32, active = true, battery = 69, charging = false, thermal = 0,
            saver = false, continuous = false, renderMode = "smooth", ambientMode = "minimal",
            counters = mapOf(
                ELAPSED_MS to elapsed, RUNNING_MS to elapsed, CPU_MS to qemu, PARKS to 1L,
                APP_CPU_MS to app, SERVICE_CPU_MS to service, SENSOR_SAMPLES to samples, MOTION to sent,
                GUEST_SAMPLE_MS to elapsed, GUEST_TOTAL_MS to elapsed, GUEST_RUN_MS to elapsed / 4,
                GUEST_IDLE_MS to elapsed * 3 / 4, PEEK_REQUESTS to 3L, ACCEL_PERIOD_US to 0L,
                GESTURES to 2L, HOST_PACKETS to sent + 4L, GUEST_PACKETS to sent + 8L,
                HOST_BYTES to sent * 32, GUEST_BYTES to sent * 16, GENERATED to 100L,
                DELIVERED to 100L, DRAWN to 100L
            )
        )

    private val first = reading(10_000, 400, 10, 20, 15, 15)
    private val second = reading(25_000, 10_150, 310, 95, 390, 390)
    private val third = reading(40_200, 13_950, 462, 171, 770, 390)
    private val last = reading(55_200, 17_850, 522, 186, 770, 390)
    private val phases = listOf(first to second, second to third, third to last)

    private fun DiagnosticReading.edit(vararg changes: Pair<String, Long>) = copy(counters = counters + changes)
    private fun DiagnosticReport.value(key: String) = sections.values.flatten().single { it.first == key }.second

    @Test fun comparesActualIntervalsAndSubtractsPercentagePoints() {
        val result = MotionReport.create(phases)
        assertTrue(MotionReport.isComparison(result))
        assertEquals("65.0%", result.cpu)
        assertEquals("Motion A/B/C · 45.2 s measured", result.interval)
        assertEquals("65.0% → 25.0% → 26.0%", MotionReport.cpuSummary(result))
        assertEquals("2.5% → 1.5% → 0.5%", result.value("Android · app + service"))
        assertEquals("2.0% → 1.0% → 0.4%", result.value("Watch app"))
        assertEquals("0.5% → 0.5% → 0.1%", result.value("Firmware service"))
        assertEquals("QEMU -40.0 · Android -1.0", result.value("A → B · Stop forwarding"))
        assertEquals("QEMU +1.0 · Android -1.0", result.value("B → C · Stop sampling"))
        assertEquals("25.0% → 25.0% → 25.0%", result.value("PebbleOS running"))
        assertEquals("375 (25.0/s) → 380 (25.0/s) → 0 (0.0/s)", result.value("Accelerometer callbacks"))
        assertEquals("375 (25.0/s) → 0 (0.0/s) → 0 (0.0/s)", result.value("Samples sent to PebbleOS"))
        assertEquals("Off", result.value("Raw stream requested"))
        assertEquals("Double tap", result.value("Gestures requested"))
    }

    @Test fun identifiesAdaptiveAndCompatibilityRunsAndPreservesOlderReadings() {
        fun withMode(enabled: Boolean) = phases.map { (start, end) ->
            start.copy(adaptiveMotion = enabled) to end.copy(adaptiveMotion = enabled)
        }
        val adaptive = withMode(true)
        val compatibility = withMode(false)
        assertEquals("On", MotionReport.create(adaptive).value("Adaptive motion"))
        assertEquals("Off · compatibility", MotionReport.create(compatibility).value("Adaptive motion"))
        assertEquals("Unavailable", MotionReport.create(phases).value("Adaptive motion"))
        val mixed = MotionReport.create(adaptive.take(1) + compatibility.drop(1))
        assertEquals("Inconclusive", mixed.value("A → B · Stop forwarding"))
        assertTrue(mixed.note.contains("Adaptive motion changed"))
    }

    @Test fun failedMotionControlsMarkTheComparisonInconclusive() {
        val incompleteRuns = listOf(
            listOf(first to second.edit(MOTION to 15), phases[1], phases[2]),
            listOf(phases[0], second to third.edit(SENSOR_SAMPLES to 390), phases[2]),
            listOf(phases[0], second to third.edit(MOTION to 391), phases[2]),
            listOf(phases[0], phases[1], third to last.edit(SENSOR_SAMPLES to 771)),
            listOf(phases[0], phases[1], third to last.edit(MOTION to 391)),
            listOf(phases[0], phases[1], third to last.edit(PARKS to 2)),
            listOf(phases[0], phases[1], third to last.edit(ELAPSED_MS to 59_200)),
            listOf(phases[0], phases[1], third to last.copy(counters = last.counters - SENSOR_SAMPLES))
        )
        for (run in incompleteRuns) {
            val result = MotionReport.create(run)
            assertEquals("Inconclusive", result.value("A → B · Stop forwarding"))
            assertEquals("Inconclusive", result.value("B → C · Stop sampling"))
        }
    }

    @Test fun settlingTimeAndActivityBetweenPhasesAreExcluded() {
        val nextStart = second.edit(ELAPSED_MS to 25_350, RUNNING_MS to 25_350, CPU_MS to 10_980,
            SENSOR_SAMPLES to 399)
        val result = MotionReport.create(listOf(phases[0], nextStart to third, phases[2]))
        assertEquals("Motion A/B/C · 44.9 s measured", result.interval)
        assertTrue(result.note.contains("exclude 0.4 s between phases"))
        assertEquals("65.0% → 20.0% → 26.0%", MotionReport.cpuSummary(result))
        assertEquals("375 (25.0/s) → 371 (25.0/s) → 0 (0.0/s)", result.value("Accelerometer callbacks"))
    }

    @Test fun resetsAndMissingOptionalReadingsDoNotMasqueradeAsImprovements() {
        val missing = last.copy(counters = last.counters - APP_CPU_MS)
            .edit(CPU_MS to 1, GUEST_TOTAL_MS to 1)
        val result = MotionReport.create(listOf(phases[0], phases[1], third to missing))
        assertEquals("65.0% → 25.0% → —", MotionReport.cpuSummary(result))
        assertEquals("2.5% → 1.5% → —", result.value("Android · app + service"))
        assertEquals("25.0% → 25.0% → —", result.value("PebbleOS running"))
        assertEquals("QEMU — · Android —", result.value("B → C · Stop sampling"))
        assertTrue(result.note.contains("unavailable"))
    }

    @Test fun aSingleHistoryEntryRetainsAllPhasesAndCoexistsWithTimedTests() {
        val report = MotionReport.create(phases)
        val timed = DiagnosticReport.between(first, second)
        val history = DiagnosticHistory().save(SavedDiagnostic(4000L, 29, timed))
            .save(SavedDiagnostic(6000L, 32, report))
        val loaded = DiagnosticHistory.decode(history.encode())
        assertEquals(history, loaded)
        assertEquals(2, loaded.records.size)
        assertTrue(MotionReport.isComparison(loaded.records.first().report))
        assertFalse(MotionReport.isComparison(loaded.records.last().report))
        assertEquals(timed.cpu, MotionReport.cpuSummary(timed))
        val copied = loaded.asText()
        assertTrue(copied.contains("Motion A/B/C"))
        assertTrue(copied.contains("65.0% → 25.0% → 26.0%"))
        assertTrue(copied.contains("B → C · Stop sampling"))
        assertFalse(copied.contains("phone build 29"))
    }

    @Test fun rejectsPartialOverlappingOrRestartedRuns() {
        assertThrows(IllegalArgumentException::class.java) { MotionReport.create(phases.take(2)) }
        assertThrows(IllegalArgumentException::class.java) { MotionReport.create(phases.reversed()) }
        for (changed in listOf(third.copy(session = 12) to last.copy(session = 12),
            third.copy(build = 31) to last.copy(build = 31), third.copy(active = false) to last)) {
            assertThrows(IllegalArgumentException::class.java) {
                MotionReport.create(listOf(phases[0], phases[1], changed))
            }
        }
    }
}
