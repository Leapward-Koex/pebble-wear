package org.pebbleos.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pebbleos.bridge.DiagnosticWire.*

class DiagnosticReportTest {
    private val start = DiagnosticReading(
        session = 17L, build = 26, active = true,
        counters = mapOf(
            ELAPSED_MS to 60_000L, RUNNING_MS to 20_000L, PARKS to 2L,
            CPU_MS to 500L, GUEST_SAMPLE_MS to 20_000L, GUEST_TOTAL_MS to 4_000L,
            GUEST_RUN_MS to 1_000L, GUEST_IDLE_MS to 3_000L, FLUSHES to 3L,
            GENERATED to 500L, DELIVERED to 400L, DRAWN to 300L,
            HOST_PACKETS to 10L, HOST_BYTES to 200L, GUEST_PACKETS to 20L,
            GUEST_BYTES to 320L, MOTION to 15L
        ),
        battery = 85, charging = false, thermal = 0, saver = false,
        continuous = false, renderMode = "smooth", ambientMode = "minimal"
    )
    private val end = start.copy(
        counters = start.counters + mapOf(
            ELAPSED_MS to 70_000L, RUNNING_MS to 30_000L, CPU_MS to 1_750L,
            GUEST_SAMPLE_MS to 30_000L, GUEST_TOTAL_MS to 14_000L,
            GUEST_RUN_MS to 3_000L, GUEST_IDLE_MS to 11_000L, FLUSHES to 5L,
            GENERATED to 860L, DELIVERED to 700L, DRAWN to 575L,
            HOST_PACKETS to 40L, HOST_BYTES to 1_160L, GUEST_PACKETS to 420L,
            GUEST_BYTES to 6_720L, MOTION to 40L
        ),
        battery = 84, thermal = 2
    )

    private fun DiagnosticReport.value(label: String) =
        sections.values.flatten().single { it.first == label }.second

    private fun report(vararg overrides: Pair<String, Long>) =
        DiagnosticReport.between(start, end.copy(counters = end.counters + overrides))

    @Test
    fun usesDeltasOverTheActualWatchInterval() {
        val result = report()
        assertEquals("10.0 s measured · 10.0 s running", result.interval)
        assertEquals("12.5%", result.cpu)
        assertEquals("1250 ms", result.value("QEMU CPU time"))
        assertEquals("20.0%", result.value("PebbleOS running"))
        assertEquals("80.0%", result.value("PebbleOS waiting for interrupts"))
        assertEquals("2", result.value("Translation cache flushes"))
        assertEquals("360 · 36.0 fps", result.value("Guest refreshes"))
        assertEquals("300 · 30.0 fps", result.value("Delivered to Android"))
        assertEquals("275 · 27.5 fps", result.value("Drawn by the watch app"))
        assertEquals("30 packets · 3.0/s · 960 bytes", result.value("Android → PebbleOS"))
        assertEquals("400 packets · 40.0/s · 6400 bytes", result.value("PebbleOS → Android"))
        assertEquals("25 · 2.5/s", result.value("Motion samples"))
        assertEquals("85% → 84%", result.value("Battery"))
        assertEquals("Normal → Moderate", result.value("Thermal status"))
        assertTrue(result.note.isEmpty())
        assertTrue(result.asText(27).contains("phone build 27"))
    }

    @Test
    fun zeroWorkIsDifferentFromUnavailableReadings() {
        val result = report(CPU_MS to 500L, FLUSHES to 3L, GENERATED to 500L,
            GUEST_RUN_MS to 1_000L, GUEST_IDLE_MS to 13_000L)
        assertEquals("0.0%", result.cpu)
        assertEquals("0", result.value("Translation cache flushes"))
        assertEquals("0 · 0.0 fps", result.value("Guest refreshes"))
        assertEquals("0.0%", result.value("PebbleOS running"))
        assertEquals("100.0%", result.value("PebbleOS waiting for interrupts"))
        assertTrue(result.note.isEmpty())
    }

    @Test
    fun missingOptionalFieldsLeaveOtherRatesIntact() {
        val incomplete = start.copy(counters = start.counters - CPU_MS - FLUSHES - GUEST_IDLE_MS)
        val result = DiagnosticReport.between(incomplete, end)
        assertEquals("Unavailable", result.cpu)
        assertEquals("Unavailable", result.value("QEMU CPU time"))
        assertEquals("Unavailable", result.value("PebbleOS running"))
        assertEquals("Unavailable", result.value("Translation cache flushes"))
        assertEquals("360 · 36.0 fps", result.value("Guest refreshes"))
        assertTrue(result.note.isNotEmpty())
    }

    @Test
    fun resetsAndInconsistentGuestWindowsInvalidateBothGuestPercentages() {
        for (invalid in listOf(GUEST_RUN_MS to 1L, GUEST_TOTAL_MS to 4_000L,
                GUEST_SAMPLE_MS to 27_000L, GUEST_IDLE_MS to 10_000L)) {
            val result = report(invalid)
            assertEquals("Unavailable", result.value("PebbleOS running"))
            assertEquals("Unavailable", result.value("PebbleOS waiting for interrupts"))
            assertEquals("12.5%", result.cpu)
            assertTrue(result.note.isNotEmpty())
        }
        val reset = report(CPU_MS to 120L, FLUSHES to 1L)
        assertEquals("Unavailable", reset.cpu)
        assertEquals("Unavailable", reset.value("Translation cache flushes"))
    }

    @Test
    fun pausedIntervalsStillUseElapsedTimeForCpuAndRates() {
        val result = report(PARKS to 3L, RUNNING_MS to 25_000L,
            GUEST_SAMPLE_MS to 25_000L, GUEST_TOTAL_MS to 9_000L, GUEST_IDLE_MS to 6_000L)
        assertEquals("10.0 s measured · 5.0 s running", result.interval)
        assertEquals("1", result.value("Emulator pauses"))
        assertEquals("12.5%", result.cpu)
        assertEquals("40.0%", result.value("PebbleOS running"))
        assertEquals("360 · 36.0 fps", result.value("Guest refreshes"))
        assertTrue(result.note.contains("paused"))
        assertTrue(DiagnosticReport.between(start, end.copy(active = false)).note.contains("paused"))
    }

    @Test
    fun aDifferentSessionOrBuildAndAnInactiveStartAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { DiagnosticReport.between(start, end.copy(session = 18)) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticReport.between(start, end.copy(build = 27)) }
        assertThrows(IllegalArgumentException::class.java) { DiagnosticReport.between(start.copy(active = false), end) }
    }

    @Test
    fun invalidTimingAndMissingNegativeOrResetRequiredCountersAreRejected() {
        for (invalid in listOf(ELAPSED_MS to 60_000L, ELAPSED_MS to 360_001L,
                RUNNING_MS to 31_000L, HOST_BYTES to 100L, PARKS to 1L)) {
            assertThrows(IllegalArgumentException::class.java) { report(invalid) }
        }
        val negative = start.copy(counters = start.counters + (MOTION to -1L))
        assertThrows(IllegalArgumentException::class.java) { DiagnosticReport.between(negative, end) }
        val missing = end.copy(counters = end.counters - DRAWN)
        assertThrows(IllegalArgumentException::class.java) { DiagnosticReport.between(start, missing) }
    }
}
