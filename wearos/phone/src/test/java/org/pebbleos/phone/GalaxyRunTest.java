package org.pebbleos.phone;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.pebbleos.phone.GalaxyScreen.Node;
import static org.junit.Assert.*;
import static org.pebbleos.phone.GalaxyRun.*;
import static org.pebbleos.phone.GalaxyRun.Mode.*;
import static org.pebbleos.phone.GalaxyRun.Outcome.*;
import static org.pebbleos.phone.GalaxyRun.Stop.*;

public final class GalaxyRunTest {
    private static final String PKG = "com.samsung.wearable.watch7plugin";
    private final List<Integer> clicks = new ArrayList<>();
    private long now;

    private static Node header(int id, String text, boolean link) {
        return new Node(id, PKG, "TextView", text, "", true, link, false, false, false, List.of());
    }
    private static Node screen(Node... nodes) {
        return new Node(0, PKG, "LinearLayout", "", "", true, false, false, false, false, List.of(nodes));
    }
    private static Node row(int id, String name, boolean enabled) {
        return new Node(id, PKG, "android.widget.Switch", name, "", true, true, true, enabled, false, List.of());
    }
    private static Node apps(Node... rows) {
        return screen(header(1, "App notifications", false),
                new Node(2, PKG, "RecyclerView", "", "", true, false, false, false, true, List.of(rows)));
    }
    private Stop step(GalaxyRun run, Node tree) {
        now += 400;
        return run.advance(tree, 1, now, (id, scroll) -> clicks.add(scroll ? -id : id));
    }
    private Stop stable(GalaxyRun run, Node tree) {
        step(run, tree);
        return step(run, tree);
    }
    private GalaxyRun run(Mode mode, String... apps) { return new GalaxyRun(apps, mode, now); }

    @Test public void checkOnlyNavigatesAndScrollsButNeverChangesASwitch() {
        var run = run(CHECK, "Mail", "Maps");
        stable(run, screen(header(3, "Watch faces", true), header(4, "Watch settings", true)));
        stable(run, screen(header(1, "Watch settings", false), header(5, "Notifications", true)));
        stable(run, screen(header(1, "Notifications", false), header(6, "App notifications", true)));
        stable(run, apps(row(7, "Mail", true)));
        assertEquals(COMPLETE, stable(run, apps(row(7, "Maps", false))));
        assertEquals(List.of(4, 5, 6, -2), clicks);
        assertArrayEquals(new Outcome[]{ON, OFF}, run.outcomes());
    }

    @Test public void changesOnlyApprovedRowsAndWaitsForReadback() {
        var run = run(DISABLE, "Maps", "Mail");
        Node before = apps(row(3, "Store", true), row(4, "Maps", false), row(5, "Mail", true));
        assertEquals(RUNNING, stable(run, before));
        assertArrayEquals(new Outcome[]{OFF, Outcome.UNVERIFIED}, run.outcomes());
        assertEquals(RUNNING, stable(run, before));
        assertEquals(List.of(5), clicks);
        Node after = apps(row(3, "Store", true), row(4, "Maps", false), row(5, "Mail", false));
        assertEquals(COMPLETE, stable(run, after));
        assertArrayEquals(new Outcome[]{OFF, CHANGED}, run.outcomes());
        assertEquals(COMPLETE, stable(run, before));
        assertEquals(List.of(5), clicks);
    }

    @Test public void restoreRecognisesOnAndDoesNotToggleItBack() {
        var run = run(RESTORE, "Maps", "Mail");
        stable(run, apps(row(4, "Maps", true), row(5, "Mail", false)));
        assertEquals(COMPLETE, stable(run, apps(row(4, "Maps", true), row(5, "Mail", true))));
        assertArrayEquals(new Outcome[]{ON, CHANGED}, run.outcomes());
        assertEquals(List.of(5), clicks);
    }

    @Test public void oneRestoreCanCoverVerifiedChangesFromMultipleSelections() {
        var run = run(RESTORE, "A", "B", "C", "D", "E", "F", "G", "H", "I");
        Node first = apps(row(3, "A", true), row(4, "B", true), row(5, "C", true), row(6, "D", true),
                row(7, "E", true), row(8, "F", true), row(9, "G", true), row(10, "H", true));
        assertEquals(RUNNING, stable(run, first));
        assertEquals(List.of(-2), clicks);
        assertEquals(RUNNING, stable(run, apps(row(9, "I", false), row(10, "Unrelated", false))));
        assertEquals(COMPLETE, stable(run, apps(row(9, "I", true), row(10, "Unrelated", false))));
        assertEquals(List.of(-2, 9), clicks);
        assertEquals(Outcome.CHANGED, run.outcomes()[8]);
    }

    @Test public void refusesUnstableOrForeignWindowsAndDuplicateNames() {
        var run = run(DISABLE, "Maps");
        Node screen = apps(row(3, "Maps", true));
        step(run, screen);
        run.advance(screen, 2, now, (id, scroll) -> clicks.add(id));
        step(run, null);
        step(run, screen);
        Node foreign = new Node(0, "android", "View", "", "", true, false, false, false, false, List.of());
        assertEquals(LEFT, step(run, foreign));
        assertEquals(LEFT, stable(run, screen));
        assertEquals(AMBIGUOUS, stable(run(DISABLE, "Maps"), apps(row(3, "Maps", true), row(6, "Maps", false))));
        assertTrue(clicks.isEmpty());
    }

    @Test public void changeWithoutReadbackNeverRetriesOrClaimsSuccess() {
        var run = run(DISABLE, "Maps");
        Node before = apps(row(3, "Maps", true));
        stable(run, before);
        now += 5_001;
        assertEquals(Stop.UNVERIFIED, stable(run, before));
        assertEquals(Outcome.UNVERIFIED, run.outcomes()[0]);
        assertEquals(List.of(3), clicks);
    }

    @Test public void unchangedPageStopsScrollingAndTimeoutCannotAct() {
        var run = run(DISABLE, "Maps");
        Node page = apps(row(3, "Music", true));
        stable(run, page);
        assertEquals(NOT_FOUND, stable(run, page));
        assertEquals(List.of(-2), clicks);
        var timeout = run(RESTORE, "Music");
        now += TIMEOUT_MS;
        assertEquals(TIMEOUT, stable(timeout, apps(row(3, "Music", false))));
        assertEquals(List.of(-2), clicks);
    }

    @Test public void rejectsEmptyDuplicateBulkAndOverLimitSelections() {
        assertThrows(IllegalArgumentException.class, () -> run(DISABLE));
        assertThrows(IllegalArgumentException.class, () -> run(DISABLE, "Maps", "maps"));
        assertThrows(IllegalArgumentException.class, () -> run(DISABLE, "All apps"));
        assertThrows(IllegalArgumentException.class, () -> run(DISABLE, "A","B","C","D","E","F","G","H","I"));
    }
}
