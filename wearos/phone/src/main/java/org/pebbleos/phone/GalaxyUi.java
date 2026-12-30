package org.pebbleos.phone;

import android.app.UiAutomation;
import android.os.Binder;
import android.os.Build;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.accessibility.AccessibilityNodeInfo;
import java.lang.reflect.Method;

/** Short-lived active-window access inside the Shizuku shell service. */
final class GalaxyUi implements AutoCloseable {
    private final HandlerThread callbacks;
    private final Object connection;
    private final UiAutomation automation;
    private final Method disconnect;
    private boolean closed;

    private GalaxyUi(HandlerThread callbacks, Object connection, UiAutomation automation, Method disconnect) {
        this.callbacks = callbacks;
        this.connection = connection;
        this.automation = automation;
        this.disconnect = disconnect;
    }

    static GalaxyUi open() throws Exception {
        if (Build.VERSION.SDK_INT < 30 || Process.myUid() != Process.SHELL_UID) {
            throw new SecurityException("Requires an Android 11 or later Shizuku shell service");
        }
        // These framework entry points are hidden from the SDK, including on Android 16.
        var constructor = UiAutomation.class.getConstructor(Looper.class,
                Class.forName("android.app.IUiAutomationConnection"));
        Method connect = UiAutomation.class.getMethod("connect", int.class);
        Method disconnect = UiAutomation.class.getMethod("disconnect");
        Object connection = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
        var callbacks = new HandlerThread("GalaxyUi");
        callbacks.start();
        GalaxyUi ui = null;
        // UiAutomationConnection records the Binder caller as its owner. Use the service
        // identity consistently, even when open and close run on different Binder threads.
        long identity = Binder.clearCallingIdentity();
        try {
            UiAutomation automation = constructor.newInstance(callbacks.getLooper(), connection);
            ui = new GalaxyUi(callbacks, connection, automation, disconnect);
            connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            return ui;
        } catch (Exception | Error failure) {
            if (ui == null) callbacks.quitSafely();
            else ui.close();
            throw failure;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /** The caller owns the returned node and must recheck the active package before acting. */
    synchronized AccessibilityNodeInfo root() {
        if (closed) return null;
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                automation.clearCache();
            } else {
                // On Android 11–13 reapplying this session's unchanged service info clears
                // the accessibility cache, including the descendants of recycled list rows.
                var info = automation.getServiceInfo();
                if (info == null) return null;
                automation.setServiceInfo(info);
            }
            return automation.getRootInActiveWindow();
        } catch (IllegalStateException | SecurityException unavailable) {
            return null;
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        long identity = Binder.clearCallingIdentity();
        try {
            disconnect.invoke(automation);
        } catch (ReflectiveOperationException | RuntimeException failed) {
            // Android 11 can time out after registering but before receiving a connection ID.
            // Its UiAutomation.disconnect() then refuses to call the underlying connection.
            try {
                connection.getClass().getMethod("disconnect").invoke(connection);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // An unregistered connection has nothing to release.
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
            callbacks.quitSafely();
        }
    }
}
