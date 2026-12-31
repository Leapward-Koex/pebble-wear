package org.pebbleos.bridge;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.pebbleos.bridge.UsageTotals.Metric;
import static org.pebbleos.bridge.UsageTotals.Metric.*;

/** Passive elapsed-time counters. The owner serializes events and supplies monotonic timestamps. */
public final class PhoneWakeTrace {
    public static final long WINDOW_MS = DiagnosticWire.PHONE_WAKE_MS;
    private static final int MAX_SOURCES = 20;
    private static final int MUSIC = 32, APP_MESSAGE = 48;
    private static final int PROTOCOL = 0x10000, INCOMPLETE = 0x20000;

    private static final class Source {
        final String name;
        long events, lastEvent, regularEvents;
        long wakes, first, last, regularWakes, running;

        Source(String name) { this.name = name; }

        private static boolean nearTenSeconds(long interval) {
            return interval >= 9000 && interval <= 11000;
        }

        void event(long elapsed) {
            if (events > 0 && nearTenSeconds(elapsed - lastEvent)) regularEvents++;
            lastEvent = elapsed;
            events++;
        }

        void wake(long elapsed) {
            if (wakes == 0) first = elapsed;
            else if (nearTenSeconds(elapsed - last)) regularWakes++;
            last = elapsed;
            wakes++;
        }

        String gaps() {
            if (wakes < 2) return "";
            return " · mean wake gap " + (last - first) / (wakes - 1)
                    + " ms · 9–11 s wake gaps " + regularWakes + "/" + (wakes - 1);
        }

        String meanRunning() {
            return wakes == 0 ? "" : " · mean " + running / wakes + " ms running per confirmed wake";
        }

        void append(StringBuilder out, String unit) {
            out.append('\n').append(name);
            if (unit != null) out.append(" · ").append(unit).append(' ').append(events);
            out.append(" · Wakes ").append(wakes);
            if (wakes > 0) out.append(" · ").append(running).append(" ms").append(gaps());
            if (events > 1) out.append(" · 9–11 s event gaps ").append(regularEvents).append('/').append(events - 1);
            out.append(meanRunning());
        }
    }

    private final UsageTotals totals;
    private final long start;
    private long time, poweredMs, incomingFrames, outgoingFrames;
    private long shortenedWaits, shortenedAfterFollowUp, batches, queuedPushes;
    private long shortenedMusicWaits;
    private boolean powered, parked, sawAppMessage, sawMusic;
    private final Source phone = new Source("Phone");
    private final Source open = new Source("Channel setup"), close = new Source("Channel close");
    private final Source install = new Source("PBW install");
    private final Source unknown = new Source("Unidentified phone trigger");
    private final Source otherIn = new Source("Incoming other"), otherOut = new Source("Outgoing other");
    private final Map<Integer, Source> sources = new LinkedHashMap<>();
    private Source latest, trigger, pending, session;
    private long triggerTime;

    public PhoneWakeTrace(long now, Metric display, boolean ready, boolean parked, int batteryLevel, boolean powered) {
        time = start = now;
        totals = new UsageTotals(now, 0, null);
        display(now, display);
        engine(now, ready, parked);
        battery(now, batteryLevel, powered);
    }

    /** Clip running intervals even when the watch sleeps through the end of the trace. */
    public void advance(long now) {
        if (now <= time) return;
        long next = Math.min(now, start + WINDOW_MS);
        if (powered) poweredMs += next - time;
        if (session != null) {
            phone.running += next - time;
            session.running += next - time;
        }
        time = next;
    }

    public boolean finished(long now) {
        advance(now);
        return time - start >= WINDOW_MS;
    }

    private boolean accept(long now) {
        return now >= time && !finished(now);
    }

    public void display(long now, Metric mode) {
        if (accept(now)) totals.display(now, mode);
    }

    public void battery(long now, int level, boolean powered) {
        if (!accept(now)) return;
        totals.battery(now, level, powered);
        this.powered = powered;
    }

    public void channel(long now) {
        if (accept(now)) event(open);
    }

    public void channelClosed(long now) {
        if (accept(now)) event(close);
    }

    public void install(long now) {
        if (accept(now)) event(install);
    }

    public void appMessageQueued(long now, boolean firstInBatch) {
        if (!accept(now)) return;
        if (firstInBatch) batches++;
        queuedPushes++;
    }

    public void shortenedAppMessage(long now, boolean followUp) {
        if (!accept(now)) return;
        shortenedWaits++;
        if (followUp) shortenedAfterFollowUp++;
    }

    public void shortenedMusic(long now) {
        if (accept(now) && sawMusic) shortenedMusicWaits++;
    }

    private void event(Source source) {
        latest = source;
        source.event(time - start);
    }

    /** Called after SppStream reassembly. Read only the length and endpoint, never retain a frame. */
    public void frame(long now, boolean incoming, Wire.Frame frame) {
        if (!accept(now)) return;
        if (incoming) incomingFrames++;
        else outgoingFrames++;
        int id = PROTOCOL + frame.protocol();
        if (frame.protocol() == 1) {
            byte[] data = frame.payload();
            id = data != null && data.length >= 4 && unsigned16(data, 0) == data.length - 4
                    ? unsigned16(data, 2) : INCOMPLETE;
        }
        if (id == APP_MESSAGE) sawAppMessage = true;
        if (id == MUSIC) sawMusic = true;
        int key = incoming ? id : ~id;
        Source source = sources.get(key);
        if (source == null) {
            if (sources.size() < MAX_SOURCES) {
                source = new Source((incoming ? "Incoming " : "Outgoing ") + label(id));
                sources.put(key, source);
            } else {
                source = incoming ? otherIn : otherOut;
            }
        }
        event(source);
    }

    private static int unsigned16(byte[] data, int at) {
        return ((data[at] & 255) << 8) | (data[at + 1] & 255);
    }

    // PebbleOS fw/services/comm_session/protocol_endpoints_table.json
    private static String label(int id) {
        if (id == INCOMPLETE) return "incomplete SPP";
        if (id >= PROTOCOL) return "protocol " + (id - PROTOCOL);
        return "SPP " + id + switch (id) {
            case 11 -> " (Clock)";
            case 16, 17 -> " (Version)";
            case MUSIC -> " (Music)";
            case 33 -> " (Phone)";
            case APP_MESSAGE -> " (AppMessage)";
            case 52 -> " (App state)";
            case 911 -> " (Health sync)";
            case 2001 -> " (Ping)";
            case 0xb1db -> " (BlobDB)";
            case 0xb2db -> " (BlobDB sync)";
            case 0xcafe -> " (Remote poll)";
            default -> "";
        };
    }

    /** Call immediately after the event that won PassiveDiagnostics' first-trigger selection. */
    public void phoneTrigger(long now) {
        if (!accept(now)) return;
        trigger = latest != null && latest.lastEvent == now - start ? latest : null;
        triggerTime = now;
    }

    public void requested(long now, Metric cause) {
        if (!accept(now)) return;
        totals.requested(cause);
        pending = null;
        if (cause == PHONE_WAKES) {
            pending = trigger != null && now - triggerTime <= 2000 ? trigger : unknown;
        }
        trigger = latest = null;
    }

    public void engine(long now, boolean ready, boolean parked) {
        if (!accept(now)) return;
        totals.engine(now, ready, parked);
        if (!ready || parked) {
            session = null;
        } else if (this.parked && pending != null) {
            session = pending;
            session.wake(now - start);
            phone.wake(now - start);
        }
        if (!ready || !parked) pending = trigger = latest = null;
        this.parked = ready && parked;
    }

    private static String seconds(long ms) {
        return ms / 1000 + "." + ms % 1000 / 100 + " s";
    }

    public String report() {
        long[] counts = totals.snapshot(time);
        long unplugged = counts[UNPLUGGED.ordinal()];
        long unknownMs = time - start - unplugged - poweredMs;
        var out = new StringBuilder("Observed ").append(seconds(time - start))
                .append("\nActive ").append(seconds(counts[ACTIVE.ordinal()]))
                .append(" · Minimal AOD ").append(seconds(counts[MINIMAL.ordinal()]))
                .append(" · Pebble AOD ").append(seconds(counts[PEBBLE.ordinal()]))
                .append(" · Hidden ").append(seconds(counts[HIDDEN.ordinal()]))
                .append("\nWhole watch · On battery ").append(seconds(unplugged))
                .append(" · Powered ").append(seconds(poweredMs));
        if (unknownMs > 0) out.append(" · Unknown ").append(seconds(unknownMs));
        if (unplugged > 0) out.append(" · Unplugged drop ").append(counts[DROP.ordinal()]).append('%');
        long unobserved = counts[TRACKED.ordinal()] - counts[RUNNING.ordinal()] - counts[PARKED.ordinal()];
        out.append("\nQEMU running ").append(seconds(counts[RUNNING.ordinal()]))
                .append(" · Outside active use ").append(seconds(counts[BACKGROUND_RUNNING.ordinal()]))
                .append(" · Parked ").append(seconds(counts[PARKED.ordinal()]));
        if (unobserved > 0) out.append(" · Unobserved ").append(seconds(unobserved));
        out.append("\n\nConfirmed QEMU wakes")
                .append("\nPhone ").append(counts[PHONE_WAKES.ordinal()])
                .append(" · Interactive ").append(counts[USER_WAKES.ordinal()])
                .append(" · Pebble AOD ").append(counts[AMBIENT_WAKES.ordinal()])
                .append(" · Alarm ").append(counts[ALARM_WAKES.ordinal()])
                .append(" · Background ").append(counts[BACKGROUND_WAKES.ordinal()])
                .append(" · Other ").append(counts[OTHER_WAKES.ordinal()]);
        if (phone.wakes > 0) {
            out.append("\nFirst phone wake at ").append(seconds(phone.first)).append(phone.gaps())
                    .append("\nRunning after phone wakes ").append(phone.running).append(" ms").append(phone.meanRunning())
                    .append("\nElapsed until park, engine stop or trace end. Other activity can extend this time.");
        }
        out.append("\n\nRelay · Incoming frames ").append(incomingFrames)
                .append(" · Outgoing frames ").append(outgoingFrames);
        if (sawAppMessage) {
            out.append("\nAppMessage · Shortened waits ").append(shortenedWaits)
                    .append(" (").append(shortenedAfterFollowUp).append(" after follow-ups)")
                    .append("\nAppMessage · Batches ").append(batches)
                    .append(" · Queued follow-ups ").append(queuedPushes);
        }
        if (sawMusic) out.append("\nMusic · Shortened waits ").append(shortenedMusicWaits);
        open.append(out, "Attempts");
        close.append(out, "Events");
        if (install.events > 0) install.append(out, "Requests");
        if (unknown.wakes > 0) unknown.append(out, null);
        for (Source source : sources.values()) source.append(out, "Frames");
        if (otherIn.events > 0) otherIn.append(out, "Frames");
        if (otherOut.events > 0) otherOut.append(out, "Frames");
        return out.toString();
    }
}
