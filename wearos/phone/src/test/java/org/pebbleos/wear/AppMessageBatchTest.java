package org.pebbleos.wear;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.pebbleos.bridge.Wire.Frame;
import static org.junit.Assert.*;

public final class AppMessageBatchTest {
    private static final long START = 5_000_000_000L;
    private final Frame first = push(0, 31), second = push(255, 2048), third = push(128, 80);
    private final List<Object> events = new ArrayList<>();
    private Frame fail;
    private final AppMessageBatch batch = new AppMessageBatch(new AppMessageBatch.Port() {
        @Override public void send(Frame frame, boolean tracked) throws IOException {
            if (frame == fail) throw new IOException("Disconnected");
            events.add(frame);
        }
        @Override public void queued(boolean firstInBatch) { events.add("queued"); }
        @Override public void acknowledged(PhoneLease.Reply reply) { events.add(reply); }
        @Override public void fallback() { events.add("fallback"); }
    });

    private static Frame push(int id, int size) {
        // SPP, AppMessage header, UUID, then one byte-array tuple.
        ByteBuffer data = ByteBuffer.allocate(size);
        data.putShort((short) (size - 4)).putShort((short) 48).put((byte) 1).put((byte) id);
        data.putLong(1).putLong(2).put((byte) 1);
        data.order(ByteOrder.LITTLE_ENDIAN).putInt(7).put((byte) 0).putShort((short) (size - 30));
        return new Frame(1, data.array());
    }

    private static Frame ack(int id) {
        return new Frame(1, new byte[]{0, 2, 0, 48, (byte) 0xff, (byte) id});
    }

    /** Run the same delivery and deadline callbacks used by the relay with a virtual clock. */
    private final class Relay implements AppMessageBatch.Port {
        final PhoneLease lease = new PhoneLease();
        final AppMessageBatch messages = new AppMessageBatch(this);
        long now = START;

        @Override public void send(Frame frame, boolean tracked) {
            events.add(frame);
            assertNull(lease.incoming(now, this, frame, tracked, true, true, now == START, true));
        }

        @Override public void queued(boolean firstInBatch) {
            events.add(firstInBatch ? "batch" : "queued");
        }

        @Override public void fallback() { lease.cancelMatch(); }

        @Override public void acknowledged(PhoneLease.Reply reply) {
            assertTrue(lease.forwarded(now, reply));
            events.add(reply.followUp() ? "follow-up" : "first");
        }

        void pushAt(int elapsed, Frame frame) throws IOException {
            now = START + elapsed;
            messages.incoming(now, frame, true);
        }

        void replyAt(int elapsed, int id) throws IOException {
            now = START + elapsed;
            Frame frame = ack(id);
            var pending = lease.frame(now, this, false, frame, true, true, false, true);
            messages.replied(now, frame, true, pending);
        }
    }

    @Test public void queuedAndSerialFollowUpsShareOneWakeAndShortenOnlyAfterDelivery() throws IOException {
        Relay relay = new Relay();
        relay.pushAt(0, first);
        relay.pushAt(40, second);
        assertEquals(List.of(first, "batch"), events);
        assertEquals(START + 1500, relay.lease.until());
        relay.replyAt(180, 0);
        assertEquals(List.of(first, "batch", "first", second), events);
        assertEquals(START + 1080, relay.lease.until());
        relay.replyAt(420, 255);
        assertEquals(START + 620, relay.lease.until());
        relay.pushAt(450, third); // A sender that waits for its own ACK.
        relay.replyAt(510, 128);
        assertEquals(START + 710, relay.lease.until());
        assertEquals(List.of(first, "batch", "first", second, "follow-up", third, "follow-up"), events);
    }

    @Test public void lateMatchingAckCannotShortenTheFallbackOrClaimTheNextPush() throws IOException {
        Relay relay = new Relay();
        relay.pushAt(0, first);
        relay.pushAt(30, second);
        relay.pushAt(60, third);
        relay.replyAt(600, 0);
        relay.replyAt(610, 255);
        assertEquals(List.of(first, "batch", "queued", second, third), events);
        assertEquals(START + 1500, relay.lease.until());
    }

    private void burst() throws IOException {
        events.clear();
        batch.incoming(START, first, true);
        batch.incoming(START + 40, second, true);
        batch.incoming(START + 300, third, true);
        assertEquals(List.of(first, "queued", "queued"), events);
        assertEquals(START + 600, batch.deadline());
    }

    @Test public void isolatedPushIsImmediateAndNeedsNoTimer() throws IOException {
        batch.incoming(START, first, true);
        assertEquals(0, batch.deadline());
        batch.replied(START + 125, ack(0), true, null);
        batch.incoming(START + 130, second, true);
        batch.replied(START + 160, ack(255), true, null);
        assertEquals(List.of(first, second), events);
        assertEquals(0, batch.deadline());
    }

    @Test public void oneFramePerRealAckWithNoDeadlineExtension() throws IOException {
        burst();
        batch.replied(START + 350, ack(0), true, null);
        assertEquals(List.of(first, "queued", "queued", second), events);
        assertEquals(START + 600, batch.deadline());
        batch.replied(START + 400, ack(255), true, null);
        assertEquals(0, batch.deadline());
        Frame fourth = push(4, 50);
        batch.incoming(START + 500, fourth, true);
        assertEquals(START + 600, batch.deadline());
        batch.replied(START + 510, ack(128), true, null);
        batch.replied(START + 520, ack(4), true, null);
        assertEquals(List.of(first, "queued", "queued", second, third, "queued", fourth), events);
        assertEquals(0, batch.deadline());
    }

    @Test public void expireIsBoundedAndStaleCallbacksCannotFlushANewBurst() throws IOException {
        burst();
        batch.expire(START + 599, true);
        assertEquals(3, events.size());
        batch.expire(START + 600, true);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third), events);
        assertEquals(0, batch.deadline());
        batch.incoming(START + 2000, first, true);
        batch.incoming(START + 2050, second, true);
        batch.expire(START + 2055, true);
        assertEquals(START + 2600, batch.deadline());
    }

    @Test public void nackOutOfOrderOrUnrelatedReplyFlushesWithoutSynthesizingAnAck() throws IOException {
        for (Frame reply : new Frame[]{new Frame(1, new byte[]{0, 2, 0, 48, 0x7f, 0}),
                ack(255), new Frame(2, ack(0).payload()), third}) {
            burst();
            batch.replied(START + 320, reply, true, null);
            batch.replied(START + 325, ack(0), true, null);
            assertEquals(List.of(first, "queued", "queued", "fallback", second, third), events);
            assertEquals(0, batch.deadline());
        }
    }

    @Test public void retryOversizeMalformedOrUnrelatedTrafficCannotOvertakeBufferedFrames() throws IOException {
        Frame malformed = push(60, 40);
        malformed.payload()[22] = 2;
        for (Frame next : new Frame[]{push(0, 50), push(255, 50), push(42, 2049),
                malformed, ack(0), new Frame(3, new byte[]{1})}) {
            burst();
            batch.incoming(START + 301, next, true);
            assertEquals(List.of(first, "queued", "queued", "fallback", second, third, next), events);
            assertEquals(0, batch.deadline());
        }
    }

    @Test public void duplicateOfAlreadyAcknowledgedIdInSameBurstIsAmbiguous() throws IOException {
        burst();
        batch.replied(START + 320, ack(0), true, null);
        batch.incoming(START + 330, first, true);
        assertEquals(List.of(first, "queued", "queued", second, "fallback", third, first), events);
    }

    @Test public void fourthQueuedPushForcesOrdinaryForwarding() throws IOException {
        burst();
        Frame fourth = push(4, 32), fifth = push(5, 32);
        batch.incoming(START + 301, fourth, true);
        batch.incoming(START + 302, fifth, true);
        assertEquals(List.of(first, "queued", "queued", "queued", "fallback",
                second, third, fourth, fifth), events);
        assertEquals(0, batch.deadline());
    }

    @Test public void lateTrafficHonorsTimeoutEvenBeforeTimerRuns() throws IOException {
        burst();
        batch.replied(START + 600, ack(0), true, null);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third), events);
        burst();
        Frame fourth = push(4, 32);
        batch.incoming(START + 601, fourth, true);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third, fourth), events);
    }

    @Test public void noQueueBehindLostReplyOrDisabledOrOversizedFirstPush() throws IOException {
        batch.incoming(START, first, true);
        batch.incoming(START + 10_000, second, true);
        Frame large = push(77, 2049);
        batch.incoming(START + 11_000, large, true);
        batch.incoming(START + 11_010, first, false);
        batch.incoming(START + 11_020, third, true);
        assertEquals(List.of(first, "fallback", second, large, first, third), events);
        assertEquals(0, batch.deadline());
    }

    @Test public void optOutFromAnyPathFlushesInOrder() throws IOException {
        burst();
        batch.expire(START + 310, false);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third), events);
        burst();
        batch.replied(START + 310, ack(0), false, null);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third), events);
        burst();
        batch.incoming(START + 310, first, false);
        assertEquals(List.of(first, "queued", "queued", "fallback", second, third, first), events);
    }

    @Test public void disconnectOrFailedWriteCannotReplayFrames() throws IOException {
        burst();
        batch.close();
        batch.expire(START + 600, true);
        assertEquals(List.of(first, "queued", "queued", "fallback"), events);
        burst();
        fail = second;
        assertThrows(IOException.class, () -> batch.replied(START + 350, ack(0), true, null));
        batch.expire(START + 600, true);
        assertEquals(0, batch.deadline());
        assertEquals(List.of(first, "queued", "queued", "fallback"), events);
    }
}
