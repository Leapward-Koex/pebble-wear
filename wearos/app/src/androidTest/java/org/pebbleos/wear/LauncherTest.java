package org.pebbleos.wear;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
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
                var component = new ComponentName(context, MainActivity.class);
                var info = context.getPackageManager().resolveActivity(new Intent().setComponent(component), 0);
                assertNotNull(info);
                var app = new WearAppsActivity.App(component, "Example", info);
                var entries = List.of(app, app, app, app, app, app);
                var header = grid.getView(0, null, list);
                assertTrue(visible(header, "Loading apps…"));
                grid.submit(entries, entries, true);
                assertTrue(visible(header, "Quick controls"));
                assertTrue(visible(header, "Recent apps"));
                assertFalse(visible(header, "Loading apps…"));
                assertEquals(5, grid.getCount());
                var labelled = activity.new Header(true);
                labelled.bind(true, null);
                assertTrue(visible(labelled, "Quick controls"));
                assertTrue(visible(labelled, "Recent apps"));
                for (int position = 1; position <= 2; position++) {
                    var row = (ViewGroup) grid.getView(position, null, list);
                    assertEquals(3, row.getChildCount());
                    assertEquals(3, grid.getItem(position).size());
                }
                grid.submit(List.of(), entries, false);
                assertEquals(3, grid.getCount());
                assertTrue(visible(header, "Quick controls"));
                assertFalse(visible(header, "Recent apps"));
                grid.submit(List.of(), List.of(), false);
                assertTrue(visible(header, context.getString(R.string.wear_apps_empty)));
                assertTrue(visible(header, "Quick controls"));
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    private static boolean visible(View parent, String label) {
        var views = new ArrayList<View>();
        parent.findViewsWithText(views, label, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION | View.FIND_VIEWS_WITH_TEXT);
        for (var view : views) {
            if (view.getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }
}
