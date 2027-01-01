package org.pebbleos.phone;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import org.pebbleos.phone.GalaxyScreen.Kind;
import org.pebbleos.phone.GalaxyScreen.Node;
import org.pebbleos.phone.GalaxyScreen.Step;

/** One explicit run. Only the client can advance it, one freshly observed window at a time. */
final class GalaxyRun {
    static final int LIMIT = 8;
    static final long TIMEOUT_MS = 60_000;
    enum Mode { CHECK, DISABLE, RESTORE }
    enum Outcome { PENDING, ON, OFF, UNVERIFIED, CHANGED }
    enum Stop { RUNNING, COMPLETE, TIMEOUT, LEFT, UNSUPPORTED, AMBIGUOUS, NOT_FOUND, UNVERIFIED, REJECTED }

    interface Action {
        boolean perform(int id, boolean scroll);
    }

    private final String[] labels;
    private final Mode mode;
    private final long deadline;
    private final Outcome[] outcomes;
    private Node previous;
    private int window, navigation, verifying = -1, scrolls;
    private long verifyUntil, settleUntil;
    private boolean seenSamsung, waitingForScroll;
    private Stop stop = Stop.RUNNING;
    private Kind last = Kind.UNKNOWN;

    GalaxyRun(String[] names, Mode mode, long now) {
        // A restore can combine verified changes from several earlier selections. It still
        // has one deadline and must verify each individual switch before moving on.
        if (names == null || names.length == 0 || (mode != Mode.RESTORE && names.length > LIMIT)) {
            throw new IllegalArgumentException();
        }
        var unique = new HashSet<String>();
        for (String name : names) {
            if (name == null || !GalaxyScreen.validLabel(name) || !unique.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
        }
        labels = names.clone();
        this.mode = mode;
        deadline = now + TIMEOUT_MS;
        outcomes = new Outcome[names.length];
        Arrays.fill(outcomes, Outcome.PENDING);
    }

    int scrolls() { return scrolls; }
    Kind last() { return last; }
    Outcome[] outcomes() { return outcomes.clone(); }

    private Stop finish(Stop reason) {
        previous = null;
        return stop = verifying < 0 ? reason : Stop.UNVERIFIED;
    }

    Stop advance(Node tree, int windowId, long now, Action action) {
        if (stop != Stop.RUNNING) return stop;
        if (now >= deadline) return finish(Stop.TIMEOUT);
        if (verifying >= 0 && now >= verifyUntil) return finish(Stop.UNVERIFIED);
        if (tree == null || !GalaxyScreen.isSamsung(tree.pkg())) {
            previous = null;
            if (seenSamsung && tree != null) return finish(Stop.LEFT);
            return now >= deadline - TIMEOUT_MS + 15_000 && !seenSamsung ? finish(Stop.UNSUPPORTED) : stop;
        }
        seenSamsung = true;
        // Never act during a transition or on stale node handles.
        boolean stable = windowId == window && tree.equals(previous);
        previous = tree;
        window = windowId;
        if (!stable || now < settleUntil) {
            if (!stable) waitingForScroll = false;
            return stop;
        }
        boolean desired = mode == Mode.RESTORE;
        if (verifying >= 0) {
            Step observed = GalaxyScreen.inspect(tree, labels[verifying], desired, false);
            if (observed.kind() != Kind.ALREADY) return stop;
            outcomes[verifying] = Outcome.CHANGED;
            verifying = -1;
        }

        Step scroll = null;
        for (int i = 0; i < labels.length; i++) {
            if (outcomes[i] != Outcome.PENDING) continue;
            Step step = GalaxyScreen.inspect(tree, labels[i], desired, navigation < 3);
            if (step.kind() != Kind.UNKNOWN) last = step.kind();
            switch (step.kind()) {
                case WATCH_SETTINGS, NOTIFICATIONS, APP_NOTIFICATIONS -> {
                    int next = step.kind() == Kind.WATCH_SETTINGS ? 1 : step.kind() == Kind.NOTIFICATIONS ? 2 : 3;
                    if (next <= navigation) return stop;
                    navigation = next;
                    previous = null;
                    if (!action.perform(step.id(), false)) return finish(Stop.REJECTED);
                    return stop;
                }
                case UNKNOWN -> { return stop; } // The user can still open App notifications manually.
                case AMBIGUOUS -> { return finish(Stop.AMBIGUOUS); }
                case ALREADY -> outcomes[i] = desired ? Outcome.ON : Outcome.OFF;
                case CHANGE -> {
                    if (mode == Mode.CHECK) {
                        outcomes[i] = Outcome.ON;
                    } else {
                        verifying = i;
                        verifyUntil = now + 5_000;
                        outcomes[i] = Outcome.UNVERIFIED;
                        previous = null;
                        // No retry, even if the switch disappears or the click response is lost.
                        if (!action.perform(step.id(), false)) return finish(Stop.REJECTED);
                        return stop;
                    }
                }
                case SCROLL -> scroll = step;
                case ABSENT -> { /* Look for any other selected apps on this page. */ }
            }
            navigation = 3;
        }
        for (Outcome result : outcomes) {
            if (result != Outcome.PENDING) continue;
            if (scroll == null || scrolls >= 35 || waitingForScroll) return finish(Stop.NOT_FOUND);
            if (!action.perform(scroll.id(), true)) return finish(Stop.NOT_FOUND);
            scrolls++;
            waitingForScroll = true;
            settleUntil = now + 650;
            return stop;
        }
        return finish(Stop.COMPLETE);
    }
}
