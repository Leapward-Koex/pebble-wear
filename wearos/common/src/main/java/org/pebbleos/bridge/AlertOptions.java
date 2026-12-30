package org.pebbleos.bridge;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** The official app owns incoming Pebble messages. These settings only affect their Pebble copy. */
public final class AlertOptions {
    public static final String MODE = "alertMode";
    public static final String VIBRATION = "alertVibration";
    public static final String RAISE = "alertRaise";
    public static final String DND = "alertDnd";
    public static final String DISMISS = "alertDismiss";
    public static final String WEAR_APPS = "alertWearApps";
    public static final String RECENT = "alertRecent";
    public static final String DEMO = "alertDemo";
    public static final String MESSAGE = "alertResult";
    public static final String PEBBLE = "pebble";
    public static final String WEAR = "wear";
    public static final String HYBRID = "hybrid";
    public static final String OFF = "off";
    public static final int MAX_APPS = 32;
    // The Pebble Timeline AppName field has a 40-byte UTF-8 limit.
    static final int MAX_NAME_BYTES = 40;

    private AlertOptions() {}

    public static boolean validMode(String value) {
        return PEBBLE.equals(value) || WEAR.equals(value) || HYBRID.equals(value);
    }

    public static boolean validVibration(String value) {
        return PEBBLE.equals(value) || WEAR.equals(value) || OFF.equals(value);
    }

    public static boolean validName(String name) {
        return name != null && !name.isEmpty() && name.length() <= MAX_NAME_BYTES
                && name.getBytes(StandardCharsets.UTF_8).length <= MAX_NAME_BYTES && name.equals(name.trim())
                && name.codePoints().noneMatch(c -> Character.isISOControl(c) ||
                        Character.getType(c) == Character.SURROGATE || c == 0xfffe || c == 0xffff);
    }

    public enum Route { PEBBLE_NOW, ON_RAISE, NATIVE, QUIET }

    public record Settings(String mode, String vibration, boolean raise, boolean dnd, boolean dismiss,
                           Set<String> wearApps) {
        public Settings {
            if (!validMode(mode) || !validVibration(vibration) || wearApps == null
                    || wearApps.size() > MAX_APPS || !wearApps.stream().allMatch(AlertOptions::validName)) {
                throw new IllegalArgumentException("Invalid notification settings");
            }
            wearApps = Collections.unmodifiableSet(new LinkedHashSet<>(wearApps));
        }

        public Route route(String source, boolean foreground, boolean sleeping, boolean interrupted) {
            if (dnd && interrupted) return Route.QUIET;
            if (WEAR.equals(mode) || (HYBRID.equals(mode) && (!foreground || sleeping))
                    || (!source.isEmpty() && wearApps.stream().anyMatch(source::equalsIgnoreCase))) {
                return Route.NATIVE;
            }
            return raise && sleeping ? Route.ON_RAISE : Route.PEBBLE_NOW;
        }

        public boolean pebbleVibration() {
            return PEBBLE.equals(vibration);
        }
    }
}
