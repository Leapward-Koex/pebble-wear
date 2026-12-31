package org.pebbleos.wear;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** One guest, used only by the serialized command sender. Binder delivers fresh, immutable inputs. */
final class GuestHealth {
    interface Port {
        boolean command(int kind, byte[] payload) throws IOException;
        boolean upload(int target, byte[] payload) throws IOException;
    }

    private static final int SNAPSHOT = 2, UPDATE = 17;
    private static final int HEADER = 32, ENTRY = 20, SLOTS = 300, FULL = HEADER + 16 * SLOTS;
    private final Port port;
    private int[] battery;
    private long[] values, times;
    private int offset;
    private boolean clock24;
    private final History heart = new History(2, 18, 2);
    private final History steps = new History(3, 19, 3);

    GuestHealth(Port port) { this.port = port; }

    private static ByteBuffer packet(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer header(int size, int[] battery, int offset, boolean clock24, int count) {
        ByteBuffer out = packet(size);
        for (int value : battery) out.putInt(value);
        return out.putInt(offset).putInt(clock24 ? 1 : 0).putInt(count);
    }

    // Compare at dispatch against what the guest accepted. Several pending updates can
    // replace each other under the same queue key while the guest is parked.
    void snapshot(int[] nextBattery, long[] next, long[] stamps, int zone, boolean style) throws IOException {
        boolean accepted = false;
        if (values != null) {
            int count = 0;
            if (values != next || times != stamps) {
                for (int i = 0; i < SLOTS; i++) {
                    if (values[i] != next[i] || times[i] != stamps[i]) count++;
                }
            }
            if (count == 0 && zone == offset && style == clock24 && Arrays.equals(battery, nextBattery)) {
                return;
            }
            int size = HEADER + count * ENTRY;
            if (size < FULL) {
                ByteBuffer out = header(size, nextBattery, zone, style, count);
                if (count != 0) {
                    for (int i = 0; i < SLOTS; i++) {
                        if (values[i] != next[i] || times[i] != stamps[i]) {
                            out.putInt(i).putLong(next[i]).putLong(stamps[i]);
                        }
                    }
                }
                accepted = port.command(UPDATE, out.array());
            }
        }
        if (!accepted) {
            ByteBuffer out = header(FULL, nextBattery, zone, style, 0);
            out.asLongBuffer().put(next).put(stamps);
            if (!port.command(SNAPSHOT, out.array())) throw new IOException("Guest rejected health snapshot");
        }
        battery = nextBattery;
        values = next;
        times = stamps;
        offset = zone;
        clock24 = style;
    }

    void heart(long[] rows) throws IOException { heart.send(rows); }
    void steps(long[] rows) throws IOException { steps.send(rows); }

    /** Sorted histories usually lose old rows at the front and change only at the end. */
    private final class History {
        final int target, update, width;
        long[] previous;

        History(int target, int update, int width) {
            this.target = target;
            this.update = update;
            this.width = width;
        }

        void send(long[] rows) throws IOException {
            if (Arrays.equals(previous, rows)) return;
            if (previous != null && rows.length != 0 && patch(rows)) {
                previous = rows;
                return;
            }
            // The guest can decline an upload, for example under memory pressure.
            // Never base a future update on data it did not commit.
            previous = port.upload(target, QemuRpc.longs(rows)) ? rows : null;
        }

        private boolean patch(long[] rows) throws IOException {
            int start = 0;
            while (start < previous.length && previous[start] < rows[0]) start += width;
            int same = 0;
            while (same < rows.length && start + same < previous.length
                    && previous[start + same] == rows[same]) same++;
            same -= same % width;
            int size = 16 + (rows.length - same) * Long.BYTES;
            if (same == 0 || size > QemuRpc.MAX_PACKET || size >= rows.length * Long.BYTES) return false;
            ByteBuffer out = packet(size);
            out.putInt(previous.length / width).putInt(start / width).putInt(same / width)
                    .putInt((rows.length - same) / width);
            out.asLongBuffer().put(rows, same, rows.length - same);
            return port.command(update, out.array());
        }
    }
}
