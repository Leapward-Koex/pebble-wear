package org.pebbleos.wear;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class LauncherOrderTest {
    private static final List<String> APPS = List.of("Alarm", "Calendar", "Clock", "Gallery",
            "Maps", "Music", "Pay", "Weather", "Workout");

    @Test public void unorderedLegacyPinsMigrateInTheirOriginalAlphabeticalOrder() {
        assertEquals(List.of("Clock", "Maps", "Weather"), LauncherOrder.pins(APPS,
                Set.of("Weather", "Maps", "Clock", "Missing"), List.of()));
    }

    @Test public void pinOrderSurvivesRefreshAndRemovedAppsCannotDisplaceRealApps() {
        assertEquals(List.of("Weather", "Maps", "Alarm"), LauncherOrder.pins(APPS,
                Set.of("Weather", "Maps", "Missing", "Alarm"),
                List.of("Music", "Missing", "Weather", "Weather", "Maps")));
    }

    @Test public void suggestionsNeverDuplicatePinsOrChangeTheCatalogue() {
        var scores = new HashMap<String, Integer>();
        for (String name : APPS) {
            scores.put(name, 1000);
        }
        scores.put("Pay", 3500);
        scores.put("Maps", 2200);
        scores.put("Uninstalled", 5600);
        assertEquals(List.of("Maps", "Music", "Pay", "Alarm", "Calendar", "Clock"),
                LauncherOrder.featured(APPS, List.of("Maps", "Music"), scores));
        assertEquals("Alarm", APPS.get(0));
        assertEquals(9, APPS.size());
    }

    @Test public void pinsRemainAvailableEvenWhenTheyExceedSixOrSuggestionsAreOff() {
        assertEquals(APPS, LauncherOrder.featured(APPS, APPS, Map.of("Music", 1100)));
        assertEquals(List.of("Pay"), LauncherOrder.featured(APPS, List.of("Pay"), Map.of()));
        assertTrue(LauncherOrder.featured(APPS, List.of(), Map.of()).isEmpty());
    }

    @Test public void repeatedUseBeatsAnIsolatedLaunchThenAdaptsAsHabitsChange() {
        Map<String, Integer> scores = Map.of("Removed", 5000);
        scores = LauncherOrder.launched(APPS, scores, "Music");
        scores = LauncherOrder.launched(APPS, scores, "Music");
        scores = LauncherOrder.launched(APPS, scores, "Clock");
        assertEquals(List.of("Music", "Clock"), LauncherOrder.featured(APPS, List.of(), scores));
        assertFalse(scores.containsKey("Removed"));
        for (int count = 0; count < 150; count++) {
            scores = LauncherOrder.launched(APPS, scores, "Maps");
        }
        assertEquals(List.of("Maps"), LauncherOrder.featured(APPS, List.of(), scores));
    }

    @Test public void launchingANewAppBreaksAnEqualFrequencyTieByRecency() {
        var scores = LauncherOrder.launched(APPS, Map.of(), "Alarm");
        scores = LauncherOrder.launched(APPS, scores, "Weather");
        assertEquals(List.of("Weather", "Alarm"), LauncherOrder.featured(APPS, List.of(), scores));
    }
}
