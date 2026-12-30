package org.pebbleos.wear;

import android.os.Bundle;
import android.os.SystemClock;
import org.pebbleos.bridge.DiagnosticWire;

final class QemuDiagnostics {
    private final long session = SystemClock.elapsedRealtimeNanos();

    Bundle sample(QemuEngine engine, boolean ending) {
        Bundle snapshot = new Bundle();
        // Keep the console and monitor commands outside the measured host CPU interval.
        if (!ending) {
            probe(engine, snapshot);
        }
        QemuCounters counters = engine.counters;
        snapshot.putLong(DiagnosticWire.SESSION, session);
        synchronized (counters) {
            snapshot.putLong(DiagnosticWire.ELAPSED_MS, SystemClock.elapsedRealtime());
            snapshot.putLong(DiagnosticWire.RUNNING_MS, counters.runningMillis());
            snapshot.putLong(DiagnosticWire.PARKS, counters.parks());
            snapshot.putBoolean(DiagnosticWire.ACTIVE, engine.diagnosticsReady());
        }
        snapshot.putLong(DiagnosticWire.GENERATED, counters.generatedFrames());
        snapshot.putLong(DiagnosticWire.HOST_PACKETS, counters.hostPackets());
        snapshot.putLong(DiagnosticWire.GUEST_PACKETS, counters.guestPackets());
        snapshot.putLong(DiagnosticWire.HOST_BYTES, counters.hostBytes());
        snapshot.putLong(DiagnosticWire.GUEST_BYTES, counters.guestBytes());
        snapshot.putLong(DiagnosticWire.MOTION, counters.motionSamples());
        snapshot.putLong(DiagnosticWire.SERVICE_CPU_MS, android.os.Process.getElapsedCpuTime());
        long cpuMillis = QemuProcessStats.cpuMillis(engine.childPid());
        if (cpuMillis >= 0) {
            snapshot.putLong(DiagnosticWire.CPU_MS, cpuMillis);
        }
        if (ending) {
            probe(engine, snapshot);
        }
        return snapshot;
    }

    private void probe(QemuEngine engine, Bundle snapshot) {
        QemuMonitor monitor = engine.qmp();
        if (!engine.diagnosticsReady() || monitor == null) {
            return;
        }
        synchronized (monitor) {
            if (!engine.diagnosticsReady()) {
                return;
            }
            long flushes = QemuProcessStats.translationFlushes(monitor);
            if (flushes >= 0) {
                snapshot.putLong(DiagnosticWire.FLUSHES, flushes);
            }
        }
        GuestForeground console = engine.console();
        if (console != null && engine.diagnosticsReady()) {
            GuestCpuStats guest = console.cpuStats();
            if (guest != null) {
                snapshot.putLong(DiagnosticWire.GUEST_SAMPLE_MS, engine.counters.runningMillis());
                snapshot.putLong(DiagnosticWire.GUEST_RUN_MS, guest.runMillis);
                snapshot.putLong(DiagnosticWire.GUEST_IDLE_MS, guest.idleMillis);
                snapshot.putLong(DiagnosticWire.GUEST_TOTAL_MS, guest.totalMillis);
            }
        }
    }
}
