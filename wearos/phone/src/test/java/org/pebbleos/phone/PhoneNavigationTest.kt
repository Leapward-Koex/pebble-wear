package org.pebbleos.phone

import org.junit.Assert.*
import org.junit.Test

class PhoneNavigationTest {
    private val navigation = PhoneNavigation()

    @Test fun crashReportReturnsToHistoryAndThenSettings() {
        navigation.move("Settings", "Reports", 90)
        navigation.move("Reports", "Report", 50)
        val restored = PhoneNavigation()
        restored.restore(PhoneNavigation.destination("Report"), navigation.saveTrail(), navigation.saveOffsets())
        assertEquals("Reports", restored.parent)
        assertEquals(50, restored.move("Report", restored.parent!!, 0))
        assertEquals("Settings", restored.parent)
        assertEquals(90, restored.move("Reports", restored.parent!!, 0))
    }

    @Test fun nestedUpdatesReturnToOrigin() {
        assertEquals(0, navigation.move("Overview", "Battery", 36))
        navigation.move("Battery", "Diagnostics", 450)
        navigation.move("Diagnostics", "Update", 90)
        assertEquals("Diagnostics", navigation.parent)
        assertEquals(90, navigation.move("Update", navigation.parent!!, 7))
        assertEquals(450, navigation.move("Diagnostics", navigation.parent!!, 99))
        assertEquals(36, navigation.move("Battery", navigation.parent!!, 500))
        assertNull(navigation.parent)
        assertEquals(0, navigation.move("Overview", "Update", 56))
        assertEquals("Overview", navigation.parent)
    }

    @Test fun tabsKeepIndependentPositionsAndSetupCanFinishFromComputer() {
        navigation.move("Settings", "Health", 320)
        assertEquals(320, navigation.move("Health", "Settings", 190))
        navigation.move("Settings", "Setup", 356)
        navigation.move("Setup", "Computer", 133)
        val rotated = PhoneNavigation()
        rotated.restore("Computer", navigation.saveTrail(), navigation.saveOffsets())
        assertEquals("Setup", rotated.parent)
        assertEquals(133, rotated.move("Computer", "Setup", 0))
        assertEquals("Settings", rotated.parent)
        rotated.move("Setup", "Overview", 0)
        assertNull(rotated.parent)
        assertEquals(190, rotated.move("Overview", "Health", 0))
    }

    @Test fun directLinksHaveSensibleParents() {
        assertEquals("Settings", PhoneNavigation.destination("Watch"))
        assertEquals("Setup", PhoneNavigation.destination("Shizuku"))
        assertEquals("Overview", PhoneNavigation.destination("unknown"))
        navigation.restore("HealthData", null, emptyMap())
        assertEquals("Health", navigation.parent)
        navigation.restore("Computer", null, emptyMap())
        assertEquals("Setup", navigation.parent)
    }
}
