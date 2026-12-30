package org.pebbleos.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HexFormat;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.PebbleNotifications.*;

public class PebbleNotificationsTest {
    // Independent SPP fixture. Title "Alice", app "SMS", body "Hi!" and a Dismiss action.
    private static final String ID = "000102030405060708090a0b0c0d0e0f";
    private static final String UUID = "00010203-0405-0607-0809-0a0b0c0d0e0f";
    private static final String ITEM = ID + "00000000000000000000000000000000" + "40302010000001010004";
    private static final String ATTRS = "010500416c6963651e0300534d53030300486921";
    private static final String ACTION = "0004010107004469736d697373";
    private static final String INSERT = "0066b1db0134fa0410" + ID + "4f00" + ITEM + "21000301" + ATTRS + ACTION;
    private static final String MUTED = "0071b1db0134fa0410" + ID + "5a00" + ITEM + "2c000401"
            + ATTRS + "3108000100000000000000" + ACTION;

    private static Wire.Frame frame(String hex) {
        return new Wire.Frame(1, HexFormat.of().parseHex(hex));
    }

    @Test public void onlyNewNotificationInsertsQualify() {
        for (Wire.Frame insert : new Wire.Frame[]{frame(INSERT),
                frame("006ab1db0d34fa0478563412" + INSERT.substring(16))}) {
            assertTrue(isNotification(insert));
            assertFalse(isWithdrawal(insert));
            assertFalse(isClear(insert));
            assertEquals("SMS", source(insert));
            assertEquals(UUID, key(insert));
            assertEquals(0xfa34, token(insert));
            assertTrue(isNotification(muted(insert)));
            assertEquals("SMS", source(muted(insert)));
        }
        Wire.Frame wrongProtocol = new Wire.Frame(3, frame(INSERT).payload());
        assertFalse(isNotification(wrongProtocol));
        for (int offset : new int[]{2, 3, 4, 7, 8, 9, 25, 27 + 38, 27 + 41}) {
            Wire.Frame changed = frame(INSERT);
            changed.payload()[offset]++;
            assertFalse(isNotification(changed));
            assertNull(ack(changed));
            assertSame(changed, muted(changed));
        }
    }

    @Test public void phoneSilenceIsIndependentOfVibrationAndStatus() {
        Wire.Frame normal = frame(INSERT);
        assertFalse(isSilent(normal));
        assertFalse(isSilent(muted(normal)));
        normal.payload()[27 + 39] |= 0x40;
        assertTrue(isNotification(normal));
        assertTrue(isSilent(normal));
        assertTrue(isSilent(muted(normal)));
        normal.payload()[27 + 40] = 0x10;
        assertFalse(isSilent(normal));
        assertFalse(isSilent(frame("0015b1db0434fa0410" + ID)));
        assertFalse(isSilent(frame("0004b1db0534fa04")));
    }

    @Test public void withdrawalsKeepTheUuidWithoutTriggeringANewAlert() {
        for (int status : new int[]{1, 2, 4, 8, 16, 17}) {
            Wire.Frame update = frame(INSERT);
            update.payload()[27 + 40] = (byte) status;
            assertFalse(isNotification(update));
            assertEquals(UUID, key(update));
            assertEquals(status != 1 && status != 8, isWithdrawal(update));
            assertEquals(isWithdrawal(update), ack(update) != null);
            assertSame(update, muted(update));
        }
        Wire.Frame delete = frame("0015b1db0434fa0410" + ID);
        assertTrue(isWithdrawal(delete));
        assertFalse(isNotification(delete));
        assertEquals(UUID, key(delete));
        assertEquals(1, ackStatus(ack(delete), 0xfa34));
        assertFalse(isWithdrawal(frame("0015b1db0434fa0110" + ID)));
        assertTrue(isClear(frame("0004b1db0534fa04")));
        assertFalse(isClear(frame("0004b1db0534fa01")));
        assertFalse(isClear(frame("0005b1db0534fa0400")));
    }

    @Test public void acknowledgementMatchesOnlyTheExactEndpointAndToken() throws Exception {
        Wire.Frame sent = ack(frame(INSERT));
        var stream = new ByteArrayOutputStream();
        sent.write(stream);
        assertEquals("feed000100070003b1db34fa01beef", HexFormat.of().formatHex(stream.toByteArray()));
        Wire.Frame reply = Wire.read(new ByteArrayInputStream(stream.toByteArray()));
        assertEquals(1, ackStatus(reply, 0xfa34));
        assertEquals(-1, ackStatus(reply, 0x34fa));
        assertEquals(11, ackStatus(frame("0003b1db34fa0b"), 0xfa34));
        assertEquals(-1, ackStatus(frame("0003b2db34fa01"), 0xfa34));
        assertEquals(-1, ackStatus(frame(INSERT), 0xfa34));
        assertEquals(-1, token(reply));
        assertNull(ack(reply));
    }

    @Test public void sourceNeverUsesMessageOrActionText() {
        assertEquals("", source(frame(INSERT.replace("1e0300", "020300"))));
        assertEquals("", source(frame(INSERT.replace("534d53", "530a53"))));
        assertEquals("", source(frame(INSERT.replace("534d53", "53ff53"))));
        assertEquals("", source(frame(INSERT.replace("1e0300", "020300").replace("010700", "1e0700"))));
    }

    @Test public void androidBodyOnlyMessageHasAnEmptyTitleAndNoExplicitAppName() {
        // Android's LibPebbleNotification can send an icon and a generic "Mute SMS" action.
        // Neither one reliably identifies the originating app.
        Wire.Frame alert = frame("0063b1db0134fa0410" + ID + "4c00" + ITEM + "1e000301"
                + "01000003030048692104040001000080" + "0002010108004d75746520534d53");
        assertTrue(isNotification(alert));
        assertEquals("", source(alert));
        assertEquals("", source(muted(alert)));
        assertEquals(1, ackStatus(ack(alert), 0xfa34));
    }

    @Test public void malformedNestedDataAndPartialOrBatchedFramesPassThroughUnchanged() {
        byte[] bytes = frame(INSERT).payload();
        for (int length = 0; length < bytes.length; length++) {
            byte[] part = Arrays.copyOf(bytes, length);
            if (length >= 4) part[1] = (byte) (length - 4);
            assertFalse(isNotification(new Wire.Frame(1, part)));
        }
        for (int offset : new int[]{27 + 42, 27 + 44, 27 + 45, 75, 83, 95, 98}) {
            Wire.Frame malformed = frame(INSERT);
            malformed.payload()[offset] = (byte) 255;
            assertFalse(isNotification(malformed));
            assertSame(malformed, muted(malformed));
            assertEquals("", key(malformed));
            assertEquals("", source(malformed));
        }
        assertFalse(isNotification(frame(INSERT + INSERT)));
        assertFalse(isNotification(frame(MUTED.replace("3108000100", "310800ffff"))));
    }

    @Test public void mutingUpdatesAllLengthsAndKeepsTheOriginalMessageAndActions() {
        Wire.Frame insert = frame(INSERT);
        Wire.Frame quiet = muted(insert);
        assertArrayEquals(frame(MUTED).payload(), quiet.payload());
        assertArrayEquals(frame(INSERT).payload(), insert.payload());
        assertEquals(UUID, key(quiet));
        assertTrue(isNotification(quiet));
        Wire.Frame custom = frame("0075b1db0134fa0410" + ID + "5e00" + ITEM + "30000401"
                + ATTRS + "310c0002000000fa00000064000000" + ACTION);
        assertArrayEquals(quiet.payload(), muted(custom).payload());
        assertArrayEquals(quiet.payload(), muted(quiet).payload());
    }

    @Test public void mutedDoesNotOverflowTheWireLimit() {
        byte[] data = Arrays.copyOf(frame(INSERT).payload(), 2048);
        var header = ByteBuffer.wrap(data);
        header.putShort(0, (short) 2044).order(ByteOrder.LITTLE_ENDIAN);
        header.putShort(25, (short) (data.length - 27));
        header.putShort(27 + 42, (short) (data.length - 73));
        header.putShort(97, (short) (data.length - 99));
        Wire.Frame maximum = new Wire.Frame(1, data);
        assertTrue(isNotification(maximum));
        assertSame(maximum, muted(maximum));
    }

    @Test public void demoIsFreshAndCanUseTheNormalFilterAndResponsePaths() {
        long before = System.currentTimeMillis() / 1000;
        Wire.Frame demo = demo(0xffff);
        assertTrue(isNotification(demo));
        assertEquals("Pebble Full", source(demo));
        assertEquals(0xffff, token(demo));
        assertEquals(1, ackStatus(ack(demo), 0xffff));
        assertNotEquals("", key(demo));
        assertNotEquals(key(demo), key(demo(0xffff)));
        assertEquals(key(demo), key(muted(demo)));
        long timestamp = ByteBuffer.wrap(demo.payload()).order(ByteOrder.LITTLE_ENDIAN).getInt(27 + 32);
        assertTrue(timestamp >= before && timestamp <= System.currentTimeMillis() / 1000);
    }
}
