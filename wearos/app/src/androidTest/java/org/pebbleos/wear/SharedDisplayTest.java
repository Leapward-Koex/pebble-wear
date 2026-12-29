package org.pebbleos.wear;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public final class SharedDisplayTest {
    @Test public void unchangedFramesStillCompleteWithoutRepublishingPixels() throws Exception {
        assumeTrue(BuildConfig.SHARED_FRAMEBUFFER);
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = File.createTempFile("test-frame", ".bin", context.getCacheDir());
        try (SharedDisplay display = new SharedDisplay(file);
             RandomAccessFile backing = new RandomAccessFile(file, "rw")) {
            ByteBuffer producer = backing.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, backing.length())
                    .order(ByteOrder.nativeOrder());
            ByteBuffer output = ByteBuffer.allocateDirect(FirmwareService.FRAME_BYTES);
            producer.putInt(0, 2);
            assertTrue(display.update());
            assertEquals(1, display.copy(output, 0));
            producer.putInt(0, 4);
            output.clear();
            assertTrue(display.update());
            assertEquals(1, display.copy(output, 1));
            assertEquals(0, output.position());

            long previous = 1;
            for (int offset : new int[]{4, 8, 12, 16 + 130 * 260 + 130}) {
                producer.putInt(0, (int) (previous * 2 + 3));
                producer.put(offset, (byte) 1);
                assertFalse(display.update());
                assertEquals(previous, display.copy(output, previous));
                producer.putInt(0, (int) (previous * 2 + 4));
                assertTrue(display.update());
                assertEquals(previous + 1, display.copy(output, previous));
                previous++;
            }
        } finally {
            file.delete();
        }
    }
}
