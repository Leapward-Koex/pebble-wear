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
    private enum Kind { KEY, DOWN, FIRST_MOVE, PAN_START, MOVE, UP }
    private record Event(Kind kind, int key, boolean down, int horizontal, int vertical) {}
    private final ArrayDeque<Event> pending = new ArrayDeque<>();
    private final long[] keyDownAt = new long[4];
    private int heldKeys;
    private Event contact;
    private int startHorizontal, startVertical;
    private boolean touching, moved, panning, closed;

    synchronized void key(int key, boolean down) {
        enqueue(new Event(Kind.KEY, key, down, 0, 0));
    }

    synchronized void touch(boolean down, int horizontal, int vertical) {
        Kind kind = Kind.UP;
        if (down && !touching) {
            kind = Kind.DOWN;
            startHorizontal = horizontal;
            startVertical = vertical;
            touching = true;
            moved = false;
            panning = false;
        } else if (down) {
            kind = moved ? Kind.MOVE : Kind.FIRST_MOVE;
            moved = true;
            // PebbleOS starts a pan only after the movement exceeds ten guest pixels.
            if (!panning && Math.max(Math.abs(horizontal - startHorizontal), Math.abs(vertical - startVertical)) > 10) {
                panning = true;
                kind = Kind.PAN_START;
            }
        } else {
            touching = false;
        }
        if ((kind == Kind.MOVE || kind == Kind.PAN_START) && !pending.isEmpty() && pending.getLast().kind == Kind.MOVE) {
            pending.removeLast();
        }
        enqueue(new Event(kind, -1, down, horizontal, vertical));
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
        touching = false;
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
            sink.touch(event.down, event.horizontal, event.vertical);
            contact = event.down ? event : null;
        }
        return true;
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
            sink.touch(false, contact.horizontal, contact.vertical);
            contact = null;
        }
        for (int key = 0; key < keyDownAt.length; key++) {
            if ((heldKeys & (1 << key)) != 0) {
                sendKey(sink, key, false);
            }
        }
    }
}
