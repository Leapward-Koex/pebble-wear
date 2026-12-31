package org.pebbleos.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.UsageTotals.Metric.*;

public final class PhoneWakeTraceTest {
    private static Wire.Frame spp(int endpoint) {
        return new Wire.Frame(1, ByteBuffer.allocate(4).putShort((short) 0).putShort((short) endpoint).array());
    }

    private static PhoneWakeTrace parked() {
        return new PhoneWakeTrace(0, MINIMAL, true, true, 72, false);
    }

    private static void confirm(PhoneWakeTrace trace, long now) {
        trace.phoneTrigger(now);
        trace.requested(now, PHONE_WAKES);
        trace.engine(now, true, false);
    }

    @Test public void separatesPeriodicPhoneWakesFromRepliesAndExtensions() {
        var trace = parked();
        for (int i = 0; i < 60; i++) {
            long now = 1000L + i * 10_000;
            trace.frame(now, true, spp(2001));
            confirm(trace, now);
            trace.frame(now + 10, false, spp(2001));
            trace.frame(now + 100, true, spp(2001));
            trace.engine(now + 200, true, false);
            trace.engine(now + 1500, true, true);
        }
        assertTrue(trace.finished(700_000));
        String report = trace.report();
        assertTrue(report, report.contains("Minimal AOD 600.0 s"));
        assertTrue(report, report.contains("Outside active use 90.0 s · Parked 510.0 s"));
        assertTrue(report, report.contains("Phone 60 · Interactive 0"));
        assertTrue(report, report.contains("Running after phone wakes 90000 ms"));
        assertTrue(report, report.contains("Incoming SPP 2001 (Ping) · Frames 120 · Wakes 60 · 90000 ms"
                + " · mean wake gap 10000 ms · 9–11 s wake gaps 59/59 · 9–11 s event gaps 59/119"));
        assertTrue(report, report.contains("Outgoing SPP 2001 (Ping) · Frames 60 · Wakes 0 · 9–11 s event gaps 59/59"));
        assertFalse(report, report.contains("Shortened waits"));
        assertFalse(report, report.contains("AppMessage · Batches"));
    }

    @Test public void reportsOnlyActualShortenedWaitsAndAveragesByConfirmedWake() {
        var trace = parked();
        trace.frame(100, true, spp(48));
        confirm(trace, 100);
        trace.frame(200, false, spp(48));
        assertTrue(trace.report().contains("AppMessage · Shortened waits 0"));
        trace.shortenedAppMessage(200, false);
        trace.engine(300, true, true);
        trace.frame(1000, true, spp(48));
        confirm(trace, 1000);
        trace.frame(1050, true, spp(48));
        trace.frame(1100, false, spp(48));
        trace.shortenedAppMessage(1100, true);
        trace.engine(1400, true, true);
        trace.channel(1600);
        confirm(trace, 1600);
        trace.engine(2500, true, true);

        String report = trace.report();
        assertTrue(report, report.contains("AppMessage · Shortened waits 2 (1 after follow-ups)"));
        assertTrue(report, report.contains("Batches 0 · Queued follow-ups 0"));
        assertTrue(report, report.contains("Running after phone wakes 1500 ms · mean 500 ms running per confirmed wake"));
        assertTrue(report, report.contains("Channel setup · Attempts 1 · Wakes 1 · 900 ms · mean 900 ms running per confirmed wake"));
        assertTrue(report, report.contains("Incoming SPP 48 (AppMessage) · Frames 3 · Wakes 2 · 600 ms"));
        assertTrue(report, report.contains("mean 300 ms running per confirmed wake"));
        assertTrue(report, report.lines().anyMatch(line -> line.equals(
                "Outgoing SPP 48 (AppMessage) · Frames 2 · Wakes 0 · 9–11 s event gaps 0/1")));
    }

    @Test public void countsQueuedMessagesWithoutAddingWakes() {
        var trace = parked();
        int now = 0;
        for (int pushes : new int[]{1, 2, 1, 4}) {
            for (int i = 0; i < pushes; i++) {
                trace.frame(++now, true, spp(48));
                if (i > 0) trace.appMessageQueued(now, i == 1);
            }
        }
        String report = trace.report();
        assertTrue(report, report.contains("AppMessage · Shortened waits 0 (0 after follow-ups)"));
        assertTrue(report, report.contains("AppMessage · Batches 2 · Queued follow-ups 4"));
        assertTrue(report, report.contains("Incoming SPP 48 (AppMessage) · Frames 8 · Wakes 0"));
    }

    @Test public void clipsAppMessageCountersAndRunningMeansAtTheSameCutoff() {
        var trace = parked();
        long end = PhoneWakeTrace.WINDOW_MS;
        trace.frame(end - 410, true, spp(48));
        trace.frame(end - 400, true, spp(48));
        trace.appMessageQueued(end - 400, true);
        confirm(trace, end - 400);
        trace.shortenedAppMessage(end - 1, true);
        trace.shortenedAppMessage(end, true);
        trace.appMessageQueued(end, true);
        trace.shortenedAppMessage(end + 1, false);
        trace.appMessageQueued(end + 1, false);
        String report = trace.report();
        assertTrue(report, report.contains("AppMessage · Shortened waits 1 (1 after follow-ups)"));
        assertTrue(report, report.contains("Batches 1 · Queued follow-ups 1"));
        assertTrue(report, report.contains("Incoming SPP 48 (AppMessage) · Frames 2 · Wakes 1 · 400 ms"
                + " · 9–11 s event gaps 0/1 · mean 400 ms running per confirmed wake"));
    }

    @Test public void showsZeroOnlyAfterObservingACompleteMusicFrame() {
        var trace = parked();
        trace.frame(1, true, new Wire.Frame(32, new byte[0]));
        trace.frame(2, true, new Wire.Frame(1, new byte[]{0, 1, 0, 32}));
        trace.shortenedMusic(3);
        assertFalse(trace.report().contains("Music · Shortened waits"));
        trace.frame(4, false, spp(32));
        String report = trace.report();
        assertTrue(report, report.contains("Music · Shortened waits 0\n"));
        assertTrue(report, report.contains("Outgoing SPP 32 (Music) · Frames 1 · Wakes 0"));
    }

    @Test public void clipsMusicWaitsWithoutChangingWakeAttributionOrRetainingTrackDetails() {
        var trace = parked();
        long end = PhoneWakeTrace.WINDOW_MS;
        byte[] track = "private-track-name".getBytes(StandardCharsets.UTF_8);
        byte[] frame = ByteBuffer.allocate(4 + track.length).putShort((short) track.length)
                .putShort((short) 32).put(track).array();
        trace.frame(end - 400, true, new Wire.Frame(1, frame));
        confirm(trace, end - 400);
        trace.shortenedMusic(end - 300);
        trace.frame(end - 200, true, spp(48));
        trace.frame(end - 100, true, spp(32));
        trace.shortenedMusic(end - 1);
        trace.shortenedMusic(end);
        trace.shortenedMusic(end + 1);
        String report = trace.report();
        assertTrue(report, report.contains("Music · Shortened waits 2\n"));
        assertTrue(report, report.contains("AppMessage · Shortened waits 0"));
        assertTrue(report, report.contains("Phone 1 · Interactive 0"));
        assertTrue(report, report.contains("Incoming SPP 32 (Music) · Frames 2 · Wakes 1 · 400 ms"));
        assertTrue(report, report.contains("Incoming SPP 48 (AppMessage) · Frames 1 · Wakes 0"));
        assertFalse(report, report.contains("private-track-name"));
    }

    @Test public void keepsFirstTriggerAndAccountsForRunningTimeUntilParkOrEngineLoss() {
        var trace = parked();
        trace.channel(10);
        trace.phoneTrigger(10);
        trace.frame(11, true, spp(11));
        trace.requested(12, PHONE_WAKES);
        trace.frame(13, false, new Wire.Frame(3, new byte[]{1}));
        trace.engine(20, true, false);
        trace.display(520, ACTIVE);
        trace.engine(1200, false, true);
        trace.engine(1500, true, true);
        trace.channelClosed(2200);
        confirm(trace, 2200);
        trace.engine(3000, true, true);
        trace.frame(3100, false, new Wire.Frame(3, new byte[]{0}));
        confirm(trace, 3100);
        trace.engine(3250, true, true);
        String report = trace.report();
        assertTrue(report, report.contains("Channel setup · Attempts 1 · Wakes 1 · 1180 ms"));
        assertTrue(report, report.contains("Channel close · Events 1 · Wakes 1 · 800 ms"));
        assertTrue(report, report.contains("Incoming SPP 11 (Clock) · Frames 1 · Wakes 0"));
        assertTrue(report, report.contains("Outgoing protocol 3 · Frames 2 · Wakes 1 · 150 ms"));
        assertTrue(report, report.contains("Running after phone wakes 2130 ms"));
        assertTrue(report, report.contains("Outside active use 0.5 s"));
        assertTrue(report, report.contains("Unobserved 0.3 s"));
    }

    @Test public void reportsInstallWakesSeparatelyFromChannelSetup() {
        var trace = parked();
        trace.install(1);
        confirm(trace, 1);
        trace.engine(4501, true, true);
        String report = trace.report();
        assertTrue(report, report.contains("Channel setup · Attempts 0 · Wakes 0"));
        assertTrue(report, report.contains("PBW install · Requests 1 · Wakes 1 · 4500 ms"));
        assertTrue(report, report.contains("Incoming frames 0 · Outgoing frames 0"));
    }

    @Test public void countsOnlyConfirmedTransitionsAndPreservesOtherWakeReasons() {
        var trace = new PhoneWakeTrace(0, HIDDEN, false, true, -1, false);
        trace.frame(1, true, spp(16));
        confirm(trace, 1); // Cold boot
        trace.engine(2, true, true);
        trace.channel(3);
        trace.phoneTrigger(3);
        trace.requested(4, USER_WAKES);
        trace.engine(5, true, false);
        trace.engine(6, true, true);
        for (var reason : new UsageTotals.Metric[]{ALARM_WAKES, AMBIENT_WAKES, BACKGROUND_WAKES}) {
            trace.requested(7, reason);
            trace.engine(7, true, false);
            trace.engine(7, true, true);
        }
        trace.engine(8, true, false);
        trace.engine(9, true, true);
        trace.channelClosed(10);
        trace.phoneTrigger(10);
        trace.requested(2011, PHONE_WAKES); // Source expired
        trace.engine(2012, true, false);
        trace.engine(2020, true, true);
        trace.requested(2030, PHONE_WAKES); // Never confirmed
        String report = trace.report();
        assertTrue(report, report.contains("Phone 1 · Interactive 1 · Pebble AOD 1 · Alarm 1 · Background 1 · Other 1"));
        assertTrue(report, report.contains("Unidentified phone trigger · Wakes 1 · 8 ms"));
        assertTrue(report, report.contains("Channel close · Events 1 · Wakes 0"));
        assertTrue(report, report.contains("Channel setup · Attempts 1 · Wakes 0"));
    }

    @Test public void clipsToElapsedWindowAndIgnoresReadingsAndWakesAtOrAfterCutoff() {
        long start = 4_000_000_000L;
        var trace = new PhoneWakeTrace(start, ACTIVE, true, false, -1, false);
        trace.display(start - 100, PEBBLE);
        trace.battery(start + 1000, 90, false);
        trace.display(start + 2000, PEBBLE);
        trace.battery(start + 3000, 89, false);
        trace.battery(start + 4000, 90, true);
        trace.display(start + 5000, HIDDEN);
        trace.battery(start + 6000, 92, false);
        trace.battery(start + 10_000, 90, false);
        trace.engine(start + 20_000, true, true);
        trace.frame(start + 599_000, true, spp(0xb1db));
        confirm(trace, start + 599_000);
        assertFalse(trace.finished(start + 599_999));
        trace.battery(start + 600_000, 1, false);
        assertTrue(trace.finished(start + 610_000));
        String report = trace.report();
        assertTrue(report, report.contains("Active 2.0 s · Minimal AOD 0.0 s · Pebble AOD 3.0 s · Hidden 595.0 s"));
        assertTrue(report, report.contains("On battery 597.0 s · Powered 2.0 s · Unknown 1.0 s · Unplugged drop 3%"));
        assertTrue(report, report.contains("Incoming SPP 45531 (BlobDB) · Frames 1 · Wakes 1 · 1000 ms"));
        trace.channel(start + 600_000);
        trace.frame(start + 660_000, true, spp(2001));
        trace.engine(start + 660_000, true, true);
        assertEquals(report, trace.report());
    }

    @Test public void discardsMessageContentsAndBoundsUnknownTraffic() {
        var trace = parked();
        byte[] secret = "sensitive-notification-body".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = ByteBuffer.allocate(4 + secret.length).putShort((short) secret.length)
                .putShort((short) 65535).put(secret).array();
        trace.frame(1, true, new Wire.Frame(1, bytes));
        bytes[2] = 0;
        trace.frame(2, false, new Wire.Frame(1, secret));
        trace.frame(3, false, new Wire.Frame(1, new byte[]{0, 4}));
        for (int i = 0; i < 65_536; i++) trace.frame(i + 4, true, spp(i));
        trace.frame(70_000, true, spp(65000));
        confirm(trace, 70_000);
        String report = trace.report();
        assertTrue(report, report.getBytes(StandardCharsets.UTF_8).length < 8192);
        assertFalse(report, report.contains("sensitive"));
        assertTrue(report, report.contains("Incoming SPP 65535 · Frames 2"));
        assertTrue(report, report.contains("Outgoing incomplete SPP · Frames 2"));
        assertTrue(report, report.contains("Incoming frames 65538 · Outgoing frames 2"));
        assertTrue(report, report.contains("Incoming other · Frames 65518 · Wakes 1"));
    }
}
