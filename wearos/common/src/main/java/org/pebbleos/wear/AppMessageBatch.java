package org.pebbleos.wear;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.BitSet;
import org.pebbleos.bridge.Wire.Frame;

/** One relay, serialized by the caller. The guest may only have room for one full PUSH. */
final class AppMessageBatch {
    interface Port {
        void send(Frame frame, boolean tracked) throws IOException;
        void queued(boolean firstInBatch);
        void acknowledged(PhoneLease.Reply reply);
        void fallback();
    }

    private static final int MAX_QUEUED = 3;
    private static final long MAX_WAIT_MS = 600;

    private final Port port;
    private final ArrayDeque<Frame> queue = new ArrayDeque<>(MAX_QUEUED);
    private final BitSet seen = new BitSet(256);
    private int awaiting = -1;
    private long flushAt;

    AppMessageBatch(Port port) {
        this.port = port;
    }

    void incoming(long now, Frame frame, boolean eligible) throws IOException {
        int id = eligible ? PhoneLease.pushId(frame) : -1;
        if (id < 0 || seen.get(id)
                || queue.size() == MAX_QUEUED || expired(now)) {
            if (awaiting >= 0) fallback();
            port.send(frame, false);
            return;
        }

        seen.set(id);
        if (awaiting < 0) {
            // Keep the entire chain inside the first send's normal guest lease, even
            // if the queue briefly empties between ACKs.
            flushAt = now + MAX_WAIT_MS;
            send(frame, id);
        } else {
            queue.addLast(frame);
            port.queued(seen.cardinality() == 2);
        }
    }

    /** Only release the next PUSH after the real reply has gone to the phone. */
    void replied(long now, Frame frame, boolean eligible, PhoneLease.Reply reply) throws IOException {
        if (awaiting < 0) return;
        if (!eligible || expired(now) || PhoneLease.ackId(frame) != awaiting) {
            fallback();
            return;
        }
        // Commit the first deadline before the next send takes its own allowance.
        if (reply != null) port.acknowledged(reply);
        if (queue.isEmpty()) {
            reset();
        } else {
            Frame next = queue.removeFirst();
            send(next, PhoneLease.pushId(next));
        }
    }

    long deadline() {
        return queue.isEmpty() ? 0 : flushAt;
    }

    void expire(long now, boolean eligible) throws IOException {
        if (awaiting >= 0 && (!eligible || (!queue.isEmpty() && expired(now)))) fallback();
    }

    private boolean expired(long now) {
        // Don't queue behind a lost reply on an otherwise idle connection. No timer is
        // required until there is actually a frame to release.
        return awaiting >= 0 && now >= flushAt;
    }

    private void send(Frame frame, int id) throws IOException {
        awaiting = id;
        try {
            port.send(frame, true);
        } catch (IOException failure) {
            close();
            throw failure;
        }
    }

    private void fallback() throws IOException {
        port.fallback();
        try {
            while (!queue.isEmpty()) port.send(queue.removeFirst(), false);
        } finally {
            reset();
        }
    }

    void close() {
        if (awaiting >= 0) port.fallback();
        reset();
    }

    private void reset() {
        awaiting = -1;
        flushAt = 0;
        seen.clear();
        queue.clear();
    }
}
