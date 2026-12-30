package org.pebbleos.phone;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Recognise a single visible Galaxy Wearable window. Never act on coordinates or partial names. */
public final class GalaxyScreen {
    public record Node(int id, String pkg, String type, String text, String description,
                       boolean enabled, boolean clickable, boolean checkable, boolean checked,
                       boolean scrollable, List<Node> children) {
        private boolean named(String label) {
            return label.equals(text) || label.equals(description);
        }

        private boolean appList() {
            return type.endsWith("RecyclerView") || type.endsWith("ListView") || type.equals("android.widget.ScrollView");
        }

        private boolean list() {
            return scrollable || appList();
        }
    }

    public enum Kind {
        UNKNOWN, WATCH_SETTINGS, NOTIFICATIONS, APP_NOTIFICATIONS, SCROLL, CHANGE, ALREADY, AMBIGUOUS, ABSENT
    }

    public record Step(Kind kind, int id) {}

    private static final Step UNKNOWN = new Step(Kind.UNKNOWN, -1);
    private static final Step AMBIGUOUS = new Step(Kind.AMBIGUOUS, -1);
    private static final String WATCH = "Watch settings", ALERTS = "Notifications", APPS = "App notifications";
    private static final Pattern RESERVED = Pattern.compile(
            "all\\b.*|.*\\ball (?:apps|applications|notifications)\\b.*|(?:de|un)?select all.*|"
            + "turn (?:on|off)\\b.*|(?:enable|disable|allow|block|show|hide) all.*|"
            + ".*\\bnotifications?\\b.*|watch settings|(?:allow|block|show|hide) new apps|"
            + "most recent|most frequent|new apps|on|off|switch|ok|cancel|apply|save|confirm");

    private final List<Node> nodes = new ArrayList<>();
    private final Map<Integer, Node> parents = new HashMap<>();

    private GalaxyScreen() {}

    public static boolean isSamsung(String pkg) {
        return "com.samsung.android.app.watchmanager".equals(pkg)
                || "com.samsung.wearable.watch7plugin".equals(pkg);
    }

    public static boolean validLabel(String label) {
        if (label == null || label.isEmpty() || label.length() > 100
                || Character.isSpaceChar(label.charAt(0)) || Character.isSpaceChar(label.charAt(label.length() - 1))
                || label.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.SURROGATE || c == 0x2028 || c == 0x2029)) return false;
        return !RESERVED.matcher(label.toLowerCase(Locale.ROOT)).matches();
    }

    public static Step inspect(Node root, String label, boolean desired, boolean navigate) {
        GalaxyScreen screen = new GalaxyScreen();
        if (!validLabel(label) || !screen.index(root, null)) return UNKNOWN;
        if (screen.heading(APPS)) return screen.apps(label, desired);
        if (!navigate) return UNKNOWN;
        if (screen.heading(ALERTS)) return screen.open(APPS, Kind.APP_NOTIFICATIONS);
        if (screen.heading(WATCH)) return screen.open(ALERTS, Kind.NOTIFICATIONS);
        if (screen.has("Watch faces", "Apps screen", "Quick panel", "Find My Watch", "Galaxy Watch7")) {
            return screen.open(WATCH, Kind.WATCH_SETTINGS);
        }
        return UNKNOWN;
    }

    private boolean index(Node node, Node parent) {
        if (node == null || !isSamsung(node.pkg) || node.id < 0 || parents.containsKey(node.id)
                || node.type == null || node.children == null || node.type.contains("Dialog")
                || node.type.endsWith("EditText") || node.type.contains("PopupWindow")) return false;
        if (node.named("Cancel") || node.named("OK") || node.named("Confirm") || node.named("Allow")
                || node.named("Turn on") || node.named("Turn off")) return false;
        nodes.add(node);
        parents.put(node.id, parent);
        for (Node child : node.children) if (!index(child, node)) return false;
        return true;
    }

    private boolean has(String... labels) {
        for (Node node : nodes) for (String label : labels) if (node.named(label)) return true;
        return false;
    }

    private Node parent(Node node) { return parents.get(node.id); }

    private boolean heading(String title) {
        for (Node node : nodes) {
            if (!node.enabled || !node.named(title)) continue;
            Node current = node;
            while (current != null && !current.clickable && !current.checkable && !current.list()) {
                current = parent(current);
            }
            if (current == null) return true;
        }
        return false;
    }

    private Step open(String title, Kind kind) {
        Node target = null;
        for (Node node : nodes) {
            if (!node.named(title)) continue;
            // A standard preference has a text label inside a clickable row.
            Node row = node;
            for (int depth = 0; row != null && !row.clickable; depth++) {
                if (depth == 3 || row.list() || row.checkable || !row.enabled) return UNKNOWN;
                row = parent(row);
            }
            if (row == null || row.list() || !row.enabled || parent(row) == null || !plainLink(row)) return UNKNOWN;
            if (target != null && target != row) return AMBIGUOUS;
            target = row;
        }
        return target == null ? UNKNOWN : new Step(kind, target.id);
    }

    private static boolean plainLink(Node node) {
        if (node.checkable || node.list()) return false;
        for (Node child : node.children) if (child.clickable || !plainLink(child)) return false;
        return true;
    }

    private Step apps(String label, boolean desired) {
        Node list = null;
        SwitchRow match = null;
        int occurrences = 0;
        for (Node node : nodes) {
            if (node.named(label)) occurrences++;
            if (!node.appList() || !node.enabled) continue;
            // A row may have nested labels and icons. Never join two separate list children.
            for (Node item : node.children) {
                SwitchRow row = new SwitchRow();
                if (!row.read(item, 0) || row.control == null || row.label == null) continue;
                // Android SwitchPreference often delegates the click to its containing row.
                // Only accept the direct list item when it has a single, unambiguous switch.
                row.click = row.control.clickable ? row.control : item;
                if (!row.click.clickable) continue;
                if (list != null && node != list) return AMBIGUOUS;
                list = node;
                if (row.label.equals(label)) {
                    if (match != null) return AMBIGUOUS;
                    match = row;
                }
            }
        }
        if (occurrences > 0) {
            if (match == null || match.occurrences != occurrences) return AMBIGUOUS;
            return match.control.checked == desired ? new Step(Kind.ALREADY, -1)
                    : new Step(Kind.CHANGE, match.click.id);
        }
        if (list == null) return UNKNOWN;
        return list.scrollable ? new Step(Kind.SCROLL, list.id) : new Step(Kind.ABSENT, -1);
    }

    private static final class SwitchRow {
        private Node control, click;
        private String label;
        private int size, occurrences;

        private boolean read(Node node, int depth) {
            if (++size > 16 || depth > 4 || node.list() || !node.enabled) return false;
            if (node.checkable) {
                boolean toggle = node.type.endsWith("Switch") || node.type.endsWith("SwitchCompat")
                        || node.type.endsWith("ToggleButton");
                boolean parent = depth == 0 && !node.children.isEmpty()
                        && (node.type.endsWith("Layout") || node.type.endsWith("ViewGroup")
                        || node.type.equals("android.view.View"));
                if (control != null || (!toggle && !parent)) return false;
                control = node;
            } else if (depth > 0 && node.clickable) return false;
            if (!accept(node.text) || !accept(node.description)) return false;
            if (label != null && node.named(label)) occurrences++;
            for (Node child : node.children) if (!read(child, depth + 1)) return false;
            return true;
        }

        private boolean accept(String text) {
            if (text == null || text.isEmpty() || text.equalsIgnoreCase("On") || text.equalsIgnoreCase("Off")
                    || text.equalsIgnoreCase("Switch")) return true;
            if (!validLabel(text) || (label != null && !text.equals(label))) return false;
            label = text;
            return true;
        }
    }
}
