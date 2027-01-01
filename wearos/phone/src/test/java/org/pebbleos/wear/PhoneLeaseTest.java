package org.pebbleos.wear;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.junit.Test;
import org.pebbleos.bridge.Wire.Frame;
import static org.junit.Assert.*;

public final class PhoneLeaseTest {
    private final Object relay = new Object();
    private final PhoneLease lease = new PhoneLease();

    private static Frame push(int id) {
        // One integer tuple. The SPP header is big endian and the dictionary is little endian.
        ByteBuffer data = ByteBuffer.allocate(34);
        data.putShort((short) 30).putShort((short) 48).put((byte) 1).put((byte) id);
        data.putLong(1).putLong(2).put((byte) 1);
        data.order(ByteOrder.LITTLE_ENDIAN).putInt(123).put((byte) 2).putShort((short) 4).putInt(29);
        return new Frame(1, data.array());
    }

    private static Frame ack(int id) {
        return new Frame(1, new byte[] {0, 2, 0, 48, (byte) 0xff, (byte) id});
    }

    private void wake(long now, Frame frame) {
        assertNull(lease.frame(now, relay, true, frame, true, true, true, true));
        assertEquals(now + 1500, lease.until());
    }

    private PhoneLease.Reply reply(long now, Frame frame) {
        return lease.frame(now, relay, false, frame, true, true, false, false);
    }

    private static Frame volume() {
        return new Frame(1, new byte[]{0, 2, 0, 32, 0x12, 50});
    }

    private PhoneLease.MusicWrite music(long now, boolean parked) {
        return lease.incoming(now, relay, volume(), false, true, true, parked, true);
    }

    @Test public void musicWaitsForBothTheSocketWriteAndResumeInEitherOrder() {
        var first = music(0, true);
        assertTrue(lease.musicWritten(first));
        assertFalse(lease.shortenMusic(30, false));
        assertEquals(1500, lease.until());
        assertTrue(lease.shortenMusic(100, true));
        assertEquals(450, lease.until());
        assertFalse(lease.musicWritten(first));
        assertFalse(lease.shortenMusic(120, true));
        assertEquals(450, lease.until());

        var second = music(2000, true);
        assertFalse(lease.shortenMusic(2050, true));
        assertEquals(3500, lease.until());
        assertTrue(lease.musicWritten(second));
        assertTrue(lease.shortenMusic(2080, true));
        assertEquals(2430, lease.until());
    }

    @Test public void musicBurstGivesTheLastWriteItsOwnGracePeriod() {
        var first = music(0, true);
        assertTrue(lease.musicWritten(first));
        var second = music(20, true);
        assertFalse(lease.musicWritten(first));
        assertFalse(lease.shortenMusic(25, true));
        assertEquals(1520, lease.until());
        assertTrue(lease.musicWritten(second));
        assertTrue(lease.shortenMusic(100, true));
        assertEquals(450, lease.until());
        var third = music(190, false);
        assertEquals(1090, lease.until());
        assertTrue(lease.musicWritten(third));
        assertTrue(lease.shortenMusic(198, true));
        assertEquals(548, lease.until());
    }

    @Test public void failedDisconnectedAndLateMusicWritesKeepTheOriginalDeadline() {
        var failed = music(0, true);
        lease.cancelMatch();
        assertFalse(lease.musicWritten(failed));
        assertFalse(lease.shortenMusic(100, true));
        assertEquals(1500, lease.until());
        var late = music(2000, true);
        assertTrue(lease.musicWritten(late));
        assertFalse(lease.shortenMusic(3200, true));
        assertFalse(lease.shortenMusic(3600, true));
        assertEquals(3500, lease.until());
        var current = music(4000, true);
        assertFalse(lease.musicWritten(failed));
        assertTrue(lease.musicWritten(current));
        lease.cancelMatch();
        assertFalse(lease.shortenMusic(4100, true));
        assertEquals(5500, lease.until());
    }

    @Test public void onlyIsolatedMusicOnAnIdleReadyWatchfaceCanStartShortening() {
        assertNull(lease.incoming(0, relay, volume(), false, false, true, true, true));
        assertNull(lease.incoming(2000, relay, volume(), false, true, false, true, true));
        assertNull(lease.incoming(4000, relay, volume(), false, true, true, true, false));
        assertNull(lease.incoming(6000, null, volume(), false, true, true, true, true));
        assertNull(music(8000, false));
        assertEquals(8900, lease.until());
        assertNull(music(8100, true));
        assertEquals(9600, lease.until());
        assertTrue(lease.musicWritten(music(10000, true)));
        assertNull(lease.incoming(10100, new Object(), volume(), false, true, true, false, true));
        assertFalse(lease.shortenMusic(10200, true));
        assertEquals(11500, lease.until());
    }

    @Test public void watchControlsAndUnrelatedUpdatesCancelPendingMusic() {
        assertTrue(lease.musicWritten(music(0, true)));
        assertNull(reply(50, new Frame(1, new byte[]{0, 1, 0, 32, 3})));
        assertFalse(lease.shortenMusic(100, true));
        assertEquals(1500, lease.until());
        assertTrue(lease.musicWritten(music(2000, true)));
        assertNull(lease.incoming(2050, relay, push(4), true, true, true, false, true));
        assertFalse(lease.shortenMusic(2060, true));
        assertNull(reply(2100, ack(4)));
        assertEquals(3500, lease.until());
        assertNull(lease.incoming(4000, relay, push(5), true, true, true, true, true));
        var pending = reply(4080, ack(5));
        assertNotNull(pending);
        assertNull(music(4090, false));
        assertFalse(lease.forwarded(4100, pending));
        assertEquals(5500, lease.until());
    }

    @Test public void isolatedPushKeepsFullBudgetUntilMatchingAckWasForwarded() {
        for (int id : new int[]{0, 128, 255}) {
            long start = 5_000_000_000L + id * 10_000L;
            wake(start, push(id));
            var match = reply(start + 140, ack(id));
            assertNotNull(match);
            assertEquals(start + 1500, lease.until());
            assertTrue(lease.forwarded(start + 150, match));
            assertEquals(start + 500, lease.until());
            assertFalse(lease.forwarded(start + 170, match));
        }
    }

    @Test public void ackCanArriveBeforeTheUnparkCallback() {
        wake(0, push(33));
        var match = lease.frame(100, relay, false, ack(33), true, true, true, false);
        assertEquals(1600, lease.until());
        assertTrue(lease.forwarded(101, match));
        assertEquals(451, lease.until());
    }

    @Test public void startupOptOutAndActiveUseKeepOrdinaryDeadlines() {
        lease.frame(0, relay, true, push(1), false, true, true, true);
        assertNull(lease.frame(90, relay, false, ack(1), false, true, false, false));
        assertEquals(1590, lease.until());
        lease.frame(2000, relay, true, push(2), true, false, true, true);
        assertNull(reply(2100, ack(2)));
        assertEquals(3500, lease.until());
        lease.frame(4000, relay, true, push(3), true, true, false, false);
        assertNull(reply(4100, ack(3)));
        assertEquals(4900, lease.until());
        lease.frame(6000, relay, true, push(4), true, true, true, false);
        assertNull(reply(6100, ack(4)));
        assertEquals(7500, lease.until());
    }

    @Test public void wrongReplyOrOtherTrafficCannotTrimTheWindow() {
        long now = 0;
        for (Frame other : new Frame[]{ack(4), push(3), new Frame(2, ack(3).payload()),
                new Frame(1, new byte[]{0, 2, 0, 48, 0x7f, 3}), // NACK
                new Frame(1, new byte[]{0, 3, 0, 48, -1, 3}),
                new Frame(1, new byte[]{0, 3, 0, 48, -1, 3, 0}),
                new Frame(1, new byte[]{0, 2, 0, 18, -1, 3})}) {
            wake(now, push(3));
            assertNull(reply(now + 100, other));
            assertNull(reply(now + 200, ack(3)));
            assertEquals(now + 1500, lease.until());
            now += 2000;
        }
    }

    @Test public void malformedPushesAndPhoneSideAcksCannotStartAMatch() {
        long now = 0;
        for (int offset : new int[]{0, 1, 2, 3, 4, 22, 28, 29}) {
            Frame invalid = push(17);
            invalid.payload()[offset]++;
            wake(now, invalid);
            assertNull(reply(now + 50, ack(17)));
            assertEquals(now + 1500, lease.until());
            now += 2000;
        }
        for (Frame invalid : new Frame[]{ack(17), new Frame(3, push(17).payload()),
                new Frame(1, Arrays.copyOf(push(17).payload(), 10)), new Frame(1, new byte[0])}) {
            wake(now, invalid);
            assertNull(reply(now + 50, ack(17)));
            now += 2000;
        }
    }

    @Test public void delayedOrFailedWritesAndExpiredRepliesKeepNormalGrace() {
        wake(0, push(1));
        var match = reply(900, ack(1));
        assertFalse(lease.forwarded(1020, match));
        assertEquals(1500, lease.until());
        wake(2000, push(2));
        assertNull(reply(3100, ack(2)));
        assertEquals(3600, lease.until());
        wake(4000, push(3));
        assertNull(reply(5600, ack(3)));
        assertEquals(6100, lease.until());
        wake(7000, push(4));
        var failed = reply(7100, ack(4));
        lease.cancelMatch();
        assertFalse(lease.forwarded(7200, failed));
        assertEquals(8500, lease.until());
    }

    @Test public void onlyTheSameConnectionAndCurrentWriteCanComplete() {
        wake(0, push(12));
        assertNull(lease.frame(100, new Object(), false, ack(12), true, true, false, false));
        assertEquals(1500, lease.until());
        wake(2000, push(12));
        var stale = reply(2100, ack(12));
        wake(4000, push(12));
        var current = reply(4100, ack(12));
        assertFalse(lease.forwarded(4101, stale));
        assertTrue(lease.forwarded(4102, current));
        assertEquals(4452, lease.until());
    }

    @Test public void retryAfterTimeoutCannotUseALateAckForTheOriginalPush() {
        wake(0, push(3));
        wake(10_000, push(3));
        assertNull(reply(10_050, ack(3)));
        assertNull(reply(10_100, ack(3)));
        assertEquals(11_500, lease.until());
        wake(20_000, push(4));
        assertTrue(lease.forwarded(20_130, reply(20_100, ack(4))));
    }

    @Test public void overlappingPushesAndNotificationsStayProtected() {
        wake(0, push(3));
        wake(5, push(3)); // Retry before wake is applied
        assertNull(reply(100, ack(3)));
        assertEquals(1505, lease.until());
        wake(2000, push(4));
        var match = reply(2150, ack(4));
        var blob = new Frame(1, new byte[]{0, 1, (byte)0xb1, (byte)0xdb, 1});
        lease.frame(2800, relay, true, blob, true, true, false, false);
        assertFalse(lease.forwarded(2850, match));
        assertEquals(3700, lease.until());
        wake(4000, push(5));
        assertTrue(lease.forwarded(4150, reply(4100, ack(5))));
        lease.frame(4250, relay, true, blob, true, true, false, false);
        assertEquals(5150, lease.until());
    }

    @Test public void acknowledgedFollowUpsUseAShortTailAndRespectEarlierGrace() {
        wake(0, push(1));
        assertTrue(lease.forwarded(300, reply(290, ack(1))));
        assertEquals(650, lease.until());
        lease.frame(310, relay, true, push(2), true, true, false, true);
        assertEquals(1210, lease.until());
        var second = reply(320, ack(2));
        assertTrue(second.followUp());
        assertTrue(lease.forwarded(330, second));
        assertEquals(650, lease.until());
        lease.frame(600, relay, true, push(3), true, true, false, true);
        var third = reply(640, ack(3));
        assertTrue(third.followUp());
        assertTrue(lease.forwarded(650, third));
        assertEquals(850, lease.until());
    }

    @Test public void followUpsCannotReduceOtherWorkOrCrossRelayBoundaries() {
        wake(0, push(1));
        assertTrue(lease.forwarded(300, reply(290, ack(1))));
        Object other = new Object();
        lease.frame(350, other, true, push(2), true, true, false, true);
        assertNull(lease.frame(380, other, false, ack(2), true, true, false, true));
        assertEquals(1250, lease.until());
        wake(2000, push(4));
        assertTrue(lease.forwarded(2300, reply(2290, ack(4))));
        lease.frame(2310, relay, true, new Frame(3, new byte[]{1}), true, true, false, true);
        lease.frame(2320, relay, true, push(5), true, true, false, true);
        assertNull(reply(2360, ack(5)));
        assertEquals(3220, lease.until());
    }
}
