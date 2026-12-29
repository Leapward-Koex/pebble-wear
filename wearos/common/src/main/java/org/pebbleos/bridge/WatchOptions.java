package org.pebbleos.bridge;

/** Settings and actions sent to a selected watch over Wear Data Layer. */
public final class WatchOptions {
    public static final String CAPABILITY = "pebble_watch_options";
    public static final String PATH = "/pebble/options/v1";
    public static final String COMMAND = "command";
    public static final String DISPLAY = "renderMode";
    public static final String AOD_MODE = "aodMode";
    public static final String AOD_DATE = "aodDate";
    public static final String AOD_BATTERY = "aodBattery";
    public static final String AOD_MINIMAL = "minimal";
    public static final String AOD_PEBBLE = "pebble";
    public static final String AOD_OFF = "off";
    public static final String DEFAULT_AOD_MODE = AOD_MINIMAL;
    public static final boolean DEFAULT_AOD_DATE = true;
    public static final boolean DEFAULT_AOD_BATTERY = false;
    public static final String KEEP_RUNNING = "keepRunning";
    public static final String CONNECTION = "phone";
    public static final String REVIEW_PERMISSIONS = "reviewPermissions";
    public static final String DEFAULT_DISPLAY = "smooth";

    public static boolean validDisplay(String value) {
        return "saver".equals(value) || "balanced".equals(value) || "smooth".equals(value);
    }

    public static boolean validAodMode(String value) {
        return AOD_MINIMAL.equals(value) || AOD_PEBBLE.equals(value) || AOD_OFF.equals(value);
    }

    private WatchOptions() {}
}
