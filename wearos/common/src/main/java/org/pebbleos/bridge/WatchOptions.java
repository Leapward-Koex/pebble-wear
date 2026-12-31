package org.pebbleos.bridge;

/** Settings and actions sent to a selected watch over Wear Data Layer. */
public final class WatchOptions {
    public static final String CAPABILITY = "pebble_watch_options";
    public static final String PATH = "/pebble/options/v1";
    public static final String COMMAND = "command";
    public static final String WATCH_VERSION_CODE = "watchVersionCode";
    public static final String WATCH_VERSION_NAME = "watchVersionName";
    public static final String STAGED_VERSION_CODE = "stagedVersionCode";
    public static final String REVIEW_UPDATE = "reviewUpdate";
    public static final String RUNTIME_STATE = "runtimeState";
    public static final String GESTURE_UP = "gestureUp";
    public static final String GESTURE_DOWN = "gestureDown";
    public static final String DEFAULT_GESTURE_UP = "apps";
    public static final String DEFAULT_GESTURE_DOWN = "holdBack";
    public static final String LAUNCHER_LAYOUT = "launcherLayout";
    public static final String LAUNCHER_GRID = "grid";
    public static final String LAUNCHER_LIST = "list";
    public static final String DEFAULT_LAUNCHER_LAYOUT = LAUNCHER_GRID;
    public static final String FREQUENT_APPS = "frequentApps";
    public static final boolean DEFAULT_FREQUENT_APPS = true;
    public static final String APPEARANCE = "appearance";
    public static final String ACTIVE_FACE = "activeFace";
    public static final String PROFILES = "profiles";
    public static final String PANEL_SIZE = "panelSize";
    public static final int MAX_PROFILES = 64;
    public static final String TOUCH_ONLY = "touchOnly";
    public static final boolean DEFAULT_TOUCH_ONLY = false;
    public static final String DISPLAY = "renderMode";
    public static final String SCALING = "scaling";
    public static final String COLOUR = "colour";
    public static final String SPACING = "spacing";
    public static final String SPACING_LIMIT = "spacingLimit";
    public static final String GRID_COLOUR = "gridColour";
    public static final String GRID_OPACITY = "gridOpacity";
    public static final String DEFAULT_SCALING = "area";
    public static final String DEFAULT_COLOUR = "paper";
    public static final int DEFAULT_SPACING = 6;
    public static final int MAX_SPACING = 50;
    public static final int DEFAULT_GRID_COLOUR = 0xff1e2121;
    public static final int DEFAULT_GRID_OPACITY = 100;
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
    public static final String RUNNING_APPS = "runningApps";
    public static final String ACTIVE_APP = "activeApp";
    public static final String ADAPTIVE_SLEEP = "adaptiveSleep";
    public static final String ADAPTIVE_MOTION = "adaptiveMotion";
    public static final boolean DEFAULT_ADAPTIVE_MOTION = true;
    public static final int MAX_RUNNING_APPS = 24;
    public static final String CONNECTION = "phone";
    public static final String REVIEW_PERMISSIONS = "reviewPermissions";
    public static final String CRASH_REPORTS = "crashReports";
    public static final String CURRENT_LOG = "currentLog";
    public static final String CLEAR_CRASH_REPORTS = "clearCrashReports";
    public static final int REPORT_COUNT = 3;
    public static final int REPORT_BYTES = 20 * 1024;
    public static final String DEFAULT_DISPLAY = "smooth";

    public static boolean validGesture(String value) {
        return "apps".equals(value) || "holdBack".equals(value) || "holdUp".equals(value)
                || "holdSelect".equals(value) || "holdDown".equals(value) || "menu".equals(value)
                || "none".equals(value);
    }

    public static boolean validDisplay(String value) {
        return "saver".equals(value) || "balanced".equals(value) || "smooth".equals(value);
    }

    public static boolean validLauncherLayout(String value) {
        return LAUNCHER_GRID.equals(value) || LAUNCHER_LIST.equals(value);
    }

    public static boolean validScaling(String value) {
        return "area".equals(value) || "nearest".equals(value) || "full".equals(value) ||
                "inset".equals(value) || "double".equals(value) || "triple".equals(value);
    }

    public static boolean validColour(String value) {
        return "raw".equals(value) || "sunlight".equals(value) || "paper".equals(value) || "mono".equals(value);
    }

    public static boolean validSpacing(int value) {
        return value >= 0 && value <= MAX_SPACING;
    }

    public static boolean validGridColour(int value) {
        return (value >>> 24) == 0xff;
    }

    public static boolean validGridOpacity(int value) {
        return value >= 0 && value <= 100;
    }

    /** Watch preferences and backups share the same per-face format. */
    public record DisplayProfile(String scaling, String colour, int spacing, int gridColour, int gridOpacity) {
        public DisplayProfile {
            if (!validScaling(scaling) || !validColour(colour) || !validSpacing(spacing)
                    || !validGridColour(gridColour) || !validGridOpacity(gridOpacity)) {
                throw new IllegalArgumentException("Invalid display style");
            }
        }

        public String encode() {
            return scaling + "," + colour + "," + spacing + "," + gridColour + "," + gridOpacity;
        }

        public static DisplayProfile parse(String value) {
            String[] fields = value.split(",", 6);
            if (fields.length != 3 && fields.length != 5) return null;
            try {
                return new DisplayProfile(fields[0], fields[1], Integer.parseInt(fields[2]),
                        fields.length == 3 ? DEFAULT_GRID_COLOUR : Integer.parseInt(fields[3]),
                        fields.length == 3 ? DEFAULT_GRID_OPACITY : Integer.parseInt(fields[4]));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
    }

    public static boolean validAodMode(String value) {
        return AOD_MINIMAL.equals(value) || AOD_PEBBLE.equals(value) || AOD_OFF.equals(value);
    }

    private WatchOptions() {}
}
