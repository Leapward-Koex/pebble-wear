package org.pebbleos.wear;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class GuestCpuStatsTest {
    private static final String RUN = "run                52 ms (5 %)";
    private static final String WFI = "wfi               947 ms (94 %)";
    private static final String TOTAL = "total            1000 ms";
    private static final String CPU_REPLY = "pebble> sys cpustats\r\n" +
            RUN + "\r\n" + WFI + "\r\n" + TOTAL + "\r\npebble> ";
    private static final String APP_REPLY = "pebble> app active\r\napp name: Example\r\n" +
            "is watchface: 1\r\nvisibility: 1\r\nbank: -1\r\npebble> ";

    @Test public void parsesMillisecondsRatherThanRoundedPercentages() {
        GuestCpuStats stats = GuestCpuStats.parse(RUN, WFI, TOTAL);
        assertNotNull(stats);
        assertEquals(52, stats.runMillis);
        assertEquals(947, stats.idleMillis);
        assertEquals(1000, stats.totalMillis);
        assertNotNull(GuestCpuStats.parse("run 0 ms (0 %)", "wfi 3000000000 ms (100 %)", "total 3000000000 ms"));
    }

    @Test public void logCapturesFaultDuringQueryAndDrainsBeforeEnd() throws Exception {
        var lines = new LinkedBlockingQueue<String>();
        try (var server = new LocalServerSocket("pebble-log-" + UUID.randomUUID());
             var client = new LocalSocket()) {
            client.connect(server.getLocalSocketAddress());
            try (var peer = server.accept(); var console = new GuestForeground(client, (type, name) -> {},
                    lines::add, () -> lines.add("end"))) {
                peer.setSoTimeout(3000);
                console.appChanged();
                expect(peer, "\003app active\r");
                peer.getOutputStream().write(("pebble> app active\r\nApp fault!\r\nPC: 0x1234 LR: 0xabcd")
                        .getBytes(StandardCharsets.US_ASCII));
                peer.shutdownOutput();
                assertEquals("pebble> app active", lines.poll(2, TimeUnit.SECONDS));
                assertEquals("App fault!", lines.poll(2, TimeUnit.SECONDS));
                assertEquals("PC: 0x1234 LR: 0xabcd", lines.poll(2, TimeUnit.SECONDS));
                assertEquals("end", lines.poll(2, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void malformedOrInconsistentCountersAreUnavailable() {
        assertNull(GuestCpuStats.parse(WFI, RUN, TOTAL));
        assertNull(GuestCpuStats.parse(RUN, "wfi 947", TOTAL));
        assertNull(GuestCpuStats.parse(RUN, WFI, "total 1234 ms"));
        assertNull(GuestCpuStats.parse(RUN, WFI, "total 998 ms"));
        assertNull(GuestCpuStats.parse("run 0 ms (0 %)", "wfi 4294967296 ms (100 %)", "total 4294967296 ms"));
    }

    @Test public void launchTakesPriorityAndSamplingNeverLeaksIntoForegroundDetection() throws Exception {
        var sampler = Executors.newSingleThreadExecutor();
        var reports = new LinkedBlockingQueue<Integer>();
        var names = new LinkedBlockingQueue<String>();
        try (var server = new LocalServerSocket("pebble-stats-" + UUID.randomUUID());
             var client = new LocalSocket()) {
            client.connect(server.getLocalSocketAddress());
            try (var peer = server.accept(); var console = new GuestForeground(client, (type, name) -> {
                reports.add(type);
                names.add(name);
            })) {
                peer.setSoTimeout(3000);
                console.appChanged();
                var sample = sampler.submit(console::cpuStats);
                expect(peer, "\003app active\r");
                reply(peer, APP_REPLY);
                expect(peer, "\003sys cpustats\r");
                assertNull(console.cpuStats());
                reply(peer, CPU_REPLY);
                assertEquals(52, sample.get(2, TimeUnit.SECONDS).runMillis);
                assertEquals(Integer.valueOf(-1), reports.poll());
                assertEquals(Integer.valueOf(1), reports.poll());
                assertTrue(reports.isEmpty());
                assertEquals("", names.poll());
                assertEquals("Example", names.poll());
            }
        } finally {
            sampler.shutdownNow();
        }
    }

    @Test public void missingExitEchoDoesNotBlockNextLaunchOrAcceptLateStats() throws Exception {
        var sampler = Executors.newSingleThreadExecutor();
        var reports = new LinkedBlockingQueue<Integer>();
        var names = new LinkedBlockingQueue<String>();
        try (var server = new LocalServerSocket("pebble-stats-" + UUID.randomUUID());
             var client = new LocalSocket()) {
            client.connect(server.getLocalSocketAddress());
            try (var peer = server.accept(); var console = new GuestForeground(client, (type, name) -> {
                reports.add(type);
                names.add(name);
            })) {
                peer.setSoTimeout(3000);
                var sample = sampler.submit(console::cpuStats);
                expect(peer, "\003sys cpustats\r");
                console.appChanged();
                peer.getOutputStream().write(CPU_REPLY.getBytes(StandardCharsets.US_ASCII));
                expect(peer, "\004");
                assertNull(sample.get(3, TimeUnit.SECONDS));
                expect(peer, "\003app active\r");
                reply(peer, "^D\r\n" + APP_REPLY);
                assertEquals(Integer.valueOf(-1), reports.poll());
                assertEquals(Integer.valueOf(1), reports.poll(2, TimeUnit.SECONDS));
            }
        } finally {
            sampler.shutdownNow();
        }
    }

    private static void expect(LocalSocket peer, String command) throws IOException {
        byte[] received = new byte[command.length()];
        new DataInputStream(peer.getInputStream()).readFully(received);
        assertEquals(command, new String(received, StandardCharsets.US_ASCII));
    }

    private static void reply(LocalSocket peer, String response) throws IOException {
        peer.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
        expect(peer, "\004");
        peer.getOutputStream().write("^D\r\n".getBytes(StandardCharsets.US_ASCII));
    }
}
