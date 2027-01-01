package org.pebbleos.phone

import org.junit.Assert.*
import org.junit.Test
import org.pebbleos.bridge.AlertOptions.*

class GalaxyModeSwitchTest {
    private val launch = GalaxyModeSwitch()
    private val mail = GalaxyApp("com.example.mail", "Mail")
    private val chat = GalaxyApp("com.example.chat", "Chat")
    private val approved = setOf(mail.identity, chat.identity)

    @Test fun everyConfirmedChangeLaunchesOnceAndReselectingNeverLaunches() {
        assertFalse(launch.take("watch", PEBBLE))
        val modes = listOf(PEBBLE, HYBRID, WEAR)
        for (before in modes) for (next in modes) {
            launch.saved("watch", before, next, next)
            assertEquals(before != next, launch.take("watch", next))
            assertFalse(launch.take("watch", next))
        }
    }

    @Test fun failedUnknownOrStaleChangesCannotRunInTheWrongDirection() {
        launch.saved("watch", WEAR, PEBBLE, WEAR)
        assertFalse(launch.take("watch", WEAR))
        launch.saved("watch", null, WEAR, WEAR)
        assertFalse(launch.take("watch", WEAR))
        launch.saved("watch", WEAR, OFF, OFF)
        assertFalse(launch.take("watch", OFF))
        launch.saved("watch", PEBBLE, HYBRID, HYBRID)
        assertFalse(launch.take("watch", WEAR))
        assertFalse(launch.take("watch", HYBRID))
        launch.saved("watch", HYBRID, WEAR, WEAR)
        assertFalse(launch.take("watch", PEBBLE))
    }

    @Test fun changingSelectionOrDiscardingPendingEditsCancelsLaunch() {
        launch.saved("watch", WEAR, PEBBLE, PEBBLE)
        assertFalse(launch.take("other", PEBBLE))
        assertFalse(launch.take("watch", PEBBLE))
        launch.saved("watch", WEAR, PEBBLE, PEBBLE)
        launch.saved("watch", PEBBLE, HYBRID, HYBRID)
        assertTrue(launch.take("watch", HYBRID))
        launch.saved("watch", HYBRID, PEBBLE, PEBBLE)
        launch.reset()
        assertFalse(launch.take("watch", PEBBLE))
    }

    @Test fun restoreUsesOnlyMatchingChangesForThisWatchEvenAfterTheSavedListChanges() {
        val history = mutableMapOf<String, Any>(
            "automatic/watch" to approved,
            mail.ledgerKey("watch") to mail.label,
            chat.ledgerKey("watch2") to chat.label
        )
        // Chat was in the selection but was already off on this watch.
        assertEquals(setOf(mail), changedApps("watch", history))
        assertEquals(setOf(chat), changedApps("watch2", history))
        assertTrue(changedApps("other", history).isEmpty())
        history.remove("automatic/watch")
        val changed = changedApps("watch", history)
        assertFalse(mail.copy(label = "New name") in changed)
        assertFalse(mail.copy(pkg = "other") in changed)
        assertTrue(mail in changed)
        history.remove(mail.ledgerKey("watch"))
        assertTrue(changedApps("watch", history).isEmpty())
    }

    @Test fun autoRunRequiresEveryApprovedPackageAndLabelAndNoNewException() {
        val available = listOf(mail, GalaxyApp("org.example", "Other"), chat)
        assertEquals(listOf(mail, chat), reusableApps(approved, available, listOf("Other")))
        assertTrue(reusableApps(emptySet(), available, emptyList()).isEmpty())
        assertTrue(reusableApps(approved, available, listOf("cHAt")).isEmpty())
        assertTrue(reusableApps(approved, listOf(mail), emptyList()).isEmpty())
        assertTrue(reusableApps(approved, listOf(mail, chat.copy(pkg = "renamed")), emptyList()).isEmpty())
        assertTrue(reusableApps(approved, listOf(mail, chat.copy(label = "Renamed")), emptyList()).isEmpty())
        val tooMany = (0..GalaxyRun.LIMIT).map { GalaxyApp("pkg$it", "App $it") }
        assertTrue(reusableApps(tooMany.map { it.identity }.toSet(), tooMany, emptyList()).isEmpty())
    }
}
