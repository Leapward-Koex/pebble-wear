package org.pebbleos.wear;

import android.content.Context;
import android.os.BatteryManager;
import android.os.SystemClock;
import com.google.android.gms.wearable.DataMap;
import java.io.IOException;
import org.pebbleos.bridge.PhoneWakeTrace;
import org.pebbleos.bridge.UsageTotals.Metric;
import org.pebbleos.bridge.WatchOptions;
import static org.pebbleos.bridge.DiagnosticWire.*;

/** Owned by PassiveDiagnostics. No timer, wake lock or guest commands. */
final class PhoneWakeSession {
    // Read process counters directly. The interactive diagnostics probe can send guest commands.
    record Sample(long time, long appCpu, int service, long serviceCpu, int qemu, long qemuCpu, int charge) {
        static Sample read(Context context) {
            RuntimeBridge runtime = RuntimeBridge.INSTANCE;
            int service = runtime.firmwarePid();
            int qemu = runtime.qemuPid();
            int charge = context.getSystemService(BatteryManager.class)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            return new Sample(SystemClock.elapsedRealtime(), android.os.Process.getElapsedCpuTime(),
                    service, QemuProcessStats.cpuMillis(service), qemu, QemuProcessStats.cpuMillis(qemu), charge);
        }

        String since(Sample start) {
            long elapsed = time - start.time;
            // Never ascribe minutes of additional CPU or battery use to a late report.
            if (elapsed > PHONE_WAKE_MS + 5000) return "\n\nLate retrieval · CPU and charge samples omitted.";
            String result = "\n\nCPU time over " + elapsed + " ms · Watch app " + (appCpu - start.appCpu) + " ms";
            if (service == start.service && start.serviceCpu >= 0 && serviceCpu >= start.serviceCpu) {
                result += " · Firmware service " + (serviceCpu - start.serviceCpu) + " ms";
            }
            if (qemu == start.qemu && start.qemuCpu >= 0 && qemuCpu >= start.qemuCpu) {
                result += " · QEMU " + (qemuCpu - start.qemuCpu) + " ms";
            }
            if (start.charge > 0 && charge > 0) {
                result += "\nWhole watch charge " + start.charge + " → " + charge + " µAh";
            }
            return result;
        }
    }

    record Initial(Metric display, boolean parked, int battery, boolean powered,
                   boolean phoneEnabled, boolean connected, boolean adaptive, boolean continuous) {
        String header() {
            return "Watch build " + BuildConfig.VERSION_CODE + " · Phone wakes\nAt start · Phone connection "
                    + (phoneEnabled ? "on" : "off") + " · Relay " + (connected ? "open" : "closed")
                    + "\nSleep sooner " + (adaptive ? "on" : "off") + " · Continuous session "
                    + (continuous ? "on" : "off") + "\n";
        }
    }

    private String owner, id, header, report;
    private Sample start;
    private long end;
    private PhoneWakeTrace trace;
    private volatile boolean recording;

    boolean recording() {
        return recording;
    }

    PhoneWakeTrace active(long now) {
        if (recording && now >= end) recording = false;
        return recording ? trace : null;
    }

    DataMap handle(String node, DataMap request, long now, Initial initial, Sample sample) throws IOException {
        String command = request.getString(WatchOptions.COMMAND, "");
        String key = request.getString(TEST_ID, "");
        if (!key.matches("[0-9a-f-]{36}")) throw new IOException("Missing phone wake test ID");
        DataMap reply = new DataMap();
        reply.putInt(SCHEMA, VERSION);
        reply.putBoolean(PHONE_WAKE_TEST, true);
        reply.putInt(WatchOptions.WATCH_VERSION_CODE, BuildConfig.VERSION_CODE);
        reply.putString(TEST_ID, key);
        boolean matches = key.equals(id) && node.equals(owner);
        if (PHONE_WAKE_START.equals(command) && !matches) {
            if (active(now) != null && !node.equals(owner)) {
                reply.putString(TEST_ERROR, "Another phone is running a test. Try again in 10 minutes.");
                return reply;
            }
            if (initial == null) {
                reply.putString(TEST_ERROR, "Open Pebble on the watch, wait for the face to load and start again.");
                return reply;
            }
            owner = node;
            id = key;
            header = initial.header();
            start = sample;
            report = null;
            end = now + PHONE_WAKE_MS;
            trace = new PhoneWakeTrace(now, initial.display, true, initial.parked, initial.battery, initial.powered);
            recording = true;
        } else if (!matches) {
            reply.putString(TEST_ERROR, "The watch lost this phone wake test. Start a new test.");
            return reply;
        }
        if (PHONE_WAKE_CANCEL.equals(command)) {
            recording = false;
            trace = null;
            start = null;
            id = owner = header = report = null;
        } else if (active(now) != null) {
            reply.putLong(REMAINING_MS, end - now);
        } else {
            // A delayed or retried read returns the same fixed window, even after deep sleep.
            if (report == null) {
                trace.advance(end);
                report = header + trace.report() + sample.since(start);
                trace = null;
                start = null;
            }
            reply.putString(PHONE_WAKE_REPORT, report);
        }
        return reply;
    }
}
