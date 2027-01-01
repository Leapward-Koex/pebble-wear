package org.pebbleos.wear;

import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import java.util.UUID;
import org.junit.Test;
import org.pebbleos.bridge.UsageTotals.Metric;
import org.pebbleos.bridge.WatchOptions;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.DiagnosticWire.*;

public final class PhoneWakeSessionTest {
    private final PhoneWakeSession test = new PhoneWakeSession();
    private final String id = UUID.randomUUID().toString();
    private final PhoneWakeSession.Initial initial = new PhoneWakeSession.Initial(
            Metric.MINIMAL, true, 73, false, true, true, false, false);

    private DataMap send(String node, String key, String command, long now) throws IOException {
        var request = new DataMap();
        request.putString(WatchOptions.COMMAND, command);
        request.putString(TEST_ID, key);
        var sample = new PhoneWakeSession.Sample(now, now / 1000, 83, now / 200, 84, now / 100, 300000 - (int)(now / 200));
        var reply = test.handle(node, request, now, PHONE_WAKE_START.equals(command) ? initial : null, sample);
        var decoded = DataMap.fromByteArray(reply.toByteArray());
        assertEquals(VERSION, decoded.getInt(SCHEMA));
        assertEquals(key, decoded.getString(TEST_ID));
        assertTrue(decoded.getBoolean(PHONE_WAKE_TEST));
        return decoded;
    }

    @Test public void retryAndDelayedRetrievalPreserveTheOriginalWindow() throws IOException {
        assertEquals(PHONE_WAKE_MS, send("a", id, PHONE_WAKE_START, 0).getLong(REMAINING_MS));
        test.active(100).channel(100);
        assertEquals(PHONE_WAKE_MS - 100, send("a", id, PHONE_WAKE_START, 100).getLong(REMAINING_MS));
        assertEquals(1, send("a", id, PHONE_WAKE_STATUS, PHONE_WAKE_MS - 1).getLong(REMAINING_MS));
        assertNull(test.active(PHONE_WAKE_MS));
        assertFalse(test.recording());
        String report = send("a", id, PHONE_WAKE_STATUS, PHONE_WAKE_MS + 60_000).getString(PHONE_WAKE_REPORT);
        assertTrue(report.contains("Minimal AOD 600.0 s"));
        assertTrue(report.contains("Channel setup · Attempts 1"));
        assertTrue(report.contains("Late retrieval"));
        assertFalse(report.contains("CPU time"));
        assertEquals(report, send("a", id, PHONE_WAKE_STATUS, PHONE_WAKE_MS * 2).getString(PHONE_WAKE_REPORT));
    }

    @Test public void processCountersAreOptionalAndNeverSpanProcessChanges() throws IOException {
        send("a", id, PHONE_WAKE_START, 0);
        String report = send("a", id, PHONE_WAKE_STATUS, PHONE_WAKE_MS).getString(PHONE_WAKE_REPORT);
        assertTrue(report.contains("Watch app 600 ms · Firmware service 3000 ms · QEMU 6000 ms"));
        assertTrue(report.contains("300000 → 297000 µAh"));
        var start = new PhoneWakeSession.Sample(0, 20, 2, 30, 10, 40, Integer.MIN_VALUE);
        var end = new PhoneWakeSession.Sample(PHONE_WAKE_MS, 70, 3, 40, 10, -1, 200000);
        assertEquals("CPU time over 600000 ms · Watch app 50 ms", end.since(start).trim());
    }

    @Test public void cancellationAndReplacementRequireTheCorrectOwnerAndTest() throws IOException {
        send("a", id, PHONE_WAKE_START, 0);
        for (var command : new String[]{PHONE_WAKE_START, PHONE_WAKE_STATUS, PHONE_WAKE_CANCEL}) {
            assertNotNull(send("b", id, command, 1000).getString(TEST_ERROR));
        }
        var newer = UUID.randomUUID().toString();
        send("a", newer, PHONE_WAKE_START, 2000);
        assertNotNull(send("a", id, PHONE_WAKE_CANCEL, 2010).getString(TEST_ERROR));
        assertTrue(test.recording());
        send("a", newer, PHONE_WAKE_CANCEL, 2020);
        assertFalse(test.recording());
        assertNotNull(send("a", newer, PHONE_WAKE_STATUS, 2100).getString(TEST_ERROR));
    }

    @Test public void unavailableWatchAndInvalidRequestsCannotStartRecording() throws IOException {
        var request = new DataMap();
        request.putString(WatchOptions.COMMAND, PHONE_WAKE_START);
        assertThrows(IOException.class, () -> test.handle("a", request, 0, initial, null));
        request.putString(TEST_ID, id);
        assertNotNull(test.handle("a", request, 0, null, null).getString(TEST_ERROR));
        assertFalse(test.recording());
    }
}
