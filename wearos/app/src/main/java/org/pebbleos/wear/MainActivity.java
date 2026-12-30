package org.pebbleos.wear;

import android.Manifest;
import android.os.Bundle;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.InputDevice;
import android.view.Display;
import android.view.ViewConfiguration;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.content.Intent;
import android.widget.Toast;
import androidx.fragment.app.FragmentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.wear.ambient.AmbientModeSupport;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.AmbientStyle;
import org.pebbleos.bridge.ui.Ui;
import org.pebbleos.wear.DisplayPolicy.Screen;
import java.io.IOException;
import java.io.FileDescriptor;
import java.io.PrintWriter;

@SuppressWarnings("deprecation")
public final class MainActivity extends FragmentActivity
        implements AmbientModeSupport.AmbientCallbackProvider {
    private PebbleView view;
    private final DisplayPolicy displayPolicy = new DisplayPolicy(SystemClock::elapsedRealtime);
    private Screen screen;
    private SharedPreferences runtimeOptions;
    private boolean firmwareRequested, ticksRegistered;
    private boolean homeApp, guideShowing, guidePresented, idleWatchfaceRequested;
    private int homeKeyDown = KeyEvent.KEYCODE_UNKNOWN;
    private boolean homeKeyHeld;
    private boolean resumed;
    private boolean touchOnly;
    private boolean activeBeforePause;
    private boolean pendingHomeBack;
    private boolean permissionInProgress;
    private boolean accessOpening;
    private Dialog pebbleDialog;
    private static final int WATCH_PERMISSION_REQUEST = 11;
    private static final long WATCHFACE_IDLE_MS = 60000;
    private static final String WEAR_ALWAYS_ON = "ambient_enabled";
    private final Handler displayHandler = new Handler(android.os.Looper.getMainLooper());
    private DisplayManager displays;
    private PowerManager power;
    private int heldKeys;
    // The guest triggers Quick Launch at 400 ms. Allow for delivery and wake latency.
    private static final int SHORTCUT_HOLD_MS = 650;
    private int shortcutKey = -1;
    private boolean pendingBackShortcut;
    private final Runnable endShortcut = this::releaseShortcut;
    private final ActivityResultLauncher<Intent> wearApps = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == WearAppsActivity.RESULT_HOLD_BACK) {
                    pendingBackShortcut = true;
                    dispatchPendingShortcut();
                }
            });
    private final Runnable recheckDisplay = this::syncDisplay;
    private final Runnable returnToFace = () -> {
        if (!dailyMode() || screen != Screen.INTERACTIVE || (permissionInProgress && pebbleDialog == null)) {
            return;
        }
        requestIdleWatchface();
    };
    private void refreshAmbient() {
        if (screen == Screen.AMBIENT && view != null &&
                (!view.faceAmbient() || !RuntimeBridge.INSTANCE.returningToWatchface())) {
            view.refreshAmbient();
        }
    }
    private final SharedPreferences.OnSharedPreferenceChangeListener displayOptionsChanged = (preferences, key) -> {
        if (WatchOptions.REVIEW_UPDATE.equals(key) && preferences.getBoolean(key, false)) {
            postPermissionPrompt();
        }
        if (key == null || WatchOptions.TOUCH_ONLY.equals(key) || WatchOptions.GESTURE_UP.equals(key)
                || WatchOptions.GESTURE_DOWN.equals(key)) {
            applyInputOptions();
        }
        if (key == null || WatchOptions.SCALING.equals(key) || WatchOptions.COLOUR.equals(key)
                || WatchOptions.SPACING.equals(key) || WatchOptions.GRID_COLOUR.equals(key)
                || WatchOptions.GRID_OPACITY.equals(key) || DisplayProfiles.isProfile(key)) {
            applyDisplayOptions();
        }
        if (key == null || WatchOptions.AOD_MODE.equals(key) || WatchOptions.AOD_DATE.equals(key)
                || WatchOptions.AOD_BATTERY.equals(key) || AmbientStyle.KEY.equals(key)) {
            applyAmbientOptions();
        }
    };
    private void applyInputOptions() {
        boolean enabled = runtimeOptions.getBoolean(WatchOptions.TOUCH_ONLY, WatchOptions.DEFAULT_TOUCH_ONLY);
        if (view == null) {
            return;
        }
        view.gestureOptions(runtimeOptions.getString(WatchOptions.GESTURE_UP, WatchOptions.DEFAULT_GESTURE_UP),
                runtimeOptions.getString(WatchOptions.GESTURE_DOWN, WatchOptions.DEFAULT_GESTURE_DOWN));
        if (touchOnly != enabled) {
            releaseKeys();
            touchOnly = enabled;
            view.touchOnly(enabled);
            if (enabled && guideShowing && pebbleDialog != null) {
                pebbleDialog.dismiss();
            }
        }
    }

    private String displayedFace = "";
    private void applyDisplayOptions() {
        if (view != null) {
            displayedFace = RuntimeBridge.INSTANCE.activeFace();
            var style = DisplayProfiles.read(runtimeOptions, displayedFace);
            view.displayOptions(style.getString(WatchOptions.SCALING), style.getString(WatchOptions.COLOUR),
                    style.getInt(WatchOptions.SPACING), style.getInt(WatchOptions.GRID_COLOUR),
                    style.getInt(WatchOptions.GRID_OPACITY));
        }
    }
    private void applyAmbientOptions() {
        if (view == null) {
            return;
        }
        String previous = view.ambientMode();
        view.ambientOptions(runtimeOptions.getString(WatchOptions.AOD_MODE, WatchOptions.DEFAULT_AOD_MODE),
                runtimeOptions.getBoolean(WatchOptions.AOD_DATE, WatchOptions.DEFAULT_AOD_DATE),
                runtimeOptions.getBoolean(WatchOptions.AOD_BATTERY, WatchOptions.DEFAULT_AOD_BATTERY),
                runtimeOptions.getString(AmbientStyle.KEY, AmbientStyle.DEFAULT));
        if (screen == Screen.AMBIENT && !previous.equals(view.ambientMode())) {
            updateSurface();
        }
    }
    private final DisplayManager.DisplayListener displayChanges = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (id == Display.DEFAULT_DISPLAY) {
                syncDisplay();
            }
        }
    };
    private final BroadcastReceiver screenChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                onWakeSignal();
            } else {
                displayPolicy.cancelWake();
                syncDisplay();
            }
        }
    };
    private final BroadcastReceiver visibleTicks = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (screen == Screen.INTERACTIVE) {
                RuntimeBridge.INSTANCE.refreshInteractiveClock();
            } else if (view != null) {
                syncDisplay();
                if (screen != Screen.AMBIENT) {
                    return;
                }
                if (!Intent.ACTION_TIME_TICK.equals(intent.getAction())) {
                    view.clockChanged();
                }
                refreshAmbient();
            }
        }
    };
    private final ContentObserver alwaysOnChanges = new ContentObserver(displayHandler) {
        @Override public void onChange(boolean selfChange) { syncDisplay(); }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener permissionChanges = (prefs, key) -> {
        if (key != null && key.startsWith(WatchPermissions.PENDING)) postPermissionPrompt();
    };

    @Override public void dump(String prefix, FileDescriptor fd, PrintWriter writer, String[] args) {
        super.dump(prefix, fd, writer, args);
        writer.println(prefix + "Pebble firmware parked: " + RuntimeBridge.INSTANCE.nativeIsParked());
        writer.println(prefix + "Pebble hardware: " + RuntimeBridge.INSTANCE.diagnostics());
        writer.println(prefix + "Pebble ambient: " + (screen == Screen.AMBIENT) + ", resumed: " + resumed
                + ", screen: " + screen + ", home: " + homeApp
                + ", aod: " + (view == null ? "unavailable" : view.ambientMode()));
        writer.println(prefix + "Pebble display: " + panelState() + ", interactive: " + power.isInteractive()
                + ", frame: " + RuntimeBridge.INSTANCE.frameGeneration());
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        guidePresented = state != null && state.getBoolean("guidePresented");
        power = getSystemService(PowerManager.class);
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayChanges, displayHandler);
        IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenChanges, screenFilter);
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(WEAR_ALWAYS_ON), false, alwaysOnChanges);
        AlarmBridge.restore(this);
        if (getIntent().getBooleanExtra("alarm", false)) { setShowWhenLocked(true); setTurnScreenOn(true); }
        AmbientModeSupport.attach(this);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (canForwardInput()) {
                    press(0);
                } else if (screen != Screen.AMBIENT) {
                    finish();
                }
            }
        });
        getWindow().getDecorView().setSystemUiVisibility(5894);
        runtimeOptions = getSharedPreferences(RuntimeService.PREFS, MODE_PRIVATE);
        view = new PebbleView(this, this::performGesture);
        view.hidden(true);
        view.setOnClickListener(ignored -> {
            if (RuntimeBridge.INSTANCE.recoveryBlocked()) {
                showAccess();
            }
        });
        setContentView(view);
    }

    private boolean startFirmware() {
        if (firmwareRequested) {
            return true;
        }
        try {
            RuntimeBridge.INSTANCE.start(this);
            firmwareRequested = true;
            return true;
        } catch (IOException error) {
            Log.e("PebbleRuntime", "Firmware resource installation failed", error);
            view = null;
            TextView message = new TextView(this);
            message.setText(R.string.start_failed);
            message.setGravity(17);
            message.setOnClickListener(v -> showAccess());
            setContentView(message);
            return false;
        }
    }


    private void showAccess() {
        if (accessOpening) return;
        accessOpening = true;
        startActivity(new Intent(this, WatchAccessActivity.class));
    }

    private void postPermissionPrompt() {
        getWindow().getDecorView().post(this::showPendingPermission);
    }

    private void showPendingPermission() {
        if (!resumed || screen != Screen.INTERACTIVE || permissionInProgress || accessOpening || !hasWindowFocus()
                || shortcutKey >= 0 || isFinishing() || getIntent().getBooleanExtra("alarm", false)) {
            return;
        }
        if (!guideShowing && WatchUpdates.takeReview(this)) {
            accessOpening = true;
            startActivity(new Intent(this, WatchUpdateActivity.class));
            return;
        }
        if (showControlsGuide()) return;
        if (view != null && !RuntimeBridge.INSTANCE.recoveryBlocked()) {
            WatchPermissions.queue(this, WatchPermissions.ACTIVITY);
        }
        String purpose = WatchPermissions.take(this);
        if (purpose == null) return;
        if (purpose.equals(WatchPermissions.REVIEW)) {
            showAccess();
        } else if (purpose.equals(WatchPermissions.ALARMS)) {
            showPreciseAlarmPrompt();
        } else {
            permissionInProgress = true;
            requestPermissions(new String[]{WatchPermissions.systemPermission(purpose)}, WATCH_PERMISSION_REQUEST);
        }
    }

    private boolean showControlsGuide() {
        if (touchOnly) {
            return false;
        }
        if (guideShowing) return true;
        if (guidePresented || view == null || RuntimeBridge.INSTANCE.recoveryBlocked()) return false;
        var prefs = getSharedPreferences("navigation", MODE_PRIVATE);
        String key = "shortcutGuideHidden";
        if (prefs.getBoolean(key, false)) return false;
        guidePresented = true;
        guideShowing = true;
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(Ui.dp(this, 21), Ui.dp(this, 14), Ui.dp(this, 21), Ui.dp(this, 14));
        content.setBackgroundColor(Color.BLACK);
        var title = Ui.title(this, getString(R.string.shortcut_title), 18);
        title.setGravity(Gravity.CENTER);
        content.addView(title);
        var shortcuts = Ui.text(this, getString(homeApp ? R.string.shortcuts_home : R.string.shortcuts_app), 12, Ui.MUTED);
        shortcuts.setGravity(Gravity.CENTER);
        shortcuts.setLineSpacing(Ui.dp(this, 1), 1f);
        var bodyLayout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLayout.topMargin = Ui.dp(this, 8);
        content.addView(shortcuts, bodyLayout);
        var hide = new CheckBox(this);
        hide.setText(R.string.shortcuts_hide);
        hide.setTextColor(Ui.TEXT);
        hide.setTextSize(12);
        hide.setMinHeight(Ui.dp(this, 32));
        var checkLayout = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        checkLayout.topMargin = Ui.dp(this, 6);
        content.addView(hide, checkLayout);
        var dialog = new Dialog(this, R.style.PebbleTheme);
        var okay = Ui.button(this, getString(android.R.string.ok), true, () -> {
            if (hide.isChecked()) prefs.edit().putBoolean(key, true).apply();
            dialog.dismiss();
        });
        okay.setMinHeight(Ui.dp(this, 48));
        okay.setMinimumHeight(Ui.dp(this, 48));
        okay.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        content.addView(okay, new LinearLayout.LayoutParams(Ui.dp(this, 96), ViewGroup.LayoutParams.WRAP_CONTENT));
        var scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        dialog.setContentView(scroll);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        window.getDecorView().setSystemUiVisibility(5894);
        dialog.setOnDismissListener(ignored -> {
            pebbleDialog = null;
            guideShowing = false;
            postPermissionPrompt();
        });
        pebbleDialog = dialog;
        dialog.show();
        return true;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("guidePresented", guidePresented && !guideShowing);
    }

    private void showPreciseAlarmPrompt() {
        permissionInProgress = true;
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("Keep alarms on time")
            .setMessage("Allow precise alarms so Pebble can ring at the time you set.")
            .setNegativeButton("Later", null)
            .setPositiveButton("Open settings", (ignored, button) -> {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getPackageName())));
                } catch (ActivityNotFoundException unavailable) {
                    Toast.makeText(this, "Precise alarm settings are unavailable on this watch", Toast.LENGTH_LONG).show();
                }
            }).create();
        dialog.setOnDismissListener(ignored -> {
            pebbleDialog = null;
            permissionInProgress = false;
            postPermissionPrompt();
        });
        pebbleDialog = dialog;
        dialog.show();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            recheckForeground();
            restartIdleTimer();
            postPermissionPrompt();
            dispatchPendingShortcut();
        } else {
            WatchAlerts.display(false, screen == Screen.AMBIENT);
            if (view != null) {
                view.releaseInput();
            }
            releaseKeys();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == WATCH_PERMISSION_REQUEST) {
            permissionInProgress = false;
            RuntimeBridge.INSTANCE.resourcesChanged();
            HostServices.register(this);
            if (resumed && RuntimeBridge.INSTANCE.continuous()
                    && permissions.length == 1 && Manifest.permission.POST_NOTIFICATIONS.equals(permissions[0])
                    && results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED) {
                startGuestSession();
            }
            postPermissionPrompt();
        }
    }

    private void startGuestSession() {
        try { GuestSessionService.start(this); }
        catch (RuntimeException error) {
            Log.w("PebbleRuntime", "Background session unavailable", error);
            Toast.makeText(this, "Background session unavailable; keep Pebble visible or reopen it", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        accessOpening = false;
        RuntimeService.startIfEnabled(this);
        resumed = true;
        homeApp = getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME);
        WatchPermissions.state(this).registerOnSharedPreferenceChangeListener(permissionChanges);
        runtimeOptions.registerOnSharedPreferenceChangeListener(displayOptionsChanged);
        applyInputOptions();
        applyDisplayOptions();
        applyAmbientOptions();
        boolean keepRunning = view != null && GuestSessionService.keepRunning(this);
        if (RuntimeService.enabled(this) || keepRunning) WatchPermissions.queue(this, WatchPermissions.NOTIFICATIONS);
        postPermissionPrompt();
        recheckForeground();
        activeBeforePause = false;
        if (pendingHomeBack) {
            pendingHomeBack = false;
            if (touchOnly && homeApp && canForwardInput()) {
                press(0);
            }
        }
        dispatchPendingShortcut();
        if (keepRunning && screen == Screen.INTERACTIVE) startGuestSession();
    }

    @Override protected void onPause() {
        // A Home relaunch pauses this activity before onNewIntent, even while it is on top.
        activeBeforePause = touchOnly && homeApp && canForwardInput() && power.isInteractive()
                && !permissionInProgress && !accessOpening && !getIntent().getBooleanExtra("alarm", false);
        resumed = false;
        WatchAlerts.display(false, false);
        displayPolicy.cancelWake();
        pendingBackShortcut = false;
        WatchPermissions.state(this).unregisterOnSharedPreferenceChangeListener(permissionChanges);
        runtimeOptions.unregisterOnSharedPreferenceChangeListener(displayOptionsChanged);
        syncDisplay();
        super.onPause();
    }

    @Override protected void onStop() {
        activeBeforePause = false;
        pendingHomeBack = false;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (view != null) {
            MotionDiagnostics.screen(view, false);
            PassiveDiagnostics.display(this, false, false, null);
        }
        if (pebbleDialog != null) pebbleDialog.dismiss();
        releaseKeys();
        displayHandler.removeCallbacksAndMessages(null);
        displays.unregisterDisplayListener(displayChanges);
        unregisterReceiver(screenChanges);
        if (ticksRegistered) {
            unregisterReceiver(visibleTicks);
        }
        getContentResolver().unregisterContentObserver(alwaysOnChanges);
        super.onDestroy();
    }

    private boolean dailyMode() {
        return !GuestSessionService.keepRunning(this) && !RuntimeBridge.INSTANCE.appSession()
                && !getIntent().getBooleanExtra("alarm", false);
    }

    private void requestIdleWatchface() {
        if (!idleWatchfaceRequested) {
            idleWatchfaceRequested = RuntimeBridge.INSTANCE.returnToWatchface(this::refreshAmbient);
        }
    }

    private void restartIdleTimer() {
        displayHandler.removeCallbacks(returnToFace);
        if (screen == Screen.INTERACTIVE && dailyMode() && !idleWatchfaceRequested) {
            displayHandler.postDelayed(returnToFace, WATCHFACE_IDLE_MS);
        }
    }

    @Override public void onUserInteraction() {
        super.onUserInteraction();
        if (resumed && screen != Screen.INTERACTIVE && power.isInteractive()) {
            onWakeSignal();
        }
        RuntimeBridge.INSTANCE.cancelIdleWatchface();
        idleWatchfaceRequested = false;
        restartIdleTimer();
    }

    private int panelState() {
        Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
        return display == null ? Display.STATE_UNKNOWN : display.getState();
    }

    private void onWakeSignal() {
        displayPolicy.wake();
        syncDisplay(true);
    }

    private void recheckForeground() {
        if (resumed && screen != Screen.INTERACTIVE) {
            displayPolicy.recheck();
        }
        syncDisplay(true);
    }

    private void syncDisplay() {
        syncDisplay(false);
    }

    private void syncDisplay(boolean redraw) {
        if (view == null) {
            return;
        }
        int displayState = panelState();
        boolean interactive = power.isInteractive();
        Screen next = displayPolicy.resolve(resumed, displayState, interactive, alwaysOnAllowed());
        WatchAlerts.display(next == Screen.INTERACTIVE && hasWindowFocus(), next == Screen.AMBIENT);
        if (!displayPolicy.keepPendingRetry()) {
            displayHandler.removeCallbacks(recheckDisplay);
        }
        if (displayPolicy.transitioning() && !displayHandler.hasCallbacks(recheckDisplay)) {
            int delay = displayPolicy.nextRetryMillis();
            if (delay > 0) {
                displayHandler.postDelayed(recheckDisplay, delay);
            }
        }
        if (next != Screen.INTERACTIVE && (resumed || !interactive || displayState == Display.STATE_OFF)) {
            activeBeforePause = false;
            pendingHomeBack = false;
            if (screen == Screen.INTERACTIVE && dailyMode()) {
                requestIdleWatchface();
            }
        }
        if (next == screen) {
            // A static face may not produce another frame after a draw suppressed in doze.
            if (next == Screen.INTERACTIVE && (redraw || displayPolicy.wakeProgressed())) {
                view.postInvalidateOnAnimation();
            }
            return;
        }
        screen = next;
        MotionDiagnostics.screen(view, next == Screen.INTERACTIVE);
        RuntimeBridge bridge = RuntimeBridge.INSTANCE;
        if (next != Screen.INTERACTIVE) {
            if (pebbleDialog != null) pebbleDialog.hide();
            view.releaseInput();
            releaseKeys();
        } else {
            bridge.cancelIdleWatchface();
            idleWatchfaceRequested = false;
            if (pebbleDialog != null) pebbleDialog.show();
            postPermissionPrompt();
        }
        view.hidden(next == Screen.HIDDEN);
        view.ambient(next == Screen.AMBIENT);
        updateSurface();
        restartIdleTimer();
    }

    private void updateSurface() {
        boolean interactive = screen == Screen.INTERACTIVE;
        boolean ambient = screen == Screen.AMBIENT;
        PassiveDiagnostics.display(this, interactive, ambient, view.ambientMode());
        boolean needsFirmware = interactive || (ambient && view.faceAmbient());
        if (needsFirmware && !startFirmware()) {
            return;
        }
        boolean needsTicks = interactive || (ambient && !view.ambientOff());
        if (ticksRegistered != needsTicks) {
            if (needsTicks) {
                IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_TICK);
                filter.addAction(Intent.ACTION_TIME_CHANGED);
                filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
                filter.addAction(Intent.ACTION_DATE_CHANGED);
                filter.addAction(Intent.ACTION_LOCALE_CHANGED);
                registerReceiver(visibleTicks, filter);
            } else {
                unregisterReceiver(visibleTicks);
            }
            ticksRegistered = needsTicks;
        }
        if (firmwareRequested) {
            RuntimeBridge bridge = RuntimeBridge.INSTANCE;
            bridge.listen(needsFirmware ? () -> {
                if (!displayedFace.equals(bridge.activeFace())) {
                    applyDisplayOptions();
                }
                view.newFrame();
                refreshAmbient();
            } : null);
            bridge.active(interactive);
        }
        refreshAmbient();
    }

    private boolean alwaysOnAllowed() {
        try {
            return Settings.Global.getInt(getContentResolver(), WEAR_ALWAYS_ON, 1) != 0;
        } catch (SecurityException unavailable) {
            return true;
        }
    }

    @Override public AmbientModeSupport.AmbientCallback getAmbientCallback() {
        return new AmbientModeSupport.AmbientCallback() {
            @Override public void onEnterAmbient(Bundle details) {
                displayPolicy.enterAmbient();
                if (view != null) {
                    view.ambientCapabilities(details != null && details.getBoolean(AmbientModeSupport.EXTRA_LOWBIT_AMBIENT),
                            details != null && details.getBoolean(AmbientModeSupport.EXTRA_BURN_IN_PROTECTION));
                }
                syncDisplay();
            }
            @Override public void onExitAmbient() {
                onWakeSignal();
            }
            @Override public void onUpdateAmbient() {
                syncDisplay();
                refreshAmbient();
            }
        };
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean homeIntent = homeApp && Intent.ACTION_MAIN.equals(intent.getAction())
                && !intent.getBooleanExtra("alarm", false)
                && (intent.hasCategory(Intent.CATEGORY_HOME) || intent.hasCategory(Intent.CATEGORY_LAUNCHER));
        pendingHomeBack = homeIntent && touchOnly && activeBeforePause;
        if (homeIntent && canForwardInput() && hasWindowFocus()) {
            pendingHomeBack = false;
            press(touchOnly ? 0 : 2);
        } else {
            setIntent(intent);
            boolean alarm = intent.getBooleanExtra("alarm", false);
            setShowWhenLocked(alarm);
            setTurnScreenOn(alarm);
            if (alarm || Intent.ACTION_MAIN.equals(intent.getAction())) {
                syncDisplay();
            }
        }
    }

    private boolean canForwardInput() {
        return screen == Screen.INTERACTIVE && !guideShowing && RuntimeBridge.INSTANCE.nativeReady();
    }

    private void dispatchPendingShortcut() {
        if (pendingBackShortcut && resumed && hasWindowFocus()) {
            pendingBackShortcut = false;
            if (!performGesture("holdBack")) {
                Toast.makeText(this, "Open a Pebble watchface first", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private boolean performGesture(String action) {
        if ("apps".equals(action)) {
            wearApps.launch(new Intent(this, WearAppsActivity.class));
            return true;
        }
        if (!canForwardInput() || !hasWindowFocus() || permissionInProgress || accessOpening
                || heldKeys != 0 || !RuntimeBridge.INSTANCE.canOpenMenu(false)) {
            return false;
        }
        if ("menu".equals(action)) {
            press(2);
            return true;
        }
        int key = switch (action) {
            case "holdBack" -> 0;
            case "holdUp" -> 1;
            case "holdSelect" -> 2;
            case "holdDown" -> 3;
            default -> -1;
        };
        if (key < 0) {
            return false;
        }
        onUserInteraction();
        shortcutKey = key;
        heldKeys |= 1 << key;
        RuntimeBridge.INSTANCE.key(key, true);
        displayHandler.postDelayed(endShortcut, SHORTCUT_HOLD_MS);
        return true;
    }

    private void releaseShortcut() {
        if (shortcutKey >= 0) {
            displayHandler.removeCallbacks(endShortcut);
            heldKeys &= ~(1 << shortcutKey);
            RuntimeBridge.INSTANCE.key(shortcutKey, false);
            shortcutKey = -1;
            if (resumed && hasWindowFocus()) {
                postPermissionPrompt();
            }
        }
    }

    private void press(int key) {
        if ((heldKeys & (1 << key)) != 0) {
            return;
        }
        onUserInteraction();
        RuntimeBridge.INSTANCE.key(key, true);
        RuntimeBridge.INSTANCE.key(key, false);
    }

    private void releaseKeys() {
        releaseShortcut();
        for (int key = 0; key < 4; key++) {
            if ((heldKeys & (1 << key)) != 0) RuntimeBridge.INSTANCE.key(key, false);
        }
        heldKeys = 0;
        homeKeyDown = KeyEvent.KEYCODE_UNKNOWN;
        homeKeyHeld = false;
    }

    private boolean isTouchHomeKey(int keyCode) {
        return touchOnly && (keyCode == KeyEvent.KEYCODE_STEM_PRIMARY || keyCode == KeyEvent.KEYCODE_HOME);
    }

    private int pebbleKey(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_STEM_1) {
            return 0;
        }
        if (touchOnly) {
            return -1;
        }
        return switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP -> 1;
            case KeyEvent.KEYCODE_DPAD_DOWN -> 3;
            case KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> 2;
            case KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_STEM_PRIMARY -> homeApp ? 2 : -1;
            default -> -1;
        };
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (canForwardInput() && event.getAction() == MotionEvent.ACTION_SCROLL &&
                event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            if (touchOnly) {
                return true;
            }
            float delta = event.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (delta != 0) {
                press(delta > 0 ? 1 : 3);
                return true;
            }
        }
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isTouchHomeKey(keyCode) && canForwardInput()) {
            if (event.getRepeatCount() == 0) {
                homeKeyDown = keyCode;
                homeKeyHeld = false;
            } else if (keyCode == homeKeyDown && event.isLongPress()) {
                homeKeyHeld = true;
            }
            return true;
        }
        int key = pebbleKey(keyCode);
        if (key >= 0 && canForwardInput()) {
            if (event.getRepeatCount() == 0 && (heldKeys & (1 << key)) == 0) {
                if (key == 0 && view != null) {
                    view.cancelFaceHold();
                }
                heldKeys |= 1 << key;
                RuntimeBridge.INSTANCE.key(key, true);
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (isTouchHomeKey(keyCode) && keyCode == homeKeyDown) {
            homeKeyDown = KeyEvent.KEYCODE_UNKNOWN;
            // A held hardware Home may be claimed by the watch for its own shortcut.
            if (!homeKeyHeld && !event.isCanceled() && hasWindowFocus() && canForwardInput()
                    && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                press(0);
            }
            return true;
        }
        int key = pebbleKey(keyCode);
        if (key == shortcutKey && key >= 0) {
            return true;
        }
        if (key >= 0 && (heldKeys & (1 << key)) != 0) {
            heldKeys &= ~(1 << key);
            RuntimeBridge.INSTANCE.key(key, false);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }
}
