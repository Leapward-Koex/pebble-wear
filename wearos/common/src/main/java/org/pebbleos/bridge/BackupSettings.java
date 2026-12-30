package org.pebbleos.bridge;

import java.io.*;
import java.util.*;

/** Only portable watch preferences belong in backups. Device permissions and pairing stay local. */
public final class BackupSettings {
    private static final String PROFILE = "profile.";
    private static final Set<String> FLAGS = new HashSet<>(Arrays.asList(WatchOptions.TOUCH_ONLY, WatchOptions.AOD_DATE,
            WatchOptions.AOD_BATTERY, WatchOptions.KEEP_RUNNING, WatchOptions.ADAPTIVE_SLEEP,
            WatchOptions.FREQUENT_APPS, WatchOptions.ADAPTIVE_MOTION, AlertOptions.RAISE, AlertOptions.DND,
            AlertOptions.DISMISS));
    private static final Set<String> STYLES = new HashSet<>(Arrays.asList(WatchOptions.DISPLAY, WatchOptions.GESTURE_UP,
            WatchOptions.GESTURE_DOWN, WatchOptions.SCALING, WatchOptions.COLOUR, WatchOptions.AOD_MODE,
            WatchOptions.LAUNCHER_LAYOUT, AmbientStyle.KEY, AlertOptions.MODE, AlertOptions.VIBRATION));
    private static final Set<String> INTEGERS = new HashSet<>(Arrays.asList(WatchOptions.SPACING,
            WatchOptions.GRID_COLOUR, WatchOptions.GRID_OPACITY));
    private static final Set<String> APP_LISTS = new HashSet<>(Arrays.asList(WatchOptions.RUNNING_APPS,
            AlertOptions.WEAR_APPS));

    private BackupSettings() {}

    public static boolean portable(String key) {
        return FLAGS.contains(key) || STYLES.contains(key) || INTEGERS.contains(key)
                || APP_LISTS.contains(key) || key.startsWith(PROFILE);
    }

    private static int appLimit(String key) {
        return AlertOptions.WEAR_APPS.equals(key) ? AlertOptions.MAX_APPS : WatchOptions.MAX_RUNNING_APPS;
    }

    public static byte[] encode(Map<String, ?> preferences) throws IOException {
        var keys = new TreeSet<>(preferences.keySet());
        keys.removeIf(key -> !portable(key));
        var bytes = new ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeInt(keys.size());
            for (String key : keys) {
                output.writeUTF(key);
                Object value = preferences.get(key);
                if (APP_LISTS.contains(key)) {
                    if (!(value instanceof Set<?> names) || names.size() > appLimit(key)) {
                        throw invalid();
                    }
                    output.writeInt(names.size());
                    for (Object name : names) {
                        if (!(name instanceof String text)) {
                            throw invalid();
                        }
                        output.writeUTF(text);
                    }
                } else if (FLAGS.contains(key) && value instanceof Boolean flag) {
                    output.writeBoolean(flag);
                } else if (INTEGERS.contains(key) && value instanceof Integer number) {
                    output.writeInt(number);
                } else if (value instanceof String text && !FLAGS.contains(key) && !INTEGERS.contains(key)) {
                    output.writeUTF(text);
                } else {
                    throw invalid();
                }
            }
        }
        byte[] encoded = bytes.toByteArray();
        decode(encoded);
        return encoded;
    }

    public static Map<String, Object> decode(byte[] encoded) throws IOException {
        Map<String, Object> result = new HashMap<>();
        int profiles = 0;
        try (var input = new DataInputStream(new ByteArrayInputStream(encoded))) {
            int count = input.readInt();
            if (count < 0 || count > WatchOptions.MAX_PROFILES + STYLES.size() + FLAGS.size()
                    + INTEGERS.size() + APP_LISTS.size()) {
                throw invalid();
            }
            for (int index = 0; index < count; index++) {
                String key = input.readUTF();
                if (!portable(key) || result.containsKey(key)) {
                    throw invalid();
                }
                if (APP_LISTS.contains(key)) {
                    int size = input.readInt();
                    if (size < 0 || size > appLimit(key)) {
                        throw invalid();
                    }
                    Set<String> names = new LinkedHashSet<>();
                    for (int position = 0; position < size; position++) {
                        String name = input.readUTF();
                        boolean valid = AlertOptions.WEAR_APPS.equals(key)
                                ? AlertOptions.validName(name) : validName(name);
                        if (!valid || !names.add(name)) {
                            throw invalid();
                        }
                    }
                    result.put(key, names);
                } else if (FLAGS.contains(key)) {
                    int flag = input.readUnsignedByte();
                    if (flag > 1) {
                        throw invalid();
                    }
                    result.put(key, flag == 1);
                } else if (INTEGERS.contains(key)) {
                    int number = input.readInt();
                    if (!validInteger(key, number)) {
                        throw invalid();
                    }
                    result.put(key, number);
                } else {
                    String value = input.readUTF();
                    if (key.startsWith(PROFILE)) {
                        if (++profiles > WatchOptions.MAX_PROFILES || !validName(key.substring(PROFILE.length()))
                                || WatchOptions.DisplayProfile.parse(value) == null) {
                            throw invalid();
                        }
                    } else if (!validStyle(key, value)) {
                        throw invalid();
                    }
                    result.put(key, value);
                }
            }
            if (input.read() != -1) {
                throw invalid();
            }
        } catch (EOFException | UTFDataFormatException malformed) {
            throw invalid();
        }
        return result;
    }

    private static boolean validStyle(String key, String value) {
        return switch (key) {
            case WatchOptions.DISPLAY -> WatchOptions.validDisplay(value);
            case WatchOptions.LAUNCHER_LAYOUT -> WatchOptions.validLauncherLayout(value);
            case WatchOptions.GESTURE_UP, WatchOptions.GESTURE_DOWN -> WatchOptions.validGesture(value);
            case WatchOptions.SCALING -> WatchOptions.validScaling(value);
            case WatchOptions.COLOUR -> WatchOptions.validColour(value);
            case WatchOptions.AOD_MODE -> WatchOptions.validAodMode(value);
            case AlertOptions.MODE -> AlertOptions.validMode(value);
            case AlertOptions.VIBRATION -> AlertOptions.validVibration(value);
            case AmbientStyle.KEY -> AmbientStyle.valid(value);
            default -> false;
        };
    }

    private static boolean validInteger(String key, int value) {
        return switch (key) {
            case WatchOptions.SPACING -> WatchOptions.validSpacing(value);
            case WatchOptions.GRID_COLOUR -> WatchOptions.validGridColour(value);
            case WatchOptions.GRID_OPACITY -> WatchOptions.validGridOpacity(value);
            default -> false;
        };
    }

    private static boolean validName(String name) {
        return !name.trim().isEmpty() && name.length() <= 128
                && name.codePoints().noneMatch(code -> Character.isISOControl(code)
                        || Character.getType(code) == Character.SURROGATE || code == 0xfffe || code == 0xffff);
    }

    private static IOException invalid() {
        return new IOException("Backup contains invalid watch settings.");
    }
}
