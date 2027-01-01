package org.pebbleos.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Pebble Protocol messages carried in QEMU SPP frames. Leave unrelated or incomplete traffic alone. */
public final class PebbleNotifications {
    private static final int SPP = 1, MAX_FRAME = 2048, BLOB_DB = 0xb1db, NOTIFICATIONS = 4;
    private static final int INSERT = 1, DELETE = 4, CLEAR = 5, INSERT_WITH_TIMESTAMP = 13;
    private static final int UUID_SIZE = 16, ITEM_HEADER = 46;
    // Offsets in the firmware's packed SerializedTimelineItemHeader.
    private static final int TYPE = 38, FLAGS = 39, STATUS = 40, LAYOUT = 41;
    private static final int LENGTH = 42, ATTRIBUTES = 44, ACTIONS = 45;
    private static final int PHONE_SILENT = 1 << 6;
    private static final int NOTIFICATION_TYPE = 1, NOTIFICATION_LAYOUT = 4;
    private static final int WITHDRAWN = 0x02 | 0x04 | 0x10; // deleted, actioned, dismissed
    private static final int TITLE = 1, SUBTITLE = 2, BODY = 3, APP_NAME = 30, VIBRATION = 49;

    private PebbleNotifications() {}

    /** The SPP length and endpoint are big endian. BlobDB and the timeline item use little endian. */
    private static boolean blob(Wire.Frame frame) {
        if (frame == null || frame.protocol() != SPP) return false;
        byte[] data = frame.payload();
        return data != null && data.length >= 7 && data.length <= MAX_FRAME
                && ((data[0] & 255) << 8 | (data[1] & 255)) == data.length - 4
                && ((data[2] & 255) << 8 | (data[3] & 255)) == BLOB_DB;
    }

    private static int little16(byte[] data, int at) {
        return (data[at] & 255) | (data[at + 1] & 255) << 8;
    }

    private record Entry(int key, int item, int status, int appName, int pattern, int actions,
                         int title, int subtitle, int body) {
        boolean incoming() { return item >= 0 && status == 0; }
    }

    /** Accept exactly one complete message. Never match a prefix of a batch or a fragment. */
    private static Entry parse(Wire.Frame frame) {
        if (!blob(frame)) return null;
        byte[] data = frame.payload();
        if (data.length < 25 || data[7] != NOTIFICATIONS) return null;
        int command = data[4];
        int key = command == INSERT_WITH_TIMESTAMP ? 13 : 9;
        if (data[key - 1] != UUID_SIZE) return null;
        if (command == DELETE && data.length == key + UUID_SIZE) {
            return new Entry(key, -1, 0, -1, -1, -1, -1, -1, -1);
        }
        if (command != INSERT && command != INSERT_WITH_TIMESTAMP) return null;

        int item = key + UUID_SIZE + 2;
        int start = item + ITEM_HEADER;
        if (data.length <= start || little16(data, item - 2) != data.length - item
                || little16(data, item + LENGTH) != data.length - start) return null;
        // Firmware uses the item's UUID for inserts and the key for deletes.
        for (int i = 0; i < UUID_SIZE; i++) {
            if (data[key + i] != data[item + i]) return null;
        }
        int status = data[item + STATUS] & 255;
        if ((status & ~0x1f) != 0 || data[item + TYPE] != NOTIFICATION_TYPE
                || data[item + LAYOUT] != NOTIFICATION_LAYOUT) return null;

        // Top-level attributes are followed by action headers and their own attribute lists.
        // Only top-level fields identify the source and control the notification vibration.
        int cursor = start, appName = -1, pattern = -1, actions = -1;
        int title = -1, subtitle = -1, body = -1;
        int count = data[item + ATTRIBUTES] & 255;
        int actionCount = data[item + ACTIONS] & 255;
        for (int group = 0; group <= actionCount; group++) {
            if (group > 0) {
                if (cursor + 3 > data.length) return null;
                count = data[cursor + 2] & 255;
                cursor += 3;
            }
            for (int i = 0; i < count; i++) {
                if (cursor + 3 > data.length) return null;
                int id = data[cursor] & 255;
                int length = little16(data, cursor + 1);
                if (cursor + 3 + length > data.length) return null;
                if (group == 0) {
                    // Match the firmware's first attribute lookup, excluding action labels.
                    if (id == TITLE && title < 0) title = cursor;
                    if (id == SUBTITLE && subtitle < 0) subtitle = cursor;
                    if (id == BODY && body < 0) body = cursor;
                    if (id == APP_NAME) {
                        if (appName >= 0) return null;
                        appName = cursor;
                    }
                    if (id == VIBRATION) {
                        if (pattern >= 0 || length < 4 || length != 4 + 4 * little16(data, cursor + 3)) return null;
                        pattern = cursor;
                    }
                }
                cursor += 3 + length;
            }
            if (group == 0) actions = cursor;
        }
        if (cursor != data.length || (status == 0 && title < 0)) return null;
        return new Entry(key, item, status, appName, pattern, actions, title, subtitle, body);
    }

    public static boolean isNotification(Wire.Frame frame) {
        Entry entry = parse(frame);
        return entry != null && entry.incoming();
    }

    public record Content(String title, String subtitle, String body) {}

    /** Decode message text only when rendering a local notification. */
    public static Content content(Wire.Frame frame) {
        Entry entry = parse(frame);
        if (entry == null || !entry.incoming()) return null;
        byte[] data = frame.payload();
        return new Content(text(data, entry.title), text(data, entry.subtitle), text(data, entry.body));
    }

    private static String text(byte[] data, int at) {
        if (at < 0) return "";
        int length = little16(data, at + 1);
        int size = 0;
        while (size < length && data[at + 3 + size] != 0) size++;
        return new String(data, at + 3, size, StandardCharsets.UTF_8);
    }

    /** A delayed notification must not produce a host-side pulse when silenced at its source. */
    public static boolean isSilent(Wire.Frame frame) {
        Entry entry = parse(frame);
        return entry != null && entry.incoming() && (frame.payload()[entry.item + FLAGS] & PHONE_SILENT) != 0;
    }

    public static boolean isWithdrawal(Wire.Frame frame) {
        Entry entry = parse(frame);
        return entry != null && (entry.item < 0 || (entry.status & WITHDRAWN) != 0);
    }

    public static boolean isClear(Wire.Frame frame) {
        return blob(frame) && frame.payload().length == 8 && frame.payload()[4] == CLEAR
                && frame.payload()[7] == NOTIFICATIONS;
    }

    /** Stable across a new item, subsequent status updates and the final delete. */
    public static String key(Wire.Frame frame) {
        Entry entry = parse(frame);
        if (entry == null) return "";
        var id = ByteBuffer.wrap(frame.payload(), entry.key, UUID_SIZE);
        return new UUID(id.getLong(), id.getLong()).toString();
    }

    /** Explicit AppName only. Android can omit this field. Localised action titles are ambiguous. */
    public static String source(Wire.Frame frame) {
        Entry entry = parse(frame);
        if (entry == null || entry.appName < 0) return "";
        byte[] data = frame.payload();
        int length = little16(data, entry.appName + 1);
        if (length == 0 || length > AlertOptions.MAX_NAME_BYTES) return "";
        try {
            String name = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(data, entry.appName + 3, length)).toString();
            for (int i = 0; i < name.length(); i++) {
                if (Character.isISOControl(name.charAt(i))) return "";
            }
            return name.trim();
        } catch (CharacterCodingException invalid) {
            return "";
        }
    }

    /** Request token for a BlobDB command, or -1 for unrelated frames and response packets. */
    public static int token(Wire.Frame frame) {
        return blob(frame) && frame.payload().length >= 8 ? little16(frame.payload(), 5) : -1;
    }

    /** Echo a suppressed insert or withdrawal. Marking it read could alter a previous copy on the watch. */
    public static Wire.Frame ack(Wire.Frame frame) {
        if (!isNotification(frame) && !isWithdrawal(frame)) return null;
        byte[] data = frame.payload();
        return new Wire.Frame(SPP, new byte[]{0, 3, (byte) 0xb1, (byte) 0xdb, data[5], data[6], 1});
    }

    public static int ackStatus(Wire.Frame frame, int token) {
        if (!blob(frame) || frame.payload().length != 7 || little16(frame.payload(), 4) != token) return -1;
        int status = frame.payload()[6] & 255;
        return status >= 1 && status <= 11 ? status : -1;
    }

    /**
     * The Wear guest skips this single zero-duration pattern. Older guests need host-side
     * debouncing for their minimum timer tick. Leave the frame untouched if it cannot fit.
     */
    public static Wire.Frame muted(Wire.Frame frame) {
        Entry entry = parse(frame);
        if (entry == null || !entry.incoming()) return frame;
        byte[] data = frame.payload();
        boolean add = entry.pattern < 0;
        int at = add ? entry.actions : entry.pattern;
        int oldLength = add ? 0 : 3 + little16(data, at + 1);
        int size = data.length - oldLength + 11;
        if (size > MAX_FRAME || (add && (data[entry.item + ATTRIBUTES] & 255) == 255)) return frame;

        var result = ByteBuffer.allocate(size);
        result.put(data, 0, at).putShort(0, (short) (size - 4)).order(ByteOrder.LITTLE_ENDIAN);
        // Uint32List has a 16-bit count, two padding bytes, then 32-bit durations on ARM.
        result.put((byte) VIBRATION).putShort((short) 8).putShort((short) 1).putShort((short) 0).putInt(0);
        result.put(data, at + oldLength, data.length - at - oldLength);
        result.putShort(entry.item - 2, (short) (size - entry.item));
        result.putShort(entry.item + LENGTH, (short) (size - entry.item - ITEM_HEADER));
        if (add) result.array()[entry.item + ATTRIBUTES]++;
        return new Wire.Frame(SPP, result.array());
    }

    /** A real notification with a local Dismiss action, like the firmware's notification test. */
    public static Wire.Frame demo(int token) {
        if (token < 0 || token > 0xffff) throw new IllegalArgumentException("Invalid BlobDB token");
        UUID uuid = UUID.randomUUID();
        byte[] id = ByteBuffer.allocate(UUID_SIZE).putLong(uuid.getMostSignificantBits())
                .putLong(uuid.getLeastSignificantBits()).array();
        var data = ByteBuffer.allocate(MAX_FRAME).order(ByteOrder.LITTLE_ENDIAN);
        data.position(4);
        data.put((byte) INSERT).putShort((short) token).put((byte) NOTIFICATIONS).put((byte) UUID_SIZE).put(id);
        int item = data.position() + 2;
        data.position(item);
        data.put(id).put(new byte[UUID_SIZE]).putInt((int) (System.currentTimeMillis() / 1000)).putShort((short) 0);
        data.put((byte) NOTIFICATION_TYPE).put((byte) 1).put((byte) 0).put((byte) NOTIFICATION_LAYOUT);
        data.putShort((short) 0).put((byte) 3).put((byte) 1);
        text(data, APP_NAME, "Pebble Full");
        text(data, TITLE, "Test notification");
        text(data, BODY, "Your watch received this message through PebbleOS.");
        data.put((byte) 0).put((byte) 4).put((byte) 1);
        text(data, TITLE, "Dismiss");
        int size = data.position();
        data.putShort(item - 2, (short) (size - item));
        data.putShort(item + LENGTH, (short) (size - item - ITEM_HEADER));
        data.order(ByteOrder.BIG_ENDIAN).putShort(0, (short) (size - 4)).putShort(2, (short) BLOB_DB);
        return new Wire.Frame(SPP, java.util.Arrays.copyOf(data.array(), size));
    }

    private static void text(ByteBuffer data, int id, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        data.put((byte) id).putShort((short) bytes.length).put(bytes);
    }
}
