package org.pebbleos.bridge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.pebbleos.bridge.AlertSession.State;
import org.pebbleos.bridge.Wire.Frame;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.AlertOptions.*;
import static org.pebbleos.bridge.PebbleNotifications.*;

public final class AlertSessionTest implements AlertSession.Port {
    private static final Settings DEFAULT = new Settings(PEBBLE, PEBBLE, true, true, true, Set.of());
    private static final Settings MIXED = new Settings(HYBRID, PEBBLE, true, true, true, Set.of());
    private record Card(String key, String source, Frame frame, boolean silent) {}
    private final List<Card> cards = new ArrayList<>();
    private final List<String> dismissed = new ArrayList<>();
    private int clears;
    private final List<Frame> phone = new ArrayList<>(), guest = new ArrayList<>();
    private final List<Boolean> muted = new ArrayList<>(), pulses = new ArrayList<>();
    private final List<Boolean> ambientWakes = new ArrayList<>();
    private final List<Boolean> hostPulses = new ArrayList<>();
    private boolean pulseAvailable = true, localAllowed = true;
    private final List<String> recent = new ArrayList<>();
    private final Frame message = demo(0xfedc);
    private long clock;
    private final AlertSession session = new AlertSession(this, () -> clock);
    private State current = new State(DEFAULT, Display.FOREGROUND, false);

    @Override public State state() { return current; }
    @Override public void phone(Frame frame) { phone.add(frame); }
    @Override public void firmware(Frame frame, boolean mute) { guest.add(frame); muted.add(mute); }
    @Override public void recent(String app) { recent.add(app); }
    @Override public void onHold(boolean vibrate) { pulses.add(vibrate); }
    @Override public boolean localWear(String key, String source, Frame frame, boolean silent) {
        if (!localAllowed) return false;
        cards.add(new Card(key, source, frame, silent));
        return true;
    }
    @Override public void dismissLocal(String key) { dismissed.add(key); }
    @Override public void clearLocal() { clears++; }
    @Override public boolean onHostAlert(boolean wake, boolean vibrate) {
        (wake ? ambientWakes : hostPulses).add(vibrate);
        return pulseAvailable;
    }

    private void sleep() { current = new State(DEFAULT, Display.ASLEEP, false); }

    private void wake() throws IOException {
        current = new State(DEFAULT, Display.FOREGROUND, false);
        session.refresh();
    }

    private Frame withdrawal() {
        byte[] data = Arrays.copyOf(message.payload(), 25);
        data[1] = 21;
        data[4] = 4;
        return new Frame(1, data);
    }

    @Test public void awakeMessagesAndUnrelatedTrafficPassThroughWithOriginalTokens() throws Exception {
        Frame control = new Frame(3, new byte[]{1});
        session.fromPhone(control);
        session.fromPhone(message);
        session.fromPhone(message);
        assertEquals(List.of(control, message, message), guest);
        assertEquals(List.of(false, false, false), muted);
        assertTrue(phone.isEmpty());
        Frame reply = ack(message);
        session.fromWatch(reply);
        session.fromWatch(control);
        assertEquals(List.of(reply, control), phone);
        assertEquals(source(message), recent.get(0));
    }

    @Test public void nativeExceptionsAndDndAcknowledgeWithoutPostingAnotherCard() throws Exception {
        Settings wear = new Settings(WEAR, PEBBLE, true, true, true, Set.of());
        Settings hybridExcept = new Settings(HYBRID, PEBBLE, true, true, true, Set.of(source(message)));
        Settings except = new Settings(PEBBLE, PEBBLE, true, true, true, Set.of(source(message).toLowerCase()));
        for (State suppress : List.of(new State(wear, Display.FOREGROUND, false),
                new State(hybridExcept, Display.BACKGROUND, false), new State(hybridExcept, Display.AMBIENT, false),
                new State(wear, Display.AMBIENT, false), new State(except, Display.AMBIENT, false),
                new State(DEFAULT, Display.AMBIENT, true), new State(MIXED, Display.AMBIENT, true),
                new State(MIXED, Display.ASLEEP, true), new State(DEFAULT, Display.ASLEEP, true),
                new State(except, Display.FOREGROUND, false))) {
            current = suppress;
            session.fromPhone(message);
            assertEquals(1, ackStatus(phone.remove(0), token(message)));
            assertTrue(guest.isEmpty());
            assertTrue(cards.isEmpty());
            assertTrue(pulses.isEmpty());
            assertTrue(ambientWakes.isEmpty());
            assertFalse(session.hasPending());
        }
        current = new State(MIXED, Display.FOREGROUND, false);
        session.fromPhone(message);
        assertSame(message, guest.get(0));
        current = new State(new Settings(PEBBLE, PEBBLE, false, false, true, Set.of()), Display.ASLEEP, true);
        Frame allowed = demo(2);
        session.fromPhone(allowed);
        assertSame(allowed, guest.get(1));
        assertTrue(ambientWakes.isEmpty());
    }

    @Test public void hybridUsesPebbleForForegroundAndAodEvenWithRaiseOn() throws Exception {
        current = new State(MIXED, Display.FOREGROUND, false);
        session.fromPhone(message);
        current = new State(MIXED, Display.AMBIENT, false);
        Frame second = demo(2);
        session.fromPhone(second);
        assertSame(message, guest.get(0));
        assertArrayEquals(muted(second).payload(), guest.get(1).payload());
        assertEquals(List.of(true), ambientWakes);
        assertTrue(cards.isEmpty());
        assertTrue(phone.isEmpty());
        assertFalse(session.hasPending());
    }

    @Test public void hiddenHybridPostsLocallyAndDoesNotReplayOnWristRaise() throws Exception {
        for (Display hidden : List.of(Display.ASLEEP, Display.BACKGROUND)) {
            Frame incoming = demo(7);
            current = new State(MIXED, hidden, false);
            session.fromPhone(incoming);
            assertEquals(new Card(key(incoming), source(incoming), incoming, false), cards.remove(0));
            assertEquals(1, ackStatus(phone.remove(0), token(incoming)));
            assertFalse(session.hasPending());
            current = new State(MIXED, Display.FOREGROUND, false);
            session.refresh();
            session.fromPhone(incoming);
            assertEquals(1, ackStatus(phone.remove(0), token(incoming)));
        }
        assertTrue(cards.isEmpty());
        assertTrue(guest.isEmpty());
        assertTrue(pulses.isEmpty());
        assertTrue(ambientWakes.isEmpty());
    }

    @Test public void hybridRetryAfterLeavingPebbleDoesNotStackWearCard() throws Exception {
        for (Display visible : List.of(Display.FOREGROUND, Display.AMBIENT)) {
            Frame incoming = demo(1);
            current = new State(MIXED, visible, false);
            session.fromPhone(incoming);
            current = new State(MIXED, Display.BACKGROUND, false);
            Frame retry = new Frame(1, incoming.payload().clone());
            retry.payload()[5]++;
            session.fromPhone(retry);
            assertEquals(1, ackStatus(phone.remove(0), token(retry)));
            assertTrue(cards.isEmpty());
        }
        assertEquals(2, guest.size());
    }

    @Test public void hybridUpdatesUseOneKeyAndHonorPhoneWithdrawalsAndHistoryClears() throws Exception {
        current = new State(MIXED, Display.BACKGROUND, false);
        session.fromPhone(message);
        var edit = new Frame(1, message.payload().clone());
        edit.payload()[5]++;
        session.fromPhone(edit);
        assertEquals(List.of(new Card(key(message), source(message), message, false),
                new Card(key(message), source(message), edit, true)), cards);
        session.fromPhone(withdrawal());
        assertEquals(List.of(key(message)), dismissed);
        current = new State(MIXED, Display.AMBIENT, false);
        session.fromPhone(message);
        assertEquals(List.of(true), ambientWakes);
        Frame clear = new Frame(1, new byte[]{0, 4, (byte) 0xb1, (byte) 0xdb, 5, 3, 4, 4});
        session.fromPhone(clear);
        assertEquals(1, clears);
        assertSame(clear, guest.get(2));
    }

    @Test public void hybridHonorsSilentAlertsAndDismissalPreferences() throws Exception {
        current = new State(new Settings(HYBRID, OFF, false, true, false, Set.of()), Display.ASLEEP, false);
        session.fromPhone(message);
        session.fromPhone(withdrawal());
        assertTrue(dismissed.isEmpty());
        current = new State(MIXED, Display.BACKGROUND, false);
        Frame silent = demo(2);
        silent.payload()[27 + 39] |= 0x40;
        session.fromPhone(silent);
        current = new State(new Settings(HYBRID, PEBBLE, false, false, true, Set.of()), Display.ASLEEP, true);
        session.fromPhone(demo(3));
        assertEquals(3, cards.size());
        assertTrue(cards.stream().allMatch(Card::silent));
        assertTrue(guest.isEmpty());
    }

    @Test public void pebbleOnlyNeverGeneratesWearCards() throws Exception {
        for (Display display : Display.values()) {
            current = new State(DEFAULT, display, false);
            session.fromPhone(demo(1));
        }
        wake();
        assertEquals(4, guest.size());
        assertTrue(cards.isEmpty());
    }

    @Test public void deniedHybridChannelKeepsAMutedPebbleCopyAndReturnsRealAck() throws Exception {
        current = new State(MIXED, Display.BACKGROUND, false);
        localAllowed = false;
        session.fromPhone(message);
        assertTrue(cards.isEmpty());
        assertTrue(phone.isEmpty());
        assertEquals(List.of(true), muted);
        assertArrayEquals(muted(message).payload(), guest.get(0).payload());
        session.fromWatch(ack(guest.get(0)));
        assertEquals(1, ackStatus(phone.get(0), token(message)));
    }

    @Test public void switchingToHybridWhileHeldReleasesOneSilentCard() throws Exception {
        sleep();
        session.fromPhone(message);
        current = new State(MIXED, Display.ASLEEP, false);
        session.refresh();
        assertEquals(List.of(new Card(key(message), source(message), message, true)), cards);
        assertFalse(session.hasPending());
        assertEquals(List.of(true), pulses);
        assertTrue(guest.isEmpty());
    }

    @Test public void ambientWakesAndDeliversImmediatelyWithEitherWristRaiseSetting() throws Exception {
        for (boolean raise : List.of(true, false)) {
            var settings = new Settings(PEBBLE, PEBBLE, raise, true, true, Set.of());
            current = new State(settings, Display.AMBIENT, false);
            Frame incoming = demo(13);
            session.fromPhone(incoming);
            assertEquals(List.of(true), ambientWakes);
            assertTrue(pulses.isEmpty());
            assertFalse(session.hasPending());
            assertTrue(phone.isEmpty());
            assertTrue(muted.remove(0));
            Frame delivered = guest.remove(0);
            assertArrayEquals(muted(incoming).payload(), delivered.payload());
            session.fromWatch(ack(delivered));
            assertArrayEquals(ack(incoming).payload(), phone.remove(0).payload());
            wake();
            assertTrue(guest.isEmpty());
            ambientWakes.clear();
        }
    }

    @Test public void ambientRetryDuringAndAfterWakeDoesNotAlertTwice() throws Exception {
        current = new State(DEFAULT, Display.AMBIENT, false);
        session.fromPhone(message);
        Frame retry = new Frame(1, message.payload().clone());
        retry.payload()[5]++;
        session.fromPhone(retry);
        wake();
        session.fromPhone(retry);
        assertEquals(List.of(true), ambientWakes);
        assertEquals(List.of(true, true, true), muted);
        assertEquals(token(retry), token(guest.get(2)));
        current = new State(DEFAULT, Display.AMBIENT, false);
        clock += 30_000;
        session.fromPhone(message);
        assertEquals(List.of(true, true), ambientWakes);
    }

    @Test public void silentOrDndAllowedDeliveryDoesNotWakeAmbientDisplay() throws Exception {
        current = new State(DEFAULT, Display.AMBIENT, false);
        message.payload()[27 + 39] |= 0x40;
        session.fromPhone(message);
        current = new State(new Settings(PEBBLE, PEBBLE, true, false, true, Set.of()), Display.AMBIENT, true);
        session.fromPhone(demo(1));
        assertEquals(List.of(true, true), muted);
        assertTrue(ambientWakes.isEmpty());
        assertTrue(pulses.isEmpty());
    }

    @Test public void ambientWakeHonorsVibrationChoiceAndSkipsUnrelatedTraffic() throws Exception {
        for (String vibration : List.of(WEAR, OFF)) {
            var settings = new Settings(PEBBLE, vibration, true, true, true, Set.of());
            current = new State(settings, Display.AMBIENT, false);
            session.fromPhone(demo(1));
        }
        session.fromPhone(withdrawal());
        session.fromPhone(new Frame(3, new byte[]{1}));
        assertEquals(List.of(true, false), ambientWakes);
        assertEquals(List.of(true, true, false, false), muted);
        assertTrue(pulses.isEmpty());
    }

    @Test public void ambientDemoWakesAndReceivesTheRealAckLocally() throws Exception {
        current = new State(DEFAULT, Display.AMBIENT, false);
        var result = session.demo();
        assertEquals(List.of(true), ambientWakes);
        assertEquals(List.of(true), muted);
        session.fromWatch(ack(guest.get(0)));
        assertEquals(1, result.get().intValue());
        assertTrue(phone.isEmpty());
        assertFalse(session.hasPending());
    }

    @Test public void ambientPulseFailurePreservesFirmwareVibrationOnlyWhenEnabled() throws Exception {
        pulseAvailable = false;
        current = new State(DEFAULT, Display.AMBIENT, false);
        session.fromPhone(message);
        assertSame(message, guest.get(0));
        current = new State(new Settings(PEBBLE, OFF, true, true, true, Set.of()), Display.AMBIENT, false);
        session.fromPhone(demo(7));
        assertEquals(List.of(true, false), ambientWakes);
        assertEquals(List.of(false, true), muted);
    }

    @Test public void oneBuzzAndOneMutedCardAcrossRetriesAndTwoWakes() throws Exception {
        sleep();
        session.fromPhone(message);
        session.fromPhone(message);
        assertEquals(List.of(true), pulses);
        assertTrue(ambientWakes.isEmpty());
        assertTrue(session.hasPending());
        assertTrue(guest.isEmpty());
        assertEquals(2, phone.size());
        wake();
        wake();
        assertFalse(session.hasPending());
        assertEquals(List.of(true), muted);
        assertEquals(key(message), key(guest.get(0)));
        session.fromWatch(ack(guest.get(0)));
        assertEquals(2, phone.size());
    }

    @Test public void wearVibrationUsesHostWithoutAMirroredCardAndHonorsMute() throws Exception {
        sleep();
        message.payload()[27 + 39] |= 0x40;
        session.fromPhone(message);
        for (String vibration : List.of(WEAR, OFF)) {
            Settings settings = new Settings(PEBBLE, vibration, true, true, true, Set.of());
            current = new State(settings, Display.ASLEEP, false);
            session.fromPhone(demo(1));
            current = new State(settings, Display.FOREGROUND, false);
            session.fromPhone(demo(2));
        }
        assertEquals(List.of(false, true, false), pulses);
        assertEquals(List.of(true), hostPulses);
        assertEquals(List.of(true, true), muted);
        assertTrue(cards.isEmpty());
        wake();
        assertEquals(5, guest.size());
        assertFalse(muted.contains(false));
    }

    @Test public void withdrawnOrClearedMessagesCannotResurfaceOnWake() throws Exception {
        sleep();
        Frame delete = withdrawal();
        session.fromPhone(message);
        session.fromPhone(delete);
        wake();
        assertEquals(List.of(delete), guest);
        sleep();
        session.fromPhone(message);
        Frame clear = new Frame(1, new byte[]{0, 4, (byte) 0xb1, (byte) 0xdb, 5, 3, 4, 4});
        session.fromPhone(clear);
        wake();
        assertEquals(List.of(delete, clear), guest);
    }

    @Test public void ignoringPhoneDismissalKeepsTheHeldMessage() throws Exception {
        current = new State(new Settings(PEBBLE, PEBBLE, true, true, false, Set.of()), Display.ASLEEP, false);
        session.fromPhone(message);
        session.fromPhone(withdrawal());
        assertEquals(2, phone.size());
        assertTrue(guest.isEmpty());
        wake();
        assertEquals(key(message), key(guest.get(0)));
    }

    @Test public void pendingAlertsRespectChangesToDndAndMode() throws Exception {
        for (State changed : List.of(new State(DEFAULT, Display.FOREGROUND, true),
                new State(new Settings(WEAR, PEBBLE, true, true, true, Set.of()), Display.ASLEEP, false))) {
            sleep();
            session.fromPhone(message);
            current = changed;
            session.refresh();
            assertFalse(session.hasPending());
            wake();
            assertTrue(guest.isEmpty());
        }
    }

    @Test public void overflowAndExpiredMessagesGoToFirmwareSilently() throws Exception {
        sleep();
        for (int i = 0; i < 13; i++) session.fromPhone(demo(i));
        assertEquals(1, guest.size());
        clock = AlertSession.HOLD_MS - 1;
        session.refresh();
        assertEquals(1, guest.size());
        clock++;
        session.refresh();
        assertEquals(13, guest.size());
        assertFalse(muted.contains(false));
        assertFalse(session.hasPending());
        wake();
        assertEquals(13, guest.size());
    }

    @Test public void demoAckIsLocalEvenWhenRealTrafficUsesTheSameToken() throws Exception {
        var result = session.demo();
        Frame sample = guest.get(0);
        Frame actual = demo(token(sample));
        session.fromPhone(actual);
        Frame forwarded = guest.get(1);
        assertNotEquals(token(sample), token(forwarded));
        session.fromWatch(ack(forwarded));
        assertFalse(result.isDone());
        assertArrayEquals(ack(actual).payload(), phone.get(0).payload());
        session.fromWatch(ack(sample));
        assertEquals(1, result.get().intValue());
        assertEquals(1, phone.size());
    }

    @Test public void sleepingDemoUsesSameHoldAndDoesNotLeakIntoPhone() throws Exception {
        sleep();
        assertNull(session.demo());
        assertTrue(guest.isEmpty());
        wake();
        assertEquals(List.of(true), muted);
        session.fromWatch(ack(guest.get(0)));
        assertTrue(phone.isEmpty());
        assertTrue(recent.isEmpty());
    }

    @Test public void disconnectDropsHeldDataAndFinishesPendingDemo() throws Exception {
        var result = session.demo();
        sleep();
        session.fromPhone(message);
        session.close();
        assertTrue(result.isCompletedExceptionally());
        assertFalse(session.hasPending());
        wake();
        assertEquals(1, guest.size());
        assertThrows(IOException.class, session::demo);
    }
}
