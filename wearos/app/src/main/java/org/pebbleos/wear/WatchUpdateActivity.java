package org.pebbleos.wear;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.pebbleos.bridge.ui.Ui;

/** Only a visible activity may open the system confirmation for a staged update. */
public final class WatchUpdateActivity extends Activity {
    private static final Executor installer = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<WatchUpdateActivity> visible = new WeakReference<>(null);
    private static Intent confirmation;
    private static boolean installing;
    private static String failure;
    private static final Runnable timeout = () -> {
        installing = false;
        failure = "No response from the installer. Try again.";
        refresh();
    };
    private LinearLayout body;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        body = Ui.column(this);
        body.setPadding(Ui.dp(this, 18), Ui.dp(this, 32), Ui.dp(this, 18), Ui.dp(this, 34));
        scroll.addView(body);
        setContentView(scroll);
    }

    @Override protected void onResume() {
        super.onResume();
        visible = new WeakReference<>(this);
        WatchUpdates.takeReview(this);
        render();
        openConfirmation();
    }

    @Override protected void onPause() {
        if (visible.get() == this) {
            visible.clear();
        }
        super.onPause();
    }

    private static void refresh() {
        WatchUpdateActivity activity = visible.get();
        if (activity != null && !activity.isFinishing()) {
            activity.render();
        }
    }

    private void render() {
        body.removeAllViews();
        int version = WatchUpdates.stagedVersion(this);
        var title = Ui.title(this, "Pebble Full", 20);
        title.setGravity(Gravity.CENTER);
        Ui.add(body, title);
        if (version == 0) {
            text("No pending update. Build " + BuildConfig.VERSION_CODE + " is installed.");
            Ui.add(body, Ui.button(this, "Done", true, this::finish));
            return;
        }
        text("Build " + BuildConfig.VERSION_CODE + " → " + version);
        if (installing) {
            text("Waiting for the watch installer…");
            return;
        }
        if (failure != null) {
            text(failure);
        }
        if (getPackageManager().canRequestPackageInstalls()) {
            Ui.add(body, Ui.button(this, "Install update", true, () -> submit(version)));
        } else {
            text("Allow installs from Pebble Full, then come back here.");
            Ui.add(body, Ui.button(this, "Open settings", true, this::openSettings));
        }
        Ui.add(body, Ui.button(this, "Later", false, this::finish));
    }

    private void text(String message) {
        var label = Ui.text(this, message, 14, Ui.MUTED);
        label.setGravity(Gravity.CENTER);
        Ui.add(body, label);
    }

    private void openSettings() {
        failure = null;
        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
            } catch (ActivityNotFoundException | SecurityException unsupported) {
                failure = "This watch has no install permission screen. Use the standalone watch APK.";
                render();
            }
        }
    }

    private void submit(int version) {
        if (installing) {
            return;
        }
        installing = true;
        failure = null;
        render();
        Context context = getApplicationContext();
        main.postDelayed(timeout, 120_000);
        installer.execute(() -> {
            try {
                WatchUpdates.install(context, version);
            } catch (IOException | RuntimeException error) {
                main.post(() -> onInstallerResult(context, PackageInstaller.STATUS_FAILURE,
                        error.getMessage(), null));
            }
        });
    }

    private void openConfirmation() {
        if (confirmation == null || isFinishing()) {
            return;
        }
        Intent prompt = confirmation;
        confirmation = null;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 120_000);
        try {
            startActivity(prompt);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            onInstallerResult(this, PackageInstaller.STATUS_FAILURE,
                    "Wear OS could not open the installer. Use the standalone watch APK.", null);
        }
    }

    static void onInstallerResult(Context context, int status, String description, Intent prompt) {
        main.removeCallbacks(timeout);
        WatchUpdateActivity activity = visible.get();
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && prompt != null) {
            confirmation = prompt;
            installing = true;
            if (activity != null && !activity.isFinishing()) {
                activity.openConfirmation();
            } else {
                WatchUpdates.notifyReady(context);
            }
            return;
        }
        confirmation = null;
        installing = false;
        if (status == PackageInstaller.STATUS_SUCCESS) {
            WatchUpdates.cleanInstalled(context);
            if (activity != null) {
                Toast.makeText(context, "Pebble Full updated", Toast.LENGTH_SHORT).show();
                activity.finish();
            }
            return;
        }
        failure = switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled. The update is still ready.";
            case PackageInstaller.STATUS_FAILURE_STORAGE -> "Free some watch storage, then try again.";
            case PackageInstaller.STATUS_FAILURE_BLOCKED -> "Watch settings blocked this installation.";
            default -> description == null ? "Installation failed. Try again." : description;
        };
        refresh();
    }
}
