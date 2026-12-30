package org.pebbleos.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticHistoryTest {
    private fun record(build: Int): SavedDiagnostic {
        val report = DiagnosticReport("$build%", "10.0 s measured · 9.9 s running", "Paused\nfor 0.1 s",
            linkedMapOf(
                "Frames" to listOf("Guest refreshes" to "345 · 34.5 fps"),
                "Traffic" to listOf("Android → PebbleOS" to "300 packets", "Motion" to "3 samples")
            ))
        return SavedDiagnostic(build * 10_000L, build, report)
    }

    @Test
    fun keepsLastTenCompleteReportsAndOriginalBuildsAcrossRestarts() {
        val history = (1..14).fold(DiagnosticHistory()) { previous, build -> previous.save(record(build)) }
        val restored = DiagnosticHistory.decode(history.encode())
        assertEquals((14 downTo 5).map(::record), restored.records)
        assertEquals(record(14), restored.primary)
        assertTrue(restored.asText().contains("phone build 14"))
        assertFalse(restored.asText().contains("phone build 13"))
        assertTrue(restored.asText(all = true).contains("phone build 5"))
    }

    @Test
    fun copyBothIncludesOnlyTheSelectedTestsAndNewTestsResetComparison() {
        val history = DiagnosticHistory().save(record(25)).save(record(26)).save(record(27))
            .copy(selected = 2, reference = 0)
        assertEquals(record(25).asText() + "\n\n" + record(27).asText(), history.asText())
        assertNull(history.save(record(28)).secondary)
        assertEquals(record(28), history.save(record(28)).primary)
    }

    @Test
    fun ignoresDamagedEntriesWithoutLosingOtherReports() {
        val archived = listOf(record(27).encode(), "??", record(26).encode().dropLast(8), record(25).encode())
        assertEquals(listOf(record(27), record(25)), DiagnosticHistory.decode(archived.joinToString("\n")).records)
        assertNull(DiagnosticHistory.decode("").primary)
    }
}
