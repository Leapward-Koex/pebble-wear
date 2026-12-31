package org.pebbleos.wear;

import com.google.android.gms.wearable.DataMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.pebbleos.bridge.WatchOptions;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.*;

public final class CrashReportsTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void consoleSurvivesWriterAndLeavesPixelsAlone() {
        ByteBuffer shared = ByteBuffer.allocateDirect(260 * 260 * 4 + FirmwareConsole.BYTES);
        shared.putInt(260 * 260 * 4 - 4, 0x77ABCDEF);
        shared.position(260 * 260 * 4);
        var reader = new FirmwareConsole(shared.asReadOnlyBuffer());
        assertEquals("", reader.snapshot());
        var writer = new FirmwareConsole(shared);
        writer.append("Booted");
        assertEquals("Booted\n", reader.snapshot());
        for (int i = 0; i < 5000; i++) writer.append("🎵 Track " + i);
        writer.append("App fault! music");
        writer.append(" --> PC: 0x1234 LR: 0xabcd");
        String tail = new FirmwareConsole(shared.asReadOnlyBuffer()).snapshot();
        assertFalse(tail.contains("Booted"));
        assertFalse(tail.contains("�"));
        assertTrue(tail.endsWith("🎵 Track 4999\nApp fault! music\n --> PC: 0x1234 LR: 0xabcd\n"));
        assertTrue(tail.getBytes(StandardCharsets.UTF_8).length < FirmwareConsole.BYTES);
        assertEquals(260 * 260 * 4, shared.position());
        assertEquals(0x77ABCDEF, shared.getInt(260 * 260 * 4 - 4));
    }

    @Test public void giantLineCannotDisplaceEveryOtherLine() {
        var buffer = ByteBuffer.allocate(FirmwareConsole.BYTES);
        var console = new FirmwareConsole(buffer);
        console.append("first");
        console.append("界".repeat(50000));
        console.append("*** PANIC");
        assertTrue(console.snapshot().startsWith("first\n"));
        assertTrue(console.snapshot().endsWith("*** PANIC\n"));
    }

    @Test public void detectsFaultsEvenIfFirmwareKeepsRunning() {
        assertTrue(FirmwareConsole.isFault("fault_handling.c:78 App fault! deadbeef"));
        assertTrue(FirmwareConsole.isFault("Worker fault!"));
        assertTrue(FirmwareConsole.isFault("[BusFault_Handler!]"));
        assertTrue(FirmwareConsole.isFault("*** PANIC"));
        assertFalse(FirmwareConsole.isFault("Opening Music"));
        assertFalse(FirmwareConsole.isFault(" --> PC: 0x1234 LR: 0xabcd"));
    }

    @Test public void reportsPersistNewestFirstAndClear() throws Exception {
        var dir = temporary.getRoot().toPath();
        assertTrue(CrashReports.read(dir).isEmpty());
        for (String report : List.of("old", "third", "second", "newest 🎵")) CrashReports.save(dir, report);
        assertEquals(List.of("newest 🎵", "second", "third"), CrashReports.read(dir));
        CrashReports.clear(dir);
        assertTrue(CrashReports.read(dir).isEmpty());
        CrashReports.clear(dir);
    }

    @Test public void emptyAndFullHistoriesRoundTripWithinWearMessageLimit() throws Exception {
        var dir = temporary.getRoot().toPath();
        for (int count = 0; count <= WatchOptions.REPORT_COUNT; count++) {
            var reports = CrashReports.read(dir);
            var reply = new DataMap();
            reply.putStringArrayList(WatchOptions.CRASH_REPORTS, reports);
            byte[] encoded = reply.toByteArray();
            assertTrue(encoded.length < 100 * 1024);
            assertEquals(reports, DataMap.fromByteArray(encoded).getStringArrayList(WatchOptions.CRASH_REPORTS));
            CrashReports.save(dir, "界".repeat(WatchOptions.REPORT_BYTES / 3));
        }
    }

    @Test public void failedWritePreservesHistoryAndCorruptFileCanBeReplaced() throws Exception {
        var dir = temporary.getRoot().toPath();
        String maximum = "x".repeat(WatchOptions.REPORT_BYTES);
        CrashReports.save(dir, maximum);
        assertThrows(IOException.class, () -> CrashReports.save(dir, maximum + "x"));
        assertEquals(List.of(maximum), CrashReports.read(dir));
        Files.write(dir.resolve("pebble-crashes"), new byte[]{1, 127, 127, 127, 127});
        assertThrows(IOException.class, () -> CrashReports.read(dir));
        CrashReports.save(dir, "recovered");
        assertEquals(List.of("recovered"), CrashReports.read(dir));
    }
}
