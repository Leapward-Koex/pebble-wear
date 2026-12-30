package org.pebbleos.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pebbleos.bridge.UsageTotals
import org.pebbleos.bridge.UsageTotals.Metric
import org.pebbleos.bridge.UsageTotals.Metric.*

class UsageReportTest {
    private val usage = UsageTotals(0, 100, null)
    private operator fun LongArray.get(metric: Metric) = this[metric.ordinal]

    @Test
    fun displayAndQemuClocksCanAdvanceIndependentlyAcrossSleep() {
        usage.display(0, ACTIVE)
        usage.engine(500, true, false)
        repeat(72) { usage.frame() }
        usage.display(2_000, MINIMAL)
        usage.engine(2_500, true, true)
        usage.display(3_602_500, PEBBLE)
        usage.frame()
        usage.requested(AMBIENT_WAKES)
        usage.engine(3_602_500, true, false)
        usage.engine(3_603_000, false, false)
        usage.display(3_603_500, HIDDEN)
        val result = usage.snapshot(3_604_500)
        assertEquals(3_604_500L, result[TRACKED])
        assertEquals(2_000L, result[ACTIVE])
        assertEquals(3_600_500L, result[MINIMAL])
        assertEquals(1_000L, result[PEBBLE])
        assertEquals(1_000L, result[HIDDEN])
        assertEquals(2_500L, result[RUNNING])
        assertEquals(3_600_000L, result[PARKED])
        assertEquals(1_000L, result[BACKGROUND_RUNNING])
        assertEquals(72L, result[FRAMES])
        assertTrue(UsageReport(result, 28).details().contains("36.0 FPS"))
    }

    @Test
    fun countsOnlyConfirmedTransitionsAndIgnoresDisconnectedTime() {
        usage.engine(0, true, false)
        usage.engine(100, true, true)
        usage.requested(PHONE_WAKES)
        usage.engine(120, true, false)
        usage.engine(122, true, false)
        usage.engine(124, true, true)
        usage.requested(ALARM_WAKES)
        usage.engine(130, false, true)
        usage.engine(180, true, false)
        usage.engine(190, true, true)
        usage.requested(USER_WAKES)
        usage.engine(220, true, false)
        usage.resumeLatency(30)
        val result = usage.snapshot(222)
        assertEquals(1L, result[PHONE_WAKES])
        assertEquals(0L, result[ALARM_WAKES])
        assertEquals(1L, result[USER_WAKES])
        assertEquals(0L, result[OTHER_WAKES])
        assertEquals(172L, result[RUNNING] + result[PARKED])
        assertEquals(30L, result[RESUME_MS])
    }

    @Test
    fun excludesChargeAndReboundsFromWholeWatchRate() {
        usage.battery(0, 90, false)
        usage.battery(60_000, 88, false)
        usage.battery(120_000, 89, false)
        usage.battery(180_000, 88, false)
        usage.battery(600_000, 88, true)
        usage.battery(3_600_000, 100, true)
        usage.battery(4_200_000, 99, false)
        usage.battery(4_800_000, 97, false)
        assertEquals("Measuring drain", UsageReport(usage.snapshot(4_800_000), 28).rate)
        val result = usage.snapshot(5_400_000)
        assertEquals(1_800_000L, result[UNPLUGGED])
        assertEquals(4L, result[DROP])
        assertEquals("≈ 8.0% per hour", UsageReport(result, 28).rate)
    }

    @Test
    fun resetUsesCurrentDisplayEngineAndBatteryAsBaselines() {
        usage.engine(0, true, true)
        usage.display(0, MINIMAL)
        usage.battery(0, 90, false)
        usage.battery(3_600_000, 80, false)
        usage.reset(3_600_000, 900)
        usage.battery(3_601_000, 79, false)
        val result = usage.snapshot(3_601_000)
        assertEquals(900L, result[SINCE])
        assertEquals(1_000L, result[TRACKED])
        assertEquals(1_000L, result[UNPLUGGED])
        assertEquals(1L, result[DROP])
        assertEquals(1_000L, result[MINIMAL])
        assertEquals(1_000L, result[PARKED])
    }

    @Test
    fun restorePreservesOnlyRecordedTotalsAndStartsANewBatteryInterval() {
        usage.engine(0, true, false)
        usage.battery(0, 90, false)
        usage.battery(100_000, 89, false)
        val restored = UsageTotals(10, 1_000, usage.snapshot(100_000))
        restored.battery(500, 57, false)
        restored.battery(1_000, 56, false)
        val result = restored.snapshot(1_000)
        assertEquals(100L, result[SINCE])
        assertEquals(100_990L, result[TRACKED])
        assertEquals(100_500L, result[UNPLUGGED])
        assertEquals(100_000L, result[RUNNING])
        assertEquals(2L, result[DROP])
    }

    @Test
    fun rejectsInvalidWireDataAndAvoidsInventingMeasurements() {
        assertThrows(IllegalArgumentException::class.java) { UsageReport(longArrayOf(1L), 28) }
        val empty = UsageReport(usage.snapshot(0), 28)
        assertFalse(empty.hasSamples)
        assertEquals("No readings yet", empty.rate)
        assertTrue(empty.details().contains("No warm wakes yet"))
    }
}
