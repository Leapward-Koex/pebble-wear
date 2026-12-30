package org.pebbleos.bridge;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import org.pebbleos.bridge.AlertOptions.Route;
import org.pebbleos.bridge.Wire.Frame;

/** One official Pebble connection. Only its two IO threads and watch IO workers enter here. */
public final class AlertSession {
    public static final long HOLD_MS = 60_000;
    private static final int MAX_HELD = 12;
    private final LongSupplier elapsed;
    private final Port port;
    private final Map<String, Held> held = new LinkedHashMap<>();
    private final Map<Integer, Request> requests = new LinkedHashMap<>();
    private volatile boolean pending;
    private boolean closed;

    public record State(AlertOptions.Settings settings, boolean foreground, boolean sleeping, boolean dnd) {
        public Route route(String source) {
            return settings.route(source, foreground, sleeping, dnd);
        }
    }

    public interface Port {
        State state();
        void recent(String app);
        void onHold(boolean vibrate);
        void firmware(Frame frame, boolean muted) throws IOException;
        void phone(Frame frame) throws IOException;
    }

    private record Held(Frame frame, long until, boolean demo) {}
    // Only locally injected requests have a future. The original phone token is restored on collision.
    private record Request(int original, long expires, CompletableFuture<Integer> result) {}

    public AlertSession(Port port, LongSupplier elapsed) {
        this.port = port;
        this.elapsed = elapsed;
    }

    public synchronized void fromPhone(Frame frame) throws IOException {
        if (closed) throw new IOException("Pebble connection closed");
        if (PebbleNotifications.isNotification(frame)) {
            String source = PebbleNotifications.source(frame);
            if (AlertOptions.validName(source)) port.recent(source);
            State state = port.state();
            Route route = state.route(source);
            String key = PebbleNotifications.key(frame);
            Held previous = held.get(key);
            if (previous != null) {
                // A retry or edit can change the text or token. Keep the original deadline and buzz.
                held.put(key, new Held(frame, previous.until, false));
                port.phone(PebbleNotifications.ack(frame));
                if (route != Route.ON_RAISE) refresh();
                return;
            }
            if (route == Route.PEBBLE_NOW) {
                send(frame, !state.settings.pebbleVibration(), null);
            } else {
                if (route == Route.ON_RAISE) hold(frame, state, false);
                // The phone should not retry a filtered message or wait for a wrist raise.
                port.phone(PebbleNotifications.ack(frame));
            }
            return;
        }
        if (PebbleNotifications.isClear(frame)) {
            held.clear();
            pending = false;
        } else if (PebbleNotifications.isWithdrawal(frame)) {
            if (!port.state().settings.dismiss()) {
                port.phone(PebbleNotifications.ack(frame));
                return;
            }
            held.remove(PebbleNotifications.key(frame));
            pending = !held.isEmpty();
        }
        send(frame, false, null);
    }

    /** A null result means the test is waiting for a wrist raise. */
    public synchronized CompletableFuture<Integer> demo() throws IOException {
        if (closed) throw new IOException("Pebble connection closed");
        State state = port.state();
        Route route = state.route("");
        if (route != Route.ON_RAISE && route != Route.PEBBLE_NOW) {
            throw new IOException("Delivery mode changed");
        }
        Frame sample = PebbleNotifications.demo(0);
        if (route == Route.ON_RAISE) {
            hold(sample, state, true);
            return null;
        }
        var result = new CompletableFuture<Integer>();
        send(sample, !state.settings.pebbleVibration(), result);
        return result;
    }

    private void hold(Frame frame, State state, boolean demo) throws IOException {
        if (held.size() >= MAX_HELD) {
            Held oldest = held.remove(held.keySet().iterator().next());
            release(oldest, state);
        }
        held.put(PebbleNotifications.key(frame), new Held(frame, elapsed.getAsLong() + HOLD_MS, demo));
        pending = true;
        port.onHold(state.settings.pebbleVibration() && !PebbleNotifications.isSilent(frame));
    }

    private void release(Held item, State state) throws IOException {
        Route current = state.route(item.demo ? "" : PebbleNotifications.source(item.frame));
        if (current == Route.PEBBLE_NOW || current == Route.ON_RAISE) {
            // The watch already signalled arrival. Don't vibrate again on wrist raise.
            send(item.frame, true, new CompletableFuture<>());
        }
    }

    public boolean hasPending() { return pending; }

    /** Re-check DND and routing at delivery. No polling, alarms or extra wake lock. */
    public synchronized void refresh() throws IOException {
        if (closed || held.isEmpty()) return;
        State state = port.state();
        long now = elapsed.getAsLong();
        var iterator = held.values().iterator();
        while (iterator.hasNext()) {
            Held item = iterator.next();
            if (state.route(item.demo ? "" : PebbleNotifications.source(item.frame)) == Route.ON_RAISE
                    && now < item.until) continue;
            iterator.remove();
            release(item, state);
        }
        pending = !held.isEmpty();
    }

    private void send(Frame frame, boolean muted, CompletableFuture<Integer> local) throws IOException {
        int original = PebbleNotifications.token(frame);
        if (original >= 0) {
            long now = elapsed.getAsLong();
            // Entries are ordered by insertion time. Expire stale tokens even on a busy link.
            var iterator = requests.values().iterator();
            while (iterator.hasNext() && now >= iterator.next().expires) iterator.remove();
            int token = original;
            Request existing = requests.get(original);
            if (local != null || (existing != null && (existing.result != null || existing.original != original))) {
                token = ThreadLocalRandom.current().nextInt(65536);
                if (requests.size() == 65536) throw new IOException("No free request token");
                while (requests.containsKey(token)) token = (token + 1) & 65535;
                byte[] payload = frame.payload().clone();
                payload[5] = (byte) token;
                payload[6] = (byte) (token >>> 8);
                frame = new Frame(frame.protocol(), payload);
            }
            // Keep ordinary phone retries byte-for-byte intact.
            requests.remove(token);
            requests.put(token, new Request(original, now + 30_000, local));
        }
        Frame output = muted ? PebbleNotifications.muted(frame) : frame;
        port.firmware(output, output != frame);
    }

    public void fromWatch(Frame frame) throws IOException {
        if (frame.protocol() == 1 && frame.payload().length == 7) {
            byte[] data = frame.payload();
            int token = (data[4] & 255) | ((data[5] & 255) << 8);
            int status = PebbleNotifications.ackStatus(frame, token);
            if (status >= 0) {
                Request request;
                synchronized (this) {
                    request = requests.remove(token);
                }
                if (request != null && request.result != null) {
                    request.result.complete(status);
                    return;
                }
                if (request != null && request.original != token) {
                    byte[] restored = data.clone();
                    restored[4] = (byte) request.original;
                    restored[5] = (byte) (request.original >>> 8);
                    frame = new Frame(frame.protocol(), restored);
                }
            }
        }
        port.phone(frame);
    }

    public synchronized void close() {
        closed = true;
        held.clear();
        pending = false;
        for (Request request : requests.values()) {
            if (request.result != null) request.result.completeExceptionally(new IOException("Link closed"));
        }
        requests.clear();
    }
}
