package org.pebbleos.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/** Pebble messages can span QEMU SPP frames or share a frame with other messages. */
public final class SppStream {
    private static final int SPP = 1, HEADER = 4, FRAME_LIMIT = 2048;

    private SppStream() {}

    @FunctionalInterface
    public interface Sink {
        void accept(Wire.Frame frame) throws IOException;
    }

    private static int size(byte[] data, int offset) {
        return HEADER + ((data[offset] & 255) << 8) + (data[offset + 1] & 255);
    }

    public static void pump(InputStream input, Sink sink) throws IOException {
        readUntil(input, frame -> {
            sink.accept(frame);
            return false;
        });
    }

    @FunctionalInterface
    public interface Match {
        boolean matches(Wire.Frame frame) throws IOException;
    }

    /** Buffer at most one SPP message. A one-shot reader can stop after its reply. */
    public static Wire.Frame readUntil(InputStream input, Match match) throws IOException {
        byte[] partial = null;
        int used = 0;
        Wire.Frame frame;
        while ((frame = Wire.read(input)) != null) {
            if (frame.protocol() != SPP) {
                if (match.matches(frame)) return frame;
                continue;
            }
            byte[] data = frame.payload();
            int offset = 0;
            while (offset < data.length) {
                if (partial == null) {
                    int remaining = data.length - offset;
                    // A split length field needs just two bytes before we know the allocation.
                    int length = remaining < 2 ? 2 : size(data, offset);
                    if (length <= remaining) {
                        Wire.Frame complete = length == data.length ? frame
                                : new Wire.Frame(SPP, Arrays.copyOfRange(data, offset, offset + length));
                        if (match.matches(complete)) return complete;
                        offset += length;
                        continue;
                    }
                    partial = new byte[length];
                }
                int count = Math.min(data.length - offset, partial.length - used);
                System.arraycopy(data, offset, partial, used, count);
                offset += count;
                used += count;
                if (used == partial.length) {
                    if (used == 2) {
                        partial = Arrays.copyOf(partial, size(partial, 0));
                    } else {
                        Wire.Frame complete = new Wire.Frame(SPP, partial);
                        if (match.matches(complete)) return complete;
                        partial = null;
                        used = 0;
                    }
                }
            }
        }
        // A clean disconnect may leave an incomplete message. Forward its bytes unchanged.
        if (partial != null) {
            Wire.Frame tail = new Wire.Frame(SPP, Arrays.copyOf(partial, used));
            if (match.matches(tail)) return tail;
        }
        return null;
    }

    /** Restore the QEMU transport limit for a reassembled SPP message. */
    public static void write(Wire.Frame frame, OutputStream output) throws IOException {
        byte[] data = frame.payload();
        if (frame.protocol() != SPP || data.length <= FRAME_LIMIT) {
            frame.write(output);
            return;
        }
        for (int offset = 0; offset < data.length; offset += FRAME_LIMIT) {
            int end = Math.min(offset + FRAME_LIMIT, data.length);
            new Wire.Frame(SPP, Arrays.copyOfRange(data, offset, end)).write(output);
        }
    }
}
