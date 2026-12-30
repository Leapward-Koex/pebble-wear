package org.pebbleos.phone

import org.junit.Assert.*
import org.junit.Test

class SettingsQueueTest {
    @Test fun editsDuringSaveAreKeptAndLatestValueWins() {
        val queue = SettingsQueue<String>()
        queue.submit("date", "off")
        assertEquals("off", queue.start())
        queue.submit("battery", "on")
        queue.submit("date", "off")
        queue.submit("date", "on")
        assertEquals(listOf("off", "on", "on"), queue.changes)
        queue.finish(true)
        assertEquals("on", queue.start())
        queue.finish(true)
        assertEquals("on", queue.start())
        queue.finish(true)
        assertTrue(queue.isEmpty)
    }

    @Test fun failingAnOldSaveCannotRestoreAnOlderValue() {
        val queue = SettingsQueue<String>()
        queue.submit("style/Face", "Paper")
        queue.start()
        queue.submit("style/Face", "Mono")
        queue.submit("style/Other", "Raw")
        queue.finish(false)
        assertEquals(listOf("Mono", "Raw"), queue.changes)
        assertEquals("Mono", queue.start())
        queue.finish(false)
        assertEquals(listOf("Raw", "Mono"), queue.changes)
        queue.clear()
        assertTrue(queue.isEmpty)
        assertNull(queue.start())
    }
}
