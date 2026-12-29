package org.pebbleos.wear;

import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

final class QemuProcessStats {
    private static final Pattern TRANSLATION_FLUSHES =
            Pattern.compile("(?m)^[ \\t]*TB flush count[ \\t]+([0-9]{1,10})[ \\t]*\\r?$");

    private QemuProcessStats() {}

    static long cpuMillis(int pid) {
        if (pid <= 0) {
            return -1;
        }
        try {
            File stat = new File("/proc/" + pid + "/stat");
            String report = new String(Files.readAllBytes(stat.toPath()), StandardCharsets.US_ASCII);
            return parseCpuMillis(report, Os.sysconf(OsConstants._SC_CLK_TCK));
        } catch (IOException | SecurityException unavailable) {
            return -1;
        }
    }

    static long parseCpuMillis(String report, long ticksPerSecond) {
        // The process name in field 2 can itself contain spaces and closing parentheses.
        int endOfName = report.lastIndexOf(") ");
        if (endOfName < 0 || ticksPerSecond <= 0) {
            return -1;
        }
        String[] fields = report.substring(endOfName + 2).split("\\s+", 14);
        if (fields.length < 13) {
            return -1;
        }
        try {
            long userTicks = Long.parseLong(fields[11]);
            long kernelTicks = Long.parseLong(fields[12]);
            if (userTicks < 0 || kernelTicks < 0) {
                return -1;
            }
            long ticks = Math.addExact(userTicks, kernelTicks);
            return Math.multiplyExact(ticks, 1000L) / ticksPerSecond;
        } catch (NumberFormatException | ArithmeticException malformed) {
            return -1;
        }
    }

    static long translationFlushes(QemuMonitor monitor) {
        if (monitor == null) {
            return -1;
        }
        try {
            JSONObject arguments = new JSONObject().put("command-line", "info jit");
            JSONObject reply = monitor.execute("human-monitor-command", arguments);
            Object report = reply.opt("return");
            return report instanceof String text ? parseTranslationFlushes(text) : -1;
        } catch (IOException | JSONException unavailable) {
            return -1;
        }
    }

    static long parseTranslationFlushes(String report) {
        Matcher matches = TRANSLATION_FLUSHES.matcher(report);
        if (!matches.find()) {
            return -1;
        }
        long count = Long.parseLong(matches.group(1));
        return count <= 0xffffffffL && !matches.find() ? count : -1;
    }
}
