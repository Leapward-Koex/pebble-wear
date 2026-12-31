package org.pebbleos.wear;

import org.pebbleos.bridge.Wire;

/** The relay's two IO threads grant time. Only a successfully forwarded ACK can give it back. */
final class PhoneLease {
    private static final int SPP = 1, APP_MESSAGE = 48, PUSH = 1, ACK = 0xff;

    // Identity distinguishes simultaneous writes and re-use of the one-byte transaction ID.
    record Reply(long originalDeadline) {}

    private volatile long until;
    private Object source;
    private int transaction;
    private Reply forwarding;

    long until() { return until; }

    /** Every frame initially gets the usual budget, including the ACK while its write may block. */
    synchronized Reply frame(long now, Object relay, boolean incoming, Wire.Frame frame,
                             boolean adaptive, boolean ready, boolean parked, boolean idleWatchface) {
        long previous = until;
        until = Math.max(previous, now + SleepPolicy.phoneMillis(adaptive, incoming, ready, parked));
        boolean sameRelay = relay != null && relay == source;
        // Any intervening traffic, even another PUSH with the same ID, makes the match ambiguous.
        cancelMatch();
        if (adaptive && ready && relay != null) {
            if (incoming && parked && idleWatchface && now >= previous) {
                int id = pushId(frame);
                // After a timeout the first ACK for a same-ID retry may belong to the old PUSH.
                if (id >= 0 && !(sameRelay && id == transaction)) {
                    source = relay;
                    transaction = id;
                }
            } else if (!incoming && sameRelay && now + SleepPolicy.REPLY_MS < previous
                    && isAck(frame, transaction)) {
                forwarding = new Reply(previous);
            }
        }
        return forwarding;
    }

    synchronized boolean forwarded(long now, Reply reply) {
        if (reply == null || reply != forwarding) return false;
        forwarding = null;
        long deadline = now + SleepPolicy.REPLY_MS;
        if (deadline >= reply.originalDeadline) return false;
        until = deadline;
        return true;
    }

    synchronized void cancelMatch() {
        source = null;
        forwarding = null;
    }

    // SppStream reassembles messages but also forwards incomplete tails on disconnect.
    private static boolean appMessage(Wire.Frame frame, int command) {
        byte[] data = frame.payload();
        return frame.protocol() == SPP && data != null && data.length >= 6
                && ((data[0] & 255) << 8 | (data[1] & 255)) == data.length - 4
                && data[2] == 0 && data[3] == APP_MESSAGE && (data[4] & 255) == command;
    }

    private static int pushId(Wire.Frame frame) {
        if (!appMessage(frame, PUSH)) return -1;
        byte[] data = frame.payload();
        // SPP header, command, transaction, UUID, then a dictionary of length-prefixed tuples.
        // Check boundaries without retaining the UUID or reading keys or values.
        if (data.length < 23) return -1;
        int offset = 23;
        for (int left = data[22] & 255; left > 0; left--) {
            if (offset + 7 > data.length) return -1;
            int length = (data[offset + 5] & 255) | ((data[offset + 6] & 255) << 8);
            offset += 7 + length;
        }
        return offset == data.length ? data[5] & 255 : -1;
    }

    private static boolean isAck(Wire.Frame frame, int transaction) {
        return appMessage(frame, ACK) && frame.payload().length == 6
                && (frame.payload()[5] & 255) == transaction;
    }
}
