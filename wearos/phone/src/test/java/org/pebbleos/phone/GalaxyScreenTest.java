package org.pebbleos.phone;

import java.util.List;
import org.junit.Test;
import org.pebbleos.phone.GalaxyScreen.Node;
import org.pebbleos.phone.GalaxyScreen.Step;
import static org.junit.Assert.*;
import static org.pebbleos.phone.GalaxyScreen.*;
import static org.pebbleos.phone.GalaxyScreen.Kind.*;

public class GalaxyScreenTest {
    private static final String WEARABLE = "com.samsung.android.app.watchmanager";
    private static final String WATCH7 = "com.samsung.wearable.watch7plugin";

    private static Node layout(int id, Node... children) {
        return new Node(id, WATCH7, "android.widget.LinearLayout", "", "",
                true, false, false, false, false, List.of(children));
    }

    private static Node text(int id, String value) {
        return new Node(id, WATCH7, "android.widget.TextView", value, "",
                true, false, false, false, false, List.of());
    }

    private static Node link(int id, String value) {
        return new Node(id, WATCH7, "android.widget.LinearLayout", "", "",
                true, true, false, false, false, List.of(text(id + 1, value)));
    }

    private static Node toggle(int id, String description, boolean on) {
        return new Node(id, WATCH7, "android.widget.Switch", on ? "On" : "Off", description,
                true, true, true, on, false, List.of());
    }

    private static Node list(int id, boolean scroll, Node... rows) {
        return new Node(id, WATCH7, "androidx.recyclerview.widget.RecyclerView", "", "",
                true, false, false, false, scroll, List.of(rows));
    }

    private static Node apps(Node... rows) {
        return layout(0, text(1, "App notifications"), list(2, true, rows));
    }

    private static Step disable(Node screen) { return inspect(screen, "Maps", false, true); }

    @Test public void allowlistRequiresAnExactSamsungPackageInEverySubtree() {
        assertTrue(isSamsung(WEARABLE));
        assertTrue(isSamsung(WATCH7));
        assertFalse(isSamsung(null));
        for (String pkg : List.of("", "android", WATCH7 + ".other", WEARABLE + "stub", "com.samsung.android.waterplugin")) {
            assertFalse(isSamsung(pkg));
            var overlay = new Node(8, pkg, "android.view.View", "", "",
                    true, false, false, false, false, List.of());
            assertEquals(UNKNOWN, disable(apps(toggle(3, "Maps", true), overlay)).kind());
        }
    }

    @Test public void blocksBulkActionsAndInvalidNamesButAllowsOrdinaryAppNames() {
        assertFalse(validLabel(null));
        for (String unsafe : List.of("", " ", "\u00a0", " Mail", "Mail ", "a\nb", "a\tb", "Ma\u202eps",
                "All", "ALL Apps", "Select all", "Allow notifications from all apps", "Turn on for new apps",
                "App notifications", "Notifications", "Switch", "a".repeat(101))) {
            assertFalse(unsafe, validLabel(unsafe));
            assertEquals(UNKNOWN, inspect(apps(toggle(3, unsafe, true)), unsafe, false, true).kind());
        }
        assertTrue(validLabel("AllTrails"));
        assertTrue(validLabel("Google Maps"));
        assertTrue(validLabel("メッセージ"));
        assertTrue(validLabel("a".repeat(100)));
    }

    @Test public void navigationNeedsAnchorsAnExactClickableLinkAndPermission() {
        var home = new Node(0, WEARABLE, "android.view.ViewGroup", "", "",
                true, false, false, false, false, List.of(text(1, "Watch faces"), link(2, "Watch settings")));
        var settings = layout(0, text(1, "Watch settings"), link(2, "Notifications"), link(4, "Display"));
        var alerts = layout(0, text(1, "Notifications"), link(2, "App notifications"));
        assertEquals(new Step(WATCH_SETTINGS, 2), disable(home));
        assertEquals(new Step(NOTIFICATIONS, 2), disable(settings));
        assertEquals(new Step(APP_NOTIFICATIONS, 2), disable(alerts));
        for (Node screen : List.of(home, settings, alerts)) {
            assertEquals(UNKNOWN, inspect(screen, "Maps", false, false).kind());
        }
        assertEquals(UNKNOWN, disable(layout(0, link(1, "Watch settings"))).kind());
        assertEquals(UNKNOWN, disable(layout(0, text(1, "Notifications"), link(2, "App notifications test"))).kind());
        assertEquals(UNKNOWN, disable(layout(0, text(1, "Notifications"), toggle(2, "App notifications", true))).kind());
        assertEquals(AMBIGUOUS, disable(layout(0, text(1, "Notifications"), link(2, "App notifications"),
                link(4, "App notifications"))).kind());
    }

    @Test public void recognisesExactAppWithinSingleRowAndReadsBothStates() {
        var screen = apps(layout(3, text(4, "Google Maps"), toggle(5, "", false)),
                layout(6, layout(7, text(8, "Maps")), toggle(9, "Maps", true)));
        assertEquals(new Step(CHANGE, 9), inspect(screen, "Maps", false, false));
        assertEquals(new Step(ALREADY, -1), inspect(screen, "Maps", true, false));
        assertEquals(new Step(ALREADY, -1), inspect(screen, "Google Maps", false, true));
        assertEquals(new Step(CHANGE, 5), inspect(screen, "Google Maps", true, true));
        assertEquals(new Step(SCROLL, 2), inspect(screen, "Map", false, true));
        assertEquals(new Step(SCROLL, 2), inspect(screen, "maps", false, true));
        var parent = new Node(3, WATCH7, "android.view.ViewGroup", "", "",
                true, true, true, true, false, List.of(text(4, "Maps")));
        assertEquals(new Step(CHANGE, 3), disable(apps(parent)));
    }

    @Test public void scrollsOnlyAnIdentifiedAppListAndNeverBulkRows() {
        var row = layout(4, text(5, "Mail"), toggle(6, "", true));
        assertEquals(new Step(SCROLL, 2), disable(apps(toggle(3, "All apps", true), row)));
        assertEquals(new Step(ABSENT, -1), disable(layout(0, text(1, "App notifications"), list(2, false, row))));
        assertEquals(UNKNOWN, disable(apps(toggle(3, "All apps", true))).kind());
        assertEquals(UNKNOWN, disable(layout(0, list(2, true, toggle(3, "Maps", true)))).kind());
        assertEquals(UNKNOWN, disable(layout(0, text(1, "Notifications"), list(2, true, row))).kind());
        var pager = new Node(2, WATCH7, "android.widget.HorizontalScrollView", "", "",
                true, false, false, false, true, List.of(row));
        assertEquals(UNKNOWN, disable(layout(0, text(1, "App notifications"), pager)).kind());
        assertEquals(AMBIGUOUS, disable(layout(0, text(1, "App notifications"),
                list(2, true, row), list(7, true, toggle(8, "Music", true)))).kind());
    }

    @Test public void refusesAnUnrelatedSwitchInABroadContainerOrExtraClickableContent() {
        Node nested = toggle(10, "", true);
        for (int i = 9; i > 4; i--) nested = layout(i, nested);
        assertEquals(AMBIGUOUS, disable(apps(layout(3, text(4, "Maps"), nested))).kind());
        assertEquals(AMBIGUOUS, disable(apps(layout(3, link(4, "Maps"), toggle(6, "", true)))).kind());
        assertEquals(AMBIGUOUS, disable(apps(toggle(3, "Maps", false), text(4, "Maps"))).kind());
    }

    @Test public void rejectsAmbiguousRowsAndNeverBorrowsANeighbouringSwitch() {
        var disabled = new Node(5, WATCH7, "android.widget.Switch", "", "",
                false, true, true, true, false, List.of());
        var passive = new Node(5, WATCH7, "android.widget.Switch", "", "",
                true, false, true, true, false, List.of());
        var checkbox = new Node(5, WATCH7, "android.widget.CheckBox", "", "",
                true, true, true, true, false, List.of());
        for (Node screen : List.of(
                apps(toggle(3, "Maps", true), toggle(4, "Maps", false)),
                apps(text(3, "Maps"), toggle(4, "", true)),
                apps(layout(3, text(4, "Maps"), text(5, "Mail"), toggle(6, "", true))),
                apps(layout(3, text(4, "Maps"), toggle(5, "", true), toggle(6, "", false))),
                apps(layout(3, text(4, "Maps"), disabled)),
                apps(layout(3, text(4, "Maps"), passive)),
                apps(layout(3, text(4, "Maps"), checkbox)),
                apps(layout(3, text(4, "Maps"), toggle(5, "All apps", true))))) {
            assertEquals(new Step(AMBIGUOUS, -1), disable(screen));
        }
    }

    @Test public void switchPreferenceCanDelegateClicksToItsOwnRowOnly() {
        var control = new Node(5, WATCH7, "android.widget.Switch", "", "",
                true, false, true, true, false, List.of());
        var row = new Node(3, WATCH7, "android.widget.LinearLayout", "", "",
                true, true, false, false, false, List.of(text(4, "Maps"), control));
        assertEquals(new Step(CHANGE, 3), disable(apps(row)));
        assertEquals(AMBIGUOUS, disable(apps(layout(3, text(4, "Maps"), control))).kind());
    }

    @Test public void dialogsSearchAndStaleIdsStopWithoutAction() {
        for (String type : List.of("android.app.AlertDialog", "android.widget.EditText", "android.widget.PopupWindow")) {
            var view = new Node(4, WATCH7, type, "", "", true, false, false, false, false, List.of());
            assertEquals(UNKNOWN, disable(apps(toggle(3, "Maps", true), view)).kind());
        }
        assertEquals(UNKNOWN, disable(apps(toggle(3, "Maps", true), link(4, "Cancel"))).kind());
        assertEquals(UNKNOWN, disable(apps(toggle(3, "Maps", true), text(3, "Other"))).kind());
    }
}
