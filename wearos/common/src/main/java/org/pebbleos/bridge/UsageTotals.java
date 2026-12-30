package org.pebbleos.bridge;

import java.util.Arrays;

/** Elapsed time is monotonic. Only totals survive a process restart. */
public final class UsageTotals {
    public static final String PAYLOAD = "usageV1";
    public static final String RESET = "resetUsageV1";

    public enum Metric {
        SINCE, TRACKED, ACTIVE, MINIMAL, PEBBLE, HIDDEN,
        RUNNING, PARKED, BACKGROUND_RUNNING, FRAMES,
        UNPLUGGED, DROP, RESUMES, RESUME_MS,
        USER_WAKES, PHONE_WAKES, ALARM_WAKES, AMBIENT_WAKES, BACKGROUND_WAKES, OTHER_WAKES
    }

    private final long[] totals;
    private long previous;
    private Metric display = Metric.HIDDEN;
    private Metric engine;
    private Metric pendingWake;
    private int unpluggedLevel = -1;
    private int baselineLevel;
    private long priorDrop;

    public UsageTotals(long now, long wallTime, long[] saved) {
        previous = now;
        if (valid(saved)) {
            totals = saved.clone();
        } else {
            totals = new long[Metric.values().length];
            totals[Metric.SINCE.ordinal()] = wallTime;
        }
    }

    public static boolean valid(long[] saved) {
        if (saved == null || saved.length != Metric.values().length || saved[Metric.SINCE.ordinal()] <= 0) {
            return false;
        }
        for (long value : saved) {
            if (value < 0) {
                return false;
            }
        }
        long tracked = saved[Metric.TRACKED.ordinal()];
        long running = saved[Metric.RUNNING.ordinal()];
        long active = saved[Metric.ACTIVE.ordinal()];
        long background = saved[Metric.BACKGROUND_RUNNING.ordinal()];
        return active + saved[Metric.MINIMAL.ordinal()] + saved[Metric.PEBBLE.ordinal()]
                + saved[Metric.HIDDEN.ordinal()] == tracked
                && running <= tracked - saved[Metric.PARKED.ordinal()]
                && background <= running && background <= tracked - active
                && saved[Metric.UNPLUGGED.ordinal()] <= tracked;
    }

    private void advance(long now) {
        long interval = now - previous;
        if (interval <= 0) {
            return;
        }
        previous = now;
        totals[Metric.TRACKED.ordinal()] += interval;
        totals[display.ordinal()] += interval;
        if (engine != null) {
            totals[engine.ordinal()] += interval;
            if (engine == Metric.RUNNING && display != Metric.ACTIVE) {
                totals[Metric.BACKGROUND_RUNNING.ordinal()] += interval;
            }
        }
        if (unpluggedLevel >= 0) {
            totals[Metric.UNPLUGGED.ordinal()] += interval;
        }
    }

    public void display(long now, Metric mode) {
        advance(now);
        display = mode;
    }

    public void requested(Metric cause) {
        pendingWake = cause;
    }

    public void engine(long now, boolean ready, boolean parked) {
        advance(now);
        if (!ready) {
            engine = null;
            pendingWake = null;
        } else if (parked) {
            engine = Metric.PARKED;
        } else {
            if (engine == Metric.PARKED) {
                Metric cause = pendingWake == null ? Metric.OTHER_WAKES : pendingWake;
                totals[cause.ordinal()]++;
            }
            engine = Metric.RUNNING;
            pendingWake = null;
        }
    }

    public void resumeLatency(long milliseconds) {
        totals[Metric.RESUMES.ordinal()]++;
        totals[Metric.RESUME_MS.ordinal()] += milliseconds;
    }

    public void frame() {
        if (display == Metric.ACTIVE) {
            totals[Metric.FRAMES.ordinal()]++;
        }
    }

    public boolean battery(long now, int level, boolean powered) {
        int next = powered || level < 0 || level > 100 ? -1 : level;
        if (next == unpluggedLevel) {
            return false;
        }
        advance(now);
        if (unpluggedLevel < 0) {
            baselineLevel = next;
            priorDrop = totals[Metric.DROP.ordinal()];
        }
        if (next >= 0) {
            totals[Metric.DROP.ordinal()] = priorDrop + Math.max(0, baselineLevel - next);
        }
        unpluggedLevel = next;
        return true;
    }

    public void reset(long now, long wallTime) {
        Arrays.fill(totals, 0);
        totals[Metric.SINCE.ordinal()] = wallTime;
        previous = now;
        baselineLevel = unpluggedLevel;
        priorDrop = 0;
        pendingWake = null;
    }

    public long[] snapshot(long now) {
        advance(now);
        return totals.clone();
    }
}
