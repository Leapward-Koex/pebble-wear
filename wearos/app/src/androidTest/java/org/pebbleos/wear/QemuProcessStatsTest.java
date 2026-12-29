package org.pebbleos.wear;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class QemuProcessStatsTest {
    private static final String STAT = "130 (pebble) qemu) R 1 2 3 4 5 6 7 8 9 10 ";

    @Test public void processTimeIncludesUserAndKernelTicksButExcludesChildren() {
        String report = STAT + "123 45 777 888 99\n";
        assertEquals(1680, QemuProcessStats.parseCpuMillis(report, 100));
        assertEquals(672, QemuProcessStats.parseCpuMillis(report, 250));
        assertEquals(164, QemuProcessStats.parseCpuMillis(report, 1024));
        assertEquals(0, QemuProcessStats.parseCpuMillis(STAT + "0 0", 100));
    }

    @Test public void invalidProcessDataIsNotReportedAsIdle() {
        assertEquals(-1, QemuProcessStats.cpuMillis(-1));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + "10 20", 0));
        assertEquals(-1, QemuProcessStats.parseCpuMillis("130 (unfinished", 100));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + "10", 100));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + "error 20", 100));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + "10 -1", 100));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + Long.MAX_VALUE + " 1", 100));
        assertEquals(-1, QemuProcessStats.parseCpuMillis(STAT + Long.MAX_VALUE + " 0", 100));
    }

    @Test public void countsOnlyTranslationBlockFlushes() {
        String report = "TB count            1024\r\nTB flush count      12\r\n"
                + "TB invalidate count 372\r\nTLB full flushes    21\r\n";
        assertEquals(12, QemuProcessStats.parseTranslationFlushes(report));
        assertEquals(0, QemuProcessStats.parseTranslationFlushes("TB flush count      0\n"));
        assertEquals(4294967295L, QemuProcessStats.parseTranslationFlushes("TB flush count\t4294967295"));
    }

    @Test public void missingOrAmbiguousMonitorStatsAreUnavailable() {
        assertEquals(-1, QemuProcessStats.translationFlushes(null));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("unknown command: 'info jit'"));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("TLB full flushes 7"));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("TB flush count 25x"));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("TB flush count -4"));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("TB flush count 4294967296"));
        assertEquals(-1, QemuProcessStats.parseTranslationFlushes("TB flush count 1\nTB flush count 2"));
    }
}
