package org.pebbleos.wear;

import java.util.function.Consumer;
import static org.pebbleos.bridge.DiagnosticWire.*;

/** The watch owns all phase boundaries. Every callback runs on its main thread. */
final class MotionTrial {
    interface Host {
        long now();
        boolean ready();
        void configure(int phase);
        void schedule(long delay, Runnable task);
        void capture(boolean ending, Consumer<Boolean> completed);
        void restore();
    }

    private static final long CONTACT_TIMEOUT_MS = 13_000;
    private static final long TEST_TIMEOUT_MS = 70_000;
    private static final long SETTLE_MS = 350;
    private final Host host;
    private int phase = PHASE_NORMAL;
    private long deadline;
    private long contactDeadline;
    private long timeout;
    private boolean finished;
    private String error = "";

    MotionTrial(Host host) {
        this.host = host;
    }

    void start() {
        long now = host.now();
        contactDeadline = now + CONTACT_TIMEOUT_MS;
        timeout = now + TEST_TIMEOUT_MS;
        host.schedule(CONTACT_TIMEOUT_MS, this::checkContact);
        host.schedule(TEST_TIMEOUT_MS, this::checkTimeouts);
        beginPhase();
    }

    void heartbeat() {
        if (ready()) {
            contactDeadline = host.now() + CONTACT_TIMEOUT_MS;
        }
    }

    private void checkContact() {
        checkTimeouts();
        if (!finished) {
            host.schedule(Math.max(0, contactDeadline - host.now()), this::checkContact);
        }
    }

    private void checkTimeouts() {
        long now = host.now();
        if (now >= timeout) {
            finish("The watch took too long to collect the readings. Try again.");
        } else if (now >= contactDeadline) {
            finish("The phone disconnected. Reconnect and run the test again.");
        }
    }

    private boolean ready() {
        checkTimeouts();
        if (!finished && !host.ready()) {
            finish("Keep the same Pebble face open and the watch awake for all three phases.");
        }
        return !finished;
    }

    private void beginPhase() {
        if (!ready()) {
            return;
        }
        deadline = 0;
        try {
            host.configure(phase);
        } catch (RuntimeException failure) {
            finish("The watch couldn’t change motion sampling. Try again.");
            return;
        }
        // Let any batch already sent to the emulator drain before reading the baseline.
        host.schedule(SETTLE_MS, () -> capture(false));
    }

    private void capture(boolean ending) {
        if (!ready()) {
            return;
        }
        host.capture(ending, success -> {
            if (!ready()) {
                return;
            }
            if (!success) {
                finish("The emulator stopped, restarted or failed to return a reading. Try again.");
            } else if (!ending) {
                deadline = host.now() + PHASE_MS;
                host.schedule(PHASE_MS, () -> capture(true));
            } else if (phase == PHASE_OFF) {
                finish("");
            } else {
                phase++;
                beginPhase();
            }
        });
    }

    void finish(String reason) {
        if (finished) {
            return;
        }
        finished = true;
        error = reason;
        try {
            host.restore();
        } catch (RuntimeException failure) {
            error = "The watch couldn’t restore motion input. Reopen the watch app.";
        }
    }

    int phase() { return phase; }
    boolean finished() { return finished; }
    String error() { return error; }
    long remainingMillis() {
        return deadline == 0 ? PHASE_MS : Math.max(0, deadline - host.now());
    }
}
