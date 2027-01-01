package org.pebbleos.wear;

import org.pebbleos.bridge.Wire;

/** The relay grants ordinary phone time first, then releases only confirmed, isolated work. */
final class PhoneLease {
    private static final int SPP = 1, APP_MESSAGE = 48, PUSH = 1, ACK = 0xff;
    private static final long FIRST_MS = 350, FOLLOW_UP_MS = 200;
    private static final long MUSIC_MS = 350;

    // Identity distinguishes simultaneous writes and re-use of the one-byte transaction ID.
    record Reply(long originalDeadline, Object relay, boolean followUp, long floor) {}

    // Unlike AppMessages, music state updates have no transaction ID or reply.
    // The token identifies the exact write without keeping a copy of any metadata.
    static final class MusicWrite {
        private final Object relay;
        private boolean written, shortened;

        private MusicWrite(Object relay) { this.relay = relay; }
    }

    private MusicWrite music;
    private volatile long until;
    private long floor;
    private Object source, completedRelay;
    private boolean followUp;
    private int transaction;
    private Reply forwarding;

    long until() { return until; }

    synchronized MusicWrite incoming(long now, Object relay, Wire.Frame frame, boolean trackedPush,
                                     boolean adaptive, boolean ready, boolean parked, boolean idleWatchface) {
        // Only a fresh wake or a sequence containing exclusively music is eligible.
        // A second update before resume supersedes the first provisional allowance.
        boolean isolated = parked && now >= until;
        boolean continuing = music != null && music.written && music.relay == relay && now < until;
        boolean candidate = adaptive && ready && idleWatchface && relay != null && !trackedPush
                && (isolated || continuing) && MusicUpdate.isState(frame);
        frame(now, trackedPush ? relay : null, true, frame, adaptive, ready, parked, idleWatchface);
        if (!candidate) return null;
        music = new MusicWrite(relay);
        return music;
    }

    synchronized boolean musicWritten(MusicWrite write) {
        if (write == null || write != music || write.written) return false;
        write.written = true;
        return true;
    }

    /** Run after either the successful socket write or the guest's running callback. */
    synchronized boolean shortenMusic(long now, boolean running) {
        if (!running || music == null || !music.written || music.shortened || now + MUSIC_MS >= until) {
            return false;
        }
        until = now + MUSIC_MS;
        music.shortened = true;
        return true;
    }

    /** Every frame initially gets the usual budget, including the ACK while its write may block. */
    synchronized Reply frame(long now, Object relay, boolean incoming, Wire.Frame frame,
                             boolean adaptive, boolean ready, boolean parked, boolean idleWatchface) {
        long previous = until;
        until = Math.max(previous, now + SleepPolicy.phoneMillis(adaptive, incoming, ready, parked));
        boolean eligible = adaptive && ready && relay != null;
        boolean sameRelay = eligible && relay == source;
        if (!incoming && sameRelay && now + SleepPolicy.REPLY_MS < previous
                && ackId(frame) == transaction) {
            forwarding = new Reply(previous, relay, followUp, floor);
            source = null;
            return forwarding;
        }

        // Continue only a positively acknowledged sequence. Never trim unrelated phone time.
        boolean next = eligible && completedRelay == relay && now < previous;
        boolean first = parked && now >= previous;
        int id = eligible && incoming && idleWatchface && (first || next) ? pushId(frame) : -1;
        cancelMatch();
        // After a timeout the first ACK for a same-ID retry may belong to the old PUSH.
        if (id >= 0 && !(sameRelay && id == transaction)) {
            source = relay;
            transaction = id;
            followUp = next;
            floor = next ? previous : 0;
        }
        return null;
    }

    synchronized boolean forwarded(long now, Reply reply) {
        if (reply == null || reply != forwarding) return false;
        forwarding = null;
        if (now + SleepPolicy.REPLY_MS >= reply.originalDeadline) return false;
        completedRelay = reply.relay;
        // Give earlier callback work its promised grace even for tightly spaced updates.
        until = Math.max(reply.floor, now + (reply.followUp ? FOLLOW_UP_MS : FIRST_MS));
        return true;
    }

    synchronized void cancelMatch() {
        music = null;
        source = null;
        completedRelay = null;
        forwarding = null;
    }

    // SppStream reassembles messages but also forwards incomplete tails on disconnect.
    static boolean isAppMessage(Wire.Frame frame) {
        byte[] data = frame.payload();
        return frame.protocol() == SPP && data != null && data.length >= 4
                && data[2] == 0 && data[3] == APP_MESSAGE;
    }

    private static boolean appMessage(Wire.Frame frame, int command) {
        byte[] data = frame.payload();
        return isAppMessage(frame) && data.length >= 6
                && ((data[0] & 255) << 8 | (data[1] & 255)) == data.length - 4
                && (data[4] & 255) == command;
    }

    static int pushId(Wire.Frame frame) {
        if (!appMessage(frame, PUSH)) return -1;
        byte[] data = frame.payload();
        // SPP header, command, transaction, UUID, then a dictionary of length-prefixed tuples.
        // Check boundaries without retaining the UUID or reading keys or values.
        if (data.length < 23 || data.length > 2048) return -1;
        int offset = 23;
        for (int left = data[22] & 255; left > 0; left--) {
            if (offset + 7 > data.length) return -1;
            int length = (data[offset + 5] & 255) | ((data[offset + 6] & 255) << 8);
            offset += 7 + length;
        }
        return offset == data.length ? data[5] & 255 : -1;
    }

    static int ackId(Wire.Frame frame) {
        return appMessage(frame, ACK) && frame.payload().length == 6 ? frame.payload()[5] & 255 : -1;
    }

}
