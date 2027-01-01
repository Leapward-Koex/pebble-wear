package org.pebbleos.wear;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import org.pebbleos.bridge.Wire.Frame;
import static org.junit.Assert.*;

public final class MusicUpdateTest {
    private static Frame music(int... body) {
        ByteBuffer data = ByteBuffer.allocate(4 + body.length);
        data.putShort((short) body.length).putShort((short) 32);
        for (int b : body) data.put((byte) b);
        return new Frame(1, data.array());
    }

    @Test public void requiresOneCompleteMusicPacket() {
        assertFalse(MusicUpdate.isState(null));
        assertFalse(MusicUpdate.isState(new Frame(1, null)));
        Frame valid = music(0x12, 42);
        assertFalse(MusicUpdate.isState(new Frame(3, valid.payload())));
        for (int n = 0; n < valid.payload().length; n++) {
            assertFalse(MusicUpdate.isState(new Frame(1, Arrays.copyOf(valid.payload(), n))));
        }
        for (int i = 0; i < 4; i++) {
            Frame changed = music(0x12, 42);
            changed.payload()[i]++;
            assertFalse(MusicUpdate.isState(changed));
        }
        assertFalse(MusicUpdate.isState(music()));
        for (int cmd : new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 0x14, 0xff}) {
            assertFalse(MusicUpdate.isState(music(cmd)));
            assertFalse(MusicUpdate.isState(music(cmd, 50)));
        }
    }

    @Test public void trackAcceptsOnlyCompleteOptionalFields() {
        assertTrue(MusicUpdate.isState(music(0x10, 0, 0, 0)));
        int[] base = {0x10, 1, 'A', 0, 2, 0xc3, 0xa9};
        for (int bytes = 0; bytes <= 10; bytes++) {
            Frame track = music(Arrays.copyOf(base, base.length + bytes));
            assertEquals("extra bytes " + bytes, bytes == 0 || bytes == 4 || bytes == 6 || bytes == 8,
                    MusicUpdate.isState(track));
        }
        // The full duration + track count + track index example from the guest endpoint tests.
        assertTrue(MusicUpdate.isState(music(0x10, 3, 'o', 'n', 'e', 3, 't', 'w', 'o',
                5, 't', 'h', 'r', 'e', 'e', 0xaa, 0, 0, 0, 0xaa, 0, 0xaa, 0)));
    }

    @Test public void checksAllStringBoundariesAndUnsignedLengths() {
        assertTrue(MusicUpdate.isState(music(0x13, 0, 0)));
        assertTrue(MusicUpdate.isState(music(0x13, 2, 'i', 'd', 1, 'P')));
        int[] body = new int[1 + 1 + 255 + 1];
        body[0] = 0x13;
        body[1] = 255;
        Arrays.fill(body, 2, 257, 'x');
        assertTrue(MusicUpdate.isState(music(body)));
        for (Frame invalid : new Frame[]{
                music(0x10), music(0x10, 0), music(0x10, 0, 0), music(0x10, 255, 0, 0),
                music(0x10, 0, 3, 0), music(0x10, 0, 0, 2, 'x'),
                music(0x13), music(0x13, 0), music(0x13, 2, 'x'), music(0x13, 0, 1),
                music(0x13, 0, 0, 0)}) {
            assertFalse(MusicUpdate.isState(invalid));
        }
    }

    @Test public void playbackAllowsLegacyAndExtendedFormsOnly() {
        int[] legacy = {0x11, 4, 255, 255, 255, 255, 100, 0, 0, 0, 2, 3};
        assertTrue(MusicUpdate.isState(music(legacy)));
        int[] extended = Arrays.copyOf(legacy, 13);
        for (int flag : new int[]{0, 1}) {
            extended[12] = flag;
            assertTrue(MusicUpdate.isState(music(extended)));
        }
        for (int size : new int[]{1, 10, 11, 14}) {
            assertFalse(MusicUpdate.isState(music(Arrays.copyOf(legacy, size))));
        }
        for (int index : new int[]{1, 10, 11, 12}) {
            int[] unknown = extended.clone();
            unknown[index]++;
            assertFalse(MusicUpdate.isState(music(unknown)));
        }
    }

    @Test public void volumeIsExactlyOnePercentageByte() {
        assertTrue(MusicUpdate.isState(music(0x12, 0)));
        assertTrue(MusicUpdate.isState(music(0x12, 100)));
        assertFalse(MusicUpdate.isState(music(0x12)));
        assertFalse(MusicUpdate.isState(music(0x12, 101)));
        assertFalse(MusicUpdate.isState(music(0x12, 255)));
        assertFalse(MusicUpdate.isState(music(0x12, 0, 0)));
    }
}
