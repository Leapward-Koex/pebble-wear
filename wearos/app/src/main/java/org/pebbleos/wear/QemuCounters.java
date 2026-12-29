package org.pebbleos.wear;

import android.os.SystemClock;

final class QemuCounters {
    // Each direction has one writer: the RPC reader or the serialized command sender.
    private volatile long generatedFrames;
    private volatile long hostPackets;
    private volatile long guestPackets;
    private volatile long hostBytes;
    private volatile long guestBytes;
    private volatile long motionSamples;
    private long runningSince = -1;
    private long accumulatedMillis;
    private long parks;

    void sent(int kind, int bytes) {
        hostBytes += bytes;
        if (kind == 3) {
            motionSamples++;
        }
        hostPackets++;
    }

    void received(int bytes, boolean frameReady) {
        guestBytes += bytes;
        if (frameReady) {
            generatedFrames++;
        }
        guestPackets++;
    }

    synchronized void resumed() {
        if (runningSince < 0) {
            runningSince = SystemClock.elapsedRealtime();
        }
    }

    synchronized void parked() {
        if (runningSince >= 0) {
            stopped();
            parks++;
        }
    }

    synchronized void stopped() {
        if (runningSince >= 0) {
            accumulatedMillis += SystemClock.elapsedRealtime() - runningSince;
            runningSince = -1;
        }
    }

    synchronized long runningMillis() {
        return accumulatedMillis + (runningSince < 0 ? 0 : SystemClock.elapsedRealtime() - runningSince);
    }

    synchronized long parks() { return parks; }
    long generatedFrames() { return generatedFrames; }
    long hostPackets() { return hostPackets; }
    long guestPackets() { return guestPackets; }
    long hostBytes() { return hostBytes; }
    long guestBytes() { return guestBytes; }
    long motionSamples() { return motionSamples; }
}
