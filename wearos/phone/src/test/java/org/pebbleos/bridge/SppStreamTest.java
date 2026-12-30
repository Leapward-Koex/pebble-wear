package org.pebbleos.bridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SppStreamTest {
    private static final byte[] PING = {0, 0, 0, 11};
    private static final byte[] ACK = {0, 3, (byte) 0xb1, (byte) 0xdb, 42, 0, 1};

    private static List<Wire.Frame> read(ByteArrayOutputStream input) throws IOException {
        var frames = new ArrayList<Wire.Frame>();
        SppStream.pump(new ByteArrayInputStream(input.toByteArray()), frames::add);
        return frames;
    }

    @Test public void splitsBatchesAndReassemblesEveryHeaderAndBodyBoundary() throws IOException {
        byte[] alert = PebbleNotifications.demo(42).payload();
        byte[] stream = ByteBuffer.allocate(PING.length + alert.length + ACK.length)
                .put(PING).put(alert).put(ACK).array();
        for (int split = 0; split < stream.length; split++) {
            var input = new ByteArrayOutputStream();
            if (split != 0) new Wire.Frame(1, Arrays.copyOf(stream, split)).write(input);
            new Wire.Frame(1, Arrays.copyOfRange(stream, split, stream.length)).write(input);
            var result = read(input);
            assertEquals(3, result.size());
            assertArrayEquals(PING, result.get(0).payload());
            assertArrayEquals(alert, result.get(1).payload());
            assertTrue(PebbleNotifications.isNotification(result.get(1)));
            assertArrayEquals(ACK, result.get(2).payload());
            assertEquals(1, PebbleNotifications.ackStatus(result.get(2), 42));
        }
    }

    @Test public void interleavedProtocolsPassThroughWhileSppIsFragmented() throws IOException {
        var input = new ByteArrayOutputStream();
        for (byte value : ACK) {
            new Wire.Frame(3, new byte[]{value}).write(input);
            new Wire.Frame(1, new byte[]{value}).write(input);
        }
        var result = read(input);
        assertEquals(ACK.length + 1, result.size());
        for (int i = 0; i < ACK.length; i++) {
            var other = result.get(i);
            assertEquals(3, other.protocol());
            assertArrayEquals(new byte[]{ACK[i]}, other.payload());
        }
        assertArrayEquals(ACK, result.get(ACK.length).payload());
    }

    @Test public void reassembledMessagesAreRechunkedAtTheWireLimit() throws IOException {
        for (int length : new int[]{2048, 2049, 4096, 4 + 65535}) {
            byte[] message = new byte[length];
            for (int i = 4; i < length; i++) message[i] = (byte) i;
            ByteBuffer.wrap(message).putShort((short) (length - 4)).putShort((short) 0x1234);
            var input = new ByteArrayOutputStream();
            SppStream.write(new Wire.Frame(1, message), input);
            SppStream.write(new Wire.Frame(1, PING), input);
            var result = read(input);
            assertEquals(2, result.size());
            assertEquals(1, result.get(0).protocol());
            assertArrayEquals(message, result.get(0).payload());
            assertArrayEquals(PING, result.get(1).payload());
        }
        assertThrows(IOException.class, () ->
                SppStream.write(new Wire.Frame(3, new byte[2049]), new ByteArrayOutputStream()));
    }

    @Test public void cleanEofForwardsAnIncompleteTailWithoutPadding() throws IOException {
        for (int end = 1; end < ACK.length; end++) {
            var input = new ByteArrayOutputStream();
            byte[] tail = Arrays.copyOf(ACK, end);
            new Wire.Frame(1, tail).write(input);
            var result = read(input);
            assertEquals(1, result.size());
            assertArrayEquals(tail, result.get(0).payload());
        }
    }

    @Test public void oneShotReaderStopsAfterTheMatchingSplitReply() throws IOException {
        var input = new ByteArrayOutputStream();
        byte[] batch = ByteBuffer.allocate(PING.length + ACK.length).put(PING).put(ACK).array();
        new Wire.Frame(1, Arrays.copyOf(batch, 6)).write(input);
        new Wire.Frame(1, Arrays.copyOfRange(batch, 6, batch.length)).write(input);
        input.write(17); // Must stop before reading another frame.
        Wire.Frame result = SppStream.readUntil(new ByteArrayInputStream(input.toByteArray()),
                frame -> PebbleNotifications.ackStatus(frame, 42) >= 0);
        assertArrayEquals(ACK, result.payload());
    }

    @Test public void invalidWireFramesAndSinkErrorsAreReported() throws IOException {
        var input = new ByteArrayOutputStream();
        new Wire.Frame(1, PING).write(input);
        var failure = new IOException("closed");
        assertSame(failure, assertThrows(IOException.class, () ->
                SppStream.pump(new ByteArrayInputStream(input.toByteArray()), frame -> { throw failure; })));
        input.write(17);
        assertThrows(IOException.class, () -> read(input));
    }
}
