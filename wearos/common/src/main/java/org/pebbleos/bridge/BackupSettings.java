package org.pebbleos.bridge;

import java.io.*;
import java.util.*;

/** Only portable watch preferences belong in backups. Device permissions and pairing stay local. */
public final class BackupSettings {
    private static final String PROFILE = "profile.";
    private static final Set<String> FLAGS = new HashSet<>(Arrays.asList(WatchOptions.TOUCH_ONLY, WatchOptions.AOD_DATE,
            WatchOptions.AOD_BATTERY, WatchOptions.KEEP_RUNNING, WatchOptions.ADAPTIVE_SLEEP,
            WatchOptions.FREQUENT_APPS, WatchOptions.ADAPTIVE_MOTION));
    private static final Set<String> STYLES = new HashSet<>(Arrays.asList(WatchOptions.DISPLAY, WatchOptions.GESTURE_UP,
            WatchOptions.GESTURE_DOWN, WatchOptions.SCALING, WatchOptions.COLOUR, WatchOptions.AOD_MODE,
            WatchOptions.LAUNCHER_LAYOUT, AmbientStyle.KEY));

    private BackupSettings() {}

    public static boolean portable(String key) {
        return FLAGS.contains(key) || STYLES.contains(key) || WatchOptions.SPACING.equals(key)
                || WatchOptions.RUNNING_APPS.equals(key) || key.startsWith(PROFILE);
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
                if (WatchOptions.RUNNING_APPS.equals(key)) {
                    if (!(value instanceof Set<?> names) || names.size() > WatchOptions.MAX_RUNNING_APPS) {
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
                } else if (WatchOptions.SPACING.equals(key) && value instanceof Integer spacing) {
                    output.writeInt(spacing);
                } else if (value instanceof String text && !FLAGS.contains(key)
                        && !WatchOptions.SPACING.equals(key)) {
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
            if (count < 0 || count > WatchOptions.MAX_PROFILES + STYLES.size() + FLAGS.size() + 2) {
                throw invalid();
            }
            for (int index = 0; index < count; index++) {
                String key = input.readUTF();
                if (!portable(key) || result.containsKey(key)) {
                    throw invalid();
                }
                if (WatchOptions.RUNNING_APPS.equals(key)) {
                    int size = input.readInt();
                    if (size < 0 || size > WatchOptions.MAX_RUNNING_APPS) {
                        throw invalid();
                    }
                    Set<String> names = new LinkedHashSet<>();
                    for (int position = 0; position < size; position++) {
                        String name = input.readUTF();
                        if (!validName(name) || !names.add(name)) {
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
                } else if (WatchOptions.SPACING.equals(key)) {
                    int spacing = input.readInt();
                    if (!WatchOptions.validSpacing(spacing)) {
                        throw invalid();
                    }
                    result.put(key, spacing);
                } else {
                    String value = input.readUTF();
                    if (key.startsWith(PROFILE)) {
                        if (++profiles > WatchOptions.MAX_PROFILES || !validName(key.substring(PROFILE.length()))
                                || !validProfile(value)) {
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
            case AmbientStyle.KEY -> AmbientStyle.valid(value);
            default -> false;
        };
    }

    private static boolean validProfile(String value) {
        String[] parts = value.split(",", 4);
        try {
            return parts.length == 3 && WatchOptions.validScaling(parts[0])
                    && WatchOptions.validColour(parts[1]) && WatchOptions.validSpacing(Integer.parseInt(parts[2]));
        } catch (NumberFormatException invalid) {
            return false;
        }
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
