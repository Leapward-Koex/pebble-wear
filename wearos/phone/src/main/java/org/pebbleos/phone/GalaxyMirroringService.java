package org.pebbleos.phone;

import android.content.Context;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.Keep;
import java.util.ArrayList;

/** Short-lived Shizuku user service. Only the initiating app can request the next observation. */
@Keep
public final class GalaxyMirroringService extends IGalaxyMirroring.Stub {
    private final int appUid;
    private GalaxyUi ui;
    private GalaxyRun run;
    private boolean started;
    private final Handler deadline = new Handler(Looper.getMainLooper());
    private final Runnable expire = this::shutdown;

    public GalaxyMirroringService(Context context) {
        appUid = context.getApplicationInfo().uid;
    }

    private void checkCaller() {
        if (Binder.getCallingUid() != appUid || Process.myUid() != Process.SHELL_UID) {
            throw new SecurityException("Requires the companion and wireless debugging");
        }
    }

    @Override public synchronized boolean prepare(String[] labels, String mode) {
        checkCaller();
        if (started) return false;
        started = true;
        long caller = Binder.clearCallingIdentity();
        try {
            ui = GalaxyUi.open();
            run = new GalaxyRun(labels, GalaxyRun.Mode.valueOf(mode), SystemClock.elapsedRealtime());
            // Release screen access even if Android freezes the phone app while Wearable is open.
            deadline.postDelayed(expire, GalaxyRun.TIMEOUT_MS + 1_000);
            return true;
        } catch (Exception | LinkageError unavailable) {
            shutdown();
            return false;
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    @Override public synchronized Bundle step() {
        checkCaller();
        if (ui == null || run == null) throw new IllegalStateException("Run is closed");
        long caller = Binder.clearCallingIdentity();
        try (var screen = new Screen()) {
            screen.read(ui.root());
            var stop = run.advance(screen.tree, screen.window, SystemClock.elapsedRealtime(), (id, scroll) -> {
                // Resolve the chosen node again immediately before acting. Never tap screen coordinates.
                try (var fresh = new Screen()) {
                    fresh.read(ui.root());
                    if (screen.window != fresh.window || !screen.tree.equals(fresh.tree)) return false;
                    var target = fresh.nodes.get(id);
                    return target.performAction(scroll ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_CLICK);
                }
            });
            var reply = new Bundle();
            reply.putString("stop", stop.name());
            reply.putString("last", run.last().name());
            reply.putInt("scrolls", run.scrolls());
            if (screen.tree != null && GalaxyScreen.isSamsung(screen.tree.pkg())) {
                reply.putBoolean("wearable", true);
                reply.putBoolean("manager", screen.tree.pkg().equals("com.samsung.wearable.watch7plugin"));
                reply.putInt("switches", screen.switches);
            }
            var outcomes = run.outcomes();
            String[] values = new String[outcomes.length];
            for (int i = 0; i < values.length; i++) values[i] = outcomes[i].name();
            reply.putStringArray("outcomes", values);
            if (stop != GalaxyRun.Stop.RUNNING) shutdown();
            return reply;
        } catch (Exception | LinkageError failure) {
            shutdown();
            throw new IllegalStateException("Couldn’t verify the Galaxy Wearable screen");
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    private synchronized void shutdown() {
        deadline.removeCallbacks(expire);
        run = null;
        if (ui != null) {
            ui.close();
            ui = null;
        }
    }

    @Override public void destroy() {
        // The Shizuku server calls this transaction when the client unbinds or dies.
        System.exit(0);
    }

    private static final class Screen implements AutoCloseable {
        private final ArrayList<AccessibilityNodeInfo> nodes = new ArrayList<>();
        private GalaxyScreen.Node tree;
        private int window, switches;

        void read(AccessibilityNodeInfo root) {
            if (root == null) return;
            window = root.getWindowId();
            tree = collect(root, 0);
        }

        private static String string(CharSequence value) {
            return value == null || value.length() > 256 ? "" : value.toString();
        }

        private GalaxyScreen.Node collect(AccessibilityNodeInfo node, int depth) {
            int id = nodes.size();
            nodes.add(node);
            if (id >= 600 || depth > 32 || node.getWindowId() != window) {
                throw new IllegalStateException("Unexpected window layout");
            }
            String pkg = string(node.getPackageName());
            var children = new ArrayList<GalaxyScreen.Node>();
            if (depth == 0 && !GalaxyScreen.isSamsung(pkg)) {
                // Only observe package identity while waiting for Galaxy Wearable to open.
                return new GalaxyScreen.Node(id, pkg, "", "", "", false, false, false, false, false, children);
            }
            if (node.isCheckable()) switches++;
            for (int i = 0; i < node.getChildCount(); i++) {
                var child = node.getChild(i);
                if (child == null) continue;
                if (child.isVisibleToUser()) children.add(collect(child, depth + 1));
                else child.recycle();
            }
            return new GalaxyScreen.Node(id, pkg, string(node.getClassName()), string(node.getText()),
                    string(node.getContentDescription()), node.isEnabled(), node.isClickable(),
                    node.isCheckable(), node.isChecked(), node.isScrollable(), children);
        }

        @Override public void close() {
            for (var node : nodes) node.recycle();
        }
    }
}
