package org.pebbleos.wear;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.FragmentActivity;
import java.io.IOException;

/** The watch owns Android permission prompts and retains a way out of a failed guest boot. */
public final class WatchAccessActivity extends FragmentActivity {
    static final String RECOVERY = "recovery";
    private static final int REQUEST_ACCESS = 1;
    private WatchPage page;
    private final ActivityResultLauncher<Intent> settings =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> accessChanged());

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new WatchPage(this);
        setContentView(page);
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        page.clear();
        boolean recovery = getIntent().getBooleanExtra(RECOVERY, false) || RuntimeBridge.INSTANCE.recoveryBlocked();
        if (recovery) {
            page.title(R.drawable.watch_warning, "Recovery");
            page.warning("Pebble couldn’t start.");
            page.primary("Safe restart", () -> confirmRestart(this));
            page.section("Watch access");
        } else {
            page.title("Watch access");
        }
        permission(R.drawable.watch_steps, "Steps", "Allow activity", Manifest.permission.ACTIVITY_RECOGNITION);
        // Passive readings need two separate grants on Wear OS 4 and later.
        String heart = Build.VERSION.SDK_INT >= 36
                ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS;
        if (Build.VERSION.SDK_INT >= 33 && granted(heart)) {
            permission(R.drawable.watch_heart, "Heart rate", "Allow in background", Build.VERSION.SDK_INT >= 36
                    ? "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" : "android.permission.BODY_SENSORS_BACKGROUND");
        } else {
            permission(R.drawable.watch_heart, "Heart rate", "Allow access", heart);
        }

        page.section("Features");
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            permission(R.drawable.watch_notifications, "Notifications", "Allow alerts", Manifest.permission.POST_NOTIFICATIONS);
        } else {
            boolean enabled = getSystemService(NotificationManager.class).areNotificationsEnabled();
            page.row(R.drawable.watch_notifications, "Notifications", enabled ? "Allowed" : "Off in settings",
                    enabled ? R.color.pebble_success : R.color.pebble_warning, () -> open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
        }
        permission(R.drawable.watch_mic, "Microphone", "Allow voice input", Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 31) {
            boolean exact = getSystemService(AlarmManager.class).canScheduleExactAlarms();
            page.row(R.drawable.watch_alarm, "Alarms", exact ? "Precise" : "May be late",
                    exact ? R.color.pebble_success : R.color.pebble_warning, () -> open(appIntent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)));
        }
        boolean unrestricted = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        page.row(R.drawable.watch_battery, "Battery", unrestricted ? "Unrestricted" : "Optimized",
                unrestricted ? R.color.pebble_success : R.color.pebble_dark_muted, () -> open(unrestricted
                        ? new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        : appIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)));

        page.section("Help");
        page.row(R.drawable.watch_help, "Gesture guide", "How to use Pebble", () -> WatchGuide.show(this));
        page.row(R.drawable.watch_settings, "App settings", "Wear OS", this::appSettings);
        if (!recovery) {
            page.row(R.drawable.watch_restart, "Safe restart", "Skip last app", () -> confirmRestart(this));
        }
        page.button("Done", this::finish);
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void permission(int icon, String label, String action, String permission) {
        if (granted(permission)) {
            page.row(icon, label, "Allowed", R.color.pebble_success, this::appSettings);
        } else if (WatchPermissions.denied(this, permission)
                && !shouldShowRequestPermissionRationale(permission)) {
            page.row(icon, label, "Enable in settings", R.color.pebble_warning, this::appSettings);
        } else {
            page.row(icon, label, action, () -> requestPermissions(new String[]{permission}, REQUEST_ACCESS));
        }
    }

    private Intent appIntent(String action) {
        return new Intent(action, Uri.parse("package:" + getPackageName()));
    }

    private void appSettings() {
        open(appIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS));
    }

    private void open(Intent intent) {
        try {
            settings.launch(intent);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            if (!Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(intent.getAction())) {
                appSettings();
            } else {
                Toast.makeText(this, "Open Wear OS settings to manage access", Toast.LENGTH_LONG).show();
            }
        }
    }

    static void confirmRestart(Activity activity) {
        var page = new WatchPage(activity);
        var dialog = page.dialog(activity);
        page.title(R.drawable.watch_restart, "Safe restart?");
        page.message("Skip the last app and background worker.");
        page.primary("Restart", () -> {
            dialog.dismiss();
            restart(activity);
        });
        page.button("Cancel", dialog::dismiss);
        dialog.show();
    }

    private static void restart(Activity activity) {
        try {
            RuntimeBridge.INSTANCE.start(activity);
            RuntimeBridge.INSTANCE.retry();
            activity.startActivity(new Intent(activity, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            activity.finish();
        } catch (IOException error) {
            Toast.makeText(activity, R.string.start_failed, Toast.LENGTH_LONG).show();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode != REQUEST_ACCESS) return;
        WatchPermissions.recordResult(this, permissions, grants);
        accessChanged();
    }

    private void accessChanged() {
        RuntimeBridge.INSTANCE.resourcesChanged();
        HostServices.register(this);
        render();
    }
}
