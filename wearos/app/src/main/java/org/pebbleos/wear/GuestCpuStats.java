package org.pebbleos.wear;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Millisecond counters since the guest's most recent analytics collection. */
final class GuestCpuStats {
    private static final Pattern RUN = duration("run");
    private static final Pattern IDLE = duration("wfi");
    private static final Pattern TOTAL = Pattern.compile("total +([0-9]{1,10}) ms");

    final long runMillis;
    final long idleMillis;
    final long totalMillis;

    private GuestCpuStats(long runMillis, long idleMillis, long totalMillis) {
        this.runMillis = runMillis;
        this.idleMillis = idleMillis;
        this.totalMillis = totalMillis;
    }

    private static Pattern duration(String state) {
        return Pattern.compile(state + " +([0-9]{1,10}) ms \\((?:[0-9]{1,2}|100) %\\)");
    }

    private static long millis(Pattern pattern, String line) {
        Matcher match = pattern.matcher(line);
        if (!match.matches()) {
            return -1;
        }
        long value = Long.parseLong(match.group(1));
        return value <= 0xffff_ffffL ? value : -1;
    }

    static GuestCpuStats parse(String runLine, String idleLine, String totalLine) {
        long run = millis(RUN, runLine);
        long idle = millis(IDLE, idleLine);
        long total = millis(TOTAL, totalLine);
        // The shell truncates each counter to whole milliseconds independently.
        if (run < 0 || idle < 0 || total < run + idle || total > run + idle + 1) {
            return null;
        }
        return new GuestCpuStats(run, idle, total);
    }
}
