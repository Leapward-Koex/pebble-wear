package org.pebbleos.wear;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public final class GuestHealthTest implements GuestHealth.Port {
    private record Sent(int kind, byte[] payload) {}
    private final ArrayDeque<Sent> sent = new ArrayDeque<>();
    private final GuestHealth guest = new GuestHealth(this);
    private final int[] battery = {53, 0, 0, 3901, 30400};
    private final long[] values = new long[300], times = new long[300];
    private int reject;

    @Override public boolean command(int kind, byte[] data) {
        sent.add(new Sent(kind, data));
        return kind != reject;
    }

    @Override public boolean upload(int target, byte[] data) {
        return command(-target, data);
    }

    private ByteBuffer take(int kind, int length) {
        Sent next = sent.remove();
        assertEquals(kind, next.kind);
        assertEquals(length, next.payload.length);
        return ByteBuffer.wrap(next.payload).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void checkHeader(ByteBuffer packet, int[] b, int zone, boolean style, int count) {
        for (int field : b) assertEquals(field, packet.getInt());
        assertEquals(zone, packet.getInt());
        assertEquals(style ? 1 : 0, packet.getInt());
        assertEquals(count, packet.getInt());
    }

    @Test public void batteryAndClockChangesDoNotResendHealthOrLoseMetadata() throws Exception {
        values[14] = -1;
        times[14] = 1L << 34;
        guest.snapshot(battery, values, times, 3600, true);
        ByteBuffer full = take(2, 4832);
        checkHeader(full, battery, 3600, true, 0);
        for (long value : values) assertEquals(value, full.getLong());
        for (long time : times) assertEquals(time, full.getLong());
        int[] next = {54, 1, 1, 3950, 30000};
        guest.snapshot(next, values, times, 3600, true);
        checkHeader(take(17, 32), next, 3600, true, 0);
        guest.snapshot(next.clone(), values.clone(), times.clone(), -18000, false);
        checkHeader(take(17, 32), next, -18000, false, 0);
        guest.snapshot(next, values, times, -18000, false);
        assertTrue(sent.isEmpty());
    }

    @Test public void latestParkedStateIncludesTimestampOnlyChangesAndClears() throws Exception {
        values[0] = 100;
        guest.snapshot(battery, values, times, 0, false);
        take(2, 4832);
        long[] updated = values.clone(), stamps = times.clone();
        updated[0] = -1;
        stamps[100] = 1L << 35;
        updated[299] = Long.MAX_VALUE;
        int[] latest = {51, 0, 0, 3830, 30000};
        // Only the last queued state reaches the sender on resume.
        guest.snapshot(latest, updated, stamps, 1800, true);
        ByteBuffer packet = take(17, 92);
        checkHeader(packet, latest, 1800, true, 3);
        for (int index : new int[]{0, 100, 299}) {
            assertEquals(index, packet.getInt());
            assertEquals(updated[index], packet.getLong());
            assertEquals(stamps[index], packet.getLong());
        }
        new GuestHealth(this).snapshot(latest, updated, stamps, 1800, true);
        take(2, 4832);
    }

    @Test public void rejectedUpdateResendsFullStateAndLargeChangesNeverCostMore() throws Exception {
        guest.snapshot(battery, values, times, 0, false);
        take(2, 4832);
        long[] regional = values.clone();
        Arrays.fill(regional, 0, 239, 1);
        reject = 17;
        guest.snapshot(battery, regional, times, 0, false);
        take(17, 4812);
        assertEquals(1, take(2, 4832).getLong(32));
        guest.snapshot(battery, regional, times, 0, false);
        assertTrue(sent.isEmpty());
        long[] dense = regional.clone();
        Arrays.fill(dense, 0, 240, 2);
        reject = 2;
        assertThrows(IOException.class, () -> guest.snapshot(battery, dense, times, 0, false));
        take(2, 4832);
        reject = 0;
        guest.snapshot(battery, dense, times, 0, false);
        take(2, 4832);
        assertTrue(sent.isEmpty());
    }

    @Test public void appendRollCorrectionAndClearAreIndependentForEachHistory() throws Exception {
        long[] heart = {60, 70, 120, 71, 180, 72};
        long[] steps = {0, 100, 23, 100, 200, 24, 200, 300, 0};
        guest.heart(heart);
        guest.steps(steps);
        assertArrayEquals(QemuRpc.longs(heart), take(-2, 48).array());
        assertArrayEquals(QemuRpc.longs(steps), take(-3, 72).array());
        guest.heart(new long[]{120, 71, 180, 72, 240, 75});
        assertArrayEquals(packet(3, 1, 2, 1, 240, 75), take(18, 32).array());
        guest.steps(new long[]{0, 100, 23, 100, 200, 24, 200, 300, 43});
        assertArrayEquals(packet(3, 0, 2, 1, 200, 300, 43), take(19, 40).array());
        guest.heart(new long[]{120, 71, 180, 72});
        assertArrayEquals(packet(3, 0, 2, 0), take(18, 16).array());
        guest.heart(new long[0]);
        guest.steps(new long[0]);
        take(-2, 0);
        take(-3, 0);
        guest.heart(new long[0]);
        assertTrue(sent.isEmpty());
    }

    private byte[] packet(int previous, int drop, int keep, int count, long... tail) {
        return ByteBuffer.allocate(16 + tail.length * 8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(previous).putInt(drop).putInt(keep).putInt(count).put(QemuRpc.longs(tail)).array();
    }

    @Test public void failedHistoryCannotBecomeTheBaseForAnIncrementalUpdate() throws Exception {
        long[] base = {60, 80, 120, 85};
        reject = -2;
        guest.heart(base);
        take(-2, 32);
        reject = 0;
        long[] added = {60, 80, 120, 85, 180, 90};
        guest.heart(added);
        take(-2, 48);
        reject = 18;
        guest.heart(base);
        take(18, 16);
        take(-2, 32);
        reject = 0;
        guest.heart(added);
        take(18, 32);
        long[] large = Arrays.copyOf(added, 1100);
        for (int i = 6; i < large.length; i += 2) {
            large[i] = large[i - 2] + 60;
            large[i + 1] = 80;
        }
        guest.heart(large);
        take(-2, 8800);
    }

    @Test public void mixedHealthUpdatesRoundTripAgainstAnIndependentReceiver() throws Exception {
        Random random = new Random(55);
        long[] expected = values, when = times, actual = values.clone(), observed = times.clone();
        for (int round = 0; round < 300; round++) {
            expected = expected.clone();
            when = when.clone();
            int changes = round % 10 == 0 ? 750 : random.nextInt(20);
            for (int j = 0; j < changes; j++) {
                int i = random.nextInt(300);
                if (random.nextBoolean()) expected[i] = random.nextLong();
                else when[i] = random.nextLong();
            }
            guest.snapshot(battery, expected, when, round, true);
            Sent next = sent.remove();
            ByteBuffer input = ByteBuffer.wrap(next.payload).order(ByteOrder.LITTLE_ENDIAN);
            input.position(28);
            int entries = input.getInt();
            if (next.kind == 2) {
                input.asLongBuffer().get(actual).get(observed);
            } else {
                assertEquals(17, next.kind);
                assertEquals(entries * 20, input.remaining());
                for (int j = 0; j < entries; j++) {
                    int index = input.getInt();
                    actual[index] = input.getLong();
                    observed[index] = input.getLong();
                }
            }
            assertArrayEquals(expected, actual);
            assertArrayEquals(when, observed);
        }
    }
}
