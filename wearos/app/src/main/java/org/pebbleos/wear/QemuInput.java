package org.pebbleos.wear;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/** The monitor serializes delivery. Producers only lock the pending input queue. */
final class QemuInput {
    interface Sink {
        void key(int key, boolean down) throws IOException;
        void touch(boolean down, int horizontal, int vertical) throws IOException;
    }

    private static final int MAX_PENDING = 32;
    private static final long MIN_PRESS_NANOS = TimeUnit.MILLISECONDS.toNanos(32);
    private static final long TOUCH_EDGE_NANOS = TimeUnit.MILLISECONDS.toNanos(8);
    private enum Kind { KEY, DOWN, FIRST_MOVE, TAP_CANCEL, PAN_START, MOVE, UP }
    private enum Gesture { IDLE, DOWN, MOVING, DIAGONAL, HORIZONTAL, VERTICAL }
    private record Event(Kind kind, int key, boolean down, int horizontal, int vertical) {}
    private final ArrayDeque<Event> pending = new ArrayDeque<>();
    private final long[] keyDownAt = new long[4];
    private int heldKeys;
    private Event contact;
    private long lastTouchAt;
    private int startHorizontal, startVertical;
    private Gesture gesture = Gesture.IDLE;
    private boolean closed;

    synchronized void key(int key, boolean down) {
        enqueue(new Event(Kind.KEY, key, down, 0, 0));
    }

    synchronized void touch(boolean down, int horizontal, int vertical) {
        Kind kind;
        if (!down) {
            kind = Kind.UP;
            gesture = Gesture.IDLE;
        } else if (gesture == Gesture.IDLE) {
            kind = Kind.DOWN;
            startHorizontal = horizontal;
            startVertical = vertical;
            gesture = Gesture.DOWN;
        } else {
            kind = classifyMove(horizontal, vertical);
            if (!pending.isEmpty() && pending.getLast().kind == Kind.MOVE) {
                pending.removeLast();
            }
        }
        enqueue(new Event(kind, -1, down, horizontal, vertical));
    }

    private Kind classifyMove(int horizontal, int vertical) {
        if (gesture == Gesture.HORIZONTAL || gesture == Gesture.VERTICAL) return Kind.MOVE;
        int dx = Math.abs(horizontal - startHorizontal);
        int dy = Math.abs(vertical - startVertical);
        int major = Math.max(dx, dy);
        // A diagonal excursion can cancel a tap before PebbleOS has an axis to pan on.
        // Preserve both decisions. The first unambiguous point defines zero scroll.
        if (major > 10) {
            if (major > 2 * Math.min(dx, dy)) {
                gesture = dy > dx ? Gesture.VERTICAL : Gesture.HORIZONTAL;
                return Kind.PAN_START;
            }
            if (gesture != Gesture.DIAGONAL) {
                gesture = Gesture.DIAGONAL;
                return Kind.TAP_CANCEL;
            }
        }
        if (gesture == Gesture.DOWN) {
            gesture = Gesture.MOVING;
            return Kind.FIRST_MOVE;
        }
        return Kind.MOVE;
    }

    synchronized boolean verticalPan() {
        return gesture == Gesture.VERTICAL;
    }

    private void enqueue(Event event) {
        // Backpressure on the one-way Binder thread preserves edges during an input storm.
        while (!closed && pending.size() >= MAX_PENDING) {
            try {
                wait();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (!closed) {
            pending.addLast(event);
        }
    }

    synchronized boolean hasPending() {
        return !pending.isEmpty();
    }

    synchronized void stopInput(boolean parked) {
        gesture = Gesture.IDLE;
        if (parked) {
            pending.clear();
            notifyAll();
        }
    }

    synchronized void close() {
        closed = true;
        stopInput(true);
    }

    boolean sendNext(Sink sink) throws IOException, InterruptedException {
        Event event;
        synchronized (this) {
            event = pending.pollFirst();
            if (event == null) {
                return false;
            }
            if (pending.size() == MAX_PENDING - 1) {
                notifyAll();
            }
        }
        if (event.kind == Kind.KEY) {
            sendKey(sink, event.key, event.down);
        } else {
            sendTouch(sink, event);
        }
        return true;
    }

    private void sendTouch(Sink sink, Event event) throws IOException, InterruptedException {
        // QMP acknowledges a write before the guest necessarily reads its single touch register.
        // Give the guest time at gesture boundaries only. Ordinary moves stay unthrottled.
        if (!event.down || contact == null || contact.kind == Kind.DOWN
                || contact.kind == Kind.TAP_CANCEL || contact.kind == Kind.PAN_START) {
            long elapsed = System.nanoTime() - lastTouchAt;
            if (lastTouchAt != 0 && elapsed < TOUCH_EDGE_NANOS) {
                TimeUnit.NANOSECONDS.sleep(TOUCH_EDGE_NANOS - elapsed);
            }
        }
        sink.touch(event.down, event.horizontal, event.vertical);
        lastTouchAt = System.nanoTime();
        contact = event.down ? event : null;
    }

    private void sendKey(Sink sink, int key, boolean down) throws IOException, InterruptedException {
        int mask = 1 << key;
        if (!down && (heldKeys & mask) != 0) {
            long elapsed = System.nanoTime() - keyDownAt[key];
            if (elapsed < MIN_PRESS_NANOS) {
                TimeUnit.NANOSECONDS.sleep(MIN_PRESS_NANOS - elapsed);
            }
        }
        sink.key(key, down);
        if (down) {
            keyDownAt[key] = System.nanoTime();
            heldKeys |= mask;
        } else {
            heldKeys &= ~mask;
        }
    }

    void releaseHeld(Sink sink) throws IOException, InterruptedException {
        if (contact != null) {
            sendTouch(sink, new Event(Kind.UP, -1, false, contact.horizontal, contact.vertical));
        }
        for (int key = 0; key < keyDownAt.length; key++) {
            if ((heldKeys & (1 << key)) != 0) {
                sendKey(sink, key, false);
            }
        }
    }
}
