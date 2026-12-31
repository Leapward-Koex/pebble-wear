package org.pebbleos.wear;

import org.pebbleos.bridge.Wire;

/** Known phone-to-watch state responses from PebbleOS music_endpoint_types.h. */
final class MusicUpdate {
    private static final int SPP = 1, MUSIC = 32;
    private static final int TRACK = 0x10, PLAYBACK = 0x11, VOLUME = 0x12, PLAYER = 0x13;

    private MusicUpdate() {}

    static boolean isState(Wire.Frame frame) {
        if (frame == null || frame.protocol() != SPP) return false;
        byte[] data = frame.payload();
        if (data == null || data.length < 5 || data[2] != 0 || data[3] != MUSIC
                || ((data[0] & 255) << 8 | (data[1] & 255)) != data.length - 4) return false;

        return switch (data[4]) {
            case TRACK -> {
                // Artist, album, title, then optional duration (u32), count (u16), index (u16).
                int extra = afterStrings(data, 3);
                yield extra == 0 || extra == 4 || extra == 6 || extra == 8;
            }
            case PLAYBACK -> (data.length == 16 || data.length == 17)
                    && (data[5] & 255) <= 4 // State, signed position and rate, shuffle, repeat.
                    && (data[14] & 255) <= 2 && (data[15] & 255) <= 3
                    && (data.length == 16 || (data[16] & 255) <= 1); // Optional skip-seeks flag.
            case VOLUME -> data.length == 6 && (data[5] & 255) <= 100;
            case PLAYER -> afterStrings(data, 2) == 0; // Package and display name.
            default -> false;
        };
    }

    // Only inspect the length prefixes. Never decode or retain metadata.
    private static int afterStrings(byte[] data, int count) {
        int offset = 5;
        for (int i = 0; i < count; i++) {
            if (offset >= data.length) return -1;
            offset += 1 + (data[offset] & 255);
        }
        return data.length - offset;
    }
}
