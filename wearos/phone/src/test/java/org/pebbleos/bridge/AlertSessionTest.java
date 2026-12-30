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
    private final List<Frame> phone = new ArrayList<>(), guest = new ArrayList<>();
    private final List<Boolean> muted = new ArrayList<>(), pulses = new ArrayList<>();
    private final List<String> recent = new ArrayList<>();
    private final Frame message = demo(0xfedc);
    private long clock;
    private final AlertSession session = new AlertSession(this, () -> clock);
    private State current = new State(DEFAULT, true, false, false);

    @Override public State state() { return current; }
    @Override public void phone(Frame frame) { phone.add(frame); }
    @Override public void firmware(Frame frame, boolean mute) { guest.add(frame); muted.add(mute); }
    @Override public void recent(String app) { recent.add(app); }
    @Override public void onHold(boolean vibrate) { pulses.add(vibrate); }

    private void sleep() { current = new State(DEFAULT, false, true, false); }

    private void wake() throws IOException {
        current = new State(DEFAULT, true, false, false);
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

    @Test public void nativeExceptionsHybridAndDndAcknowledgeOnlyThePebbleCopy() throws Exception {
        Settings wear = new Settings(WEAR, PEBBLE, true, true, true, Set.of());
        Settings hybrid = new Settings(HYBRID, PEBBLE, true, true, true, Set.of());
        Settings except = new Settings(PEBBLE, PEBBLE, true, true, true, Set.of(source(message).toLowerCase()));
        for (State suppress : List.of(new State(wear, true, false, false), new State(hybrid, false, false, false),
                new State(hybrid, false, true, false), new State(DEFAULT, false, true, true),
                new State(except, true, false, false))) {
            current = suppress;
            session.fromPhone(message);
            assertEquals(1, ackStatus(phone.remove(0), token(message)));
            assertTrue(guest.isEmpty());
            assertTrue(pulses.isEmpty());
            assertFalse(session.hasPending());
        }
        current = new State(hybrid, true, false, false);
        session.fromPhone(message);
        assertSame(message, guest.get(0));
        current = new State(new Settings(PEBBLE, PEBBLE, false, false, true, Set.of()), false, true, true);
        session.fromPhone(message);
        assertSame(message, guest.get(1));
    }

    @Test public void oneBuzzAndOneMutedCardAcrossRetriesAndTwoWakes() throws Exception {
        sleep();
        session.fromPhone(message);
        session.fromPhone(message);
        assertEquals(List.of(true), pulses);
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

    @Test public void phoneSilentOrMutedSettingsNeverRequestAnArrivalBuzz() throws Exception {
        sleep();
        message.payload()[27 + 39] |= 0x40;
        session.fromPhone(message);
        for (String vibration : List.of(WEAR, OFF)) {
            Settings settings = new Settings(PEBBLE, vibration, true, true, true, Set.of());
            current = new State(settings, false, true, false);
            session.fromPhone(demo(1));
            current = new State(settings, true, false, false);
            session.fromPhone(demo(2));
        }
        assertEquals(List.of(false, false, false), pulses);
        assertEquals(List.of(true, true), muted);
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
        current = new State(new Settings(PEBBLE, PEBBLE, true, true, false, Set.of()), false, true, false);
        session.fromPhone(message);
        session.fromPhone(withdrawal());
        assertEquals(2, phone.size());
        assertTrue(guest.isEmpty());
        wake();
        assertEquals(key(message), key(guest.get(0)));
    }

    @Test public void pendingAlertsRespectChangesToDndAndMode() throws Exception {
        for (State changed : List.of(new State(DEFAULT, true, false, true),
                new State(new Settings(WEAR, PEBBLE, true, true, true, Set.of()), false, true, false))) {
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
