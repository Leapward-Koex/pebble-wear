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
import android.widget.Toast;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Only a visible activity may open the system confirmation for a staged update. */
public final class WatchUpdateActivity extends Activity {
    private static final Executor installer = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<WatchUpdateActivity> visible = new WeakReference<>(null);
    private static Intent confirmation;
    private static boolean installing;
    private static String failure;
    private static int attemptedVersion;
    private static final Runnable timeout = () -> {
        installing = false;
        failure = "No response from the installer. Try again.";
        refresh();
    };
    private WatchPage page;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new WatchPage(this);
        setContentView(page);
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
        page.clear();
        page.scrollTo(0, 0);
        int version = WatchUpdates.stagedVersion(this);
        if (installing) {
            page.title(R.drawable.watch_update, "Watch installer");
            page.message("Confirm the update when Wear OS asks.");
            return;
        }
        if (version > 0 && attemptedVersion != 0 && version != attemptedVersion) failure = null;
        if (version == 0) {
            // Digest verification can remove an invalid file before reporting the failure.
            if (failure != null) {
                page.title(R.drawable.watch_warning, "Update failed");
                page.warning(failure);
            } else {
                page.title(R.drawable.watch_check, "Watch update");
                page.message("Build " + BuildConfig.VERSION_CODE + " installed. No update waiting.");
            }
            page.primary("Done", this::finish);
            return;
        }

        page.title(failure == null ? R.drawable.watch_update : R.drawable.watch_warning, "Watch update");
        if (getPackageManager().canRequestPackageInstalls()) {
            page.message("Build " + BuildConfig.VERSION_CODE + " → " + version);
            if (failure != null) page.warning(failure);
            page.primary(failure == null ? "Install update" : "Try again", () -> submit(version));
        } else {
            if (failure == null) page.message("Allow installs from Pebble Full, then return here.");
            else page.warning(failure);
            page.primary("Open settings", () -> openSettings(version));
        }
        page.button("Later", this::finish);
    }

    private void openSettings(int version) {
        attemptedVersion = version;
        failure = null;
        Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
            } catch (ActivityNotFoundException | SecurityException unsupported) {
                page.clear();
                page.scrollTo(0, 0);
                page.title(R.drawable.watch_warning, "Install manually");
                page.warning("Wear OS couldn’t open install settings.");
                page.message("On your phone, open Watch update and save the watch APK to sideload it.");
                page.primary("Done", this::finish);
            }
        }
    }

    private void submit(int version) {
        if (installing) {
            return;
        }
        attemptedVersion = version;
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
            failure = null;
            WatchUpdates.cleanInstalled(context);
            if (activity != null) {
                Toast.makeText(context, "Pebble Full updated", Toast.LENGTH_SHORT).show();
                activity.finish();
            }
            return;
        }
        failure = switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED -> "Install cancelled.";
            case PackageInstaller.STATUS_FAILURE_STORAGE -> "Free some watch storage, then try again.";
            case PackageInstaller.STATUS_FAILURE_BLOCKED -> "Watch settings blocked this installation.";
            case PackageInstaller.STATUS_FAILURE_INVALID -> "Send the update again from your phone.";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This build isn’t compatible with your watch.";
            default -> description == null ? "Installation failed. Try again." : description;
        };
        refresh();
    }
}
