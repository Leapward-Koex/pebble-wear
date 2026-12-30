package org.pebbleos.wear;

import android.content.Context;
import android.content.Intent;
import android.view.ViewGroup;
import android.widget.ListView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class LauncherTest {
    @Test public void pinsAndScoresSurviveReopeningAndResetKeepsOnlyPins() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var storage = context.getSharedPreferences("launcher-test", Context.MODE_PRIVATE);
        var catalogue = List.of("clock/main", "maps/main", "music/main");
        try {
            storage.edit().clear().putStringSet("pinned", Set.of("maps/main")).apply();
            var launcher = new LauncherPreferences(storage);
            launcher.installed(catalogue);
            launcher.togglePin("clock/main");
            launcher.launched("music/main");
            var reopened = new LauncherPreferences(storage);
            reopened.installed(catalogue);
            assertEquals(List.of("maps/main", "clock/main", "music/main"), reopened.featured(true));
            assertEquals(List.of("maps/main", "clock/main"), reopened.featured(false));
            reopened.clearSuggestions();
            reopened.togglePin("maps/main");
            var reset = new LauncherPreferences(storage);
            reset.installed(catalogue);
            assertEquals(List.of("clock/main"), reset.featured(true));
            assertFalse(reset.hasSuggestions());
        } finally {
            context.deleteSharedPreferences("launcher-test");
        }
    }

    @Test public void shortcutMatchesAvailabilityAndFeaturedRowsHaveThreeIcons() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var shortcut = SamsungRecents.resolve(context);
        if (shortcut != null) {
            assertTrue(SamsungRecents.isRecents(shortcut.getComponent()));
        }
        var intent = new Intent(context, WearAppsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        var activity = (WearAppsActivity) instrumentation.startActivitySync(intent);
        try {
            instrumentation.runOnMainSync(() -> {
                var list = new ListView(activity);
                var grid = new LauncherGrid(activity, list);
                list.setAdapter(grid);
                var controls = WearAppsActivity.QUICK_CONTROLS;
                var entries = List.of(controls, controls, controls, controls, controls, controls);
                grid.submit(entries, entries, shortcut != null);
                var header = grid.getView(0, null, list);
                assertEquals(shortcut == null ? "Quick controls" : "Recent apps", header.getContentDescription());
                for (int position = 1; position <= 2; position++) {
                    var row = (ViewGroup) grid.getView(position, null, list);
                    assertEquals(3, row.getChildCount());
                    assertEquals(3, grid.getItem(position).size());
                }
                grid.submit(List.of(), entries, false);
                assertEquals(3, grid.getCount());
                assertEquals("Quick controls", grid.getView(0, null, list).getContentDescription());
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
