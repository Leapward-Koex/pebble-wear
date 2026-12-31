package org.pebbleos.wear;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.pebbleos.bridge.WatchOptions;
import org.pebbleos.bridge.ui.Ui;

/** Lists the Wear OS activities the user can launch on this watch. */
public final class WearAppsActivity extends Activity {
    static final int RESULT_HOLD_BACK = RESULT_FIRST_USER;

    record App(ComponentName component, CharSequence label, ResolveInfo activity) {
        String id() {
            return component.flattenToString();
        }
    }

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences options;
    private LauncherPreferences preferences;
    private LauncherGrid grid;
    private boolean recents;
    private boolean recentsUnavailable;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsChanged = (storage, key) -> {
        if (key == null || WatchOptions.LAUNCHER_LAYOUT.equals(key) || WatchOptions.FREQUENT_APPS.equals(key)) {
            applyLayout();
            showApps();
        }
    };
    private final Runnable refresh = this::refreshApps;
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent.getData() != null) {
                LauncherIcon.invalidatePackage(intent.getData().getSchemeSpecificPart());
            }
            main.removeCallbacks(refresh);
            main.postDelayed(refresh, 200);
        }
    };
    private List<App> catalogue = List.of();
    private ListView list;
    private Header listHeader;
    private TextView gridTip;
    private ArrayAdapter<App> adapter;
    private int generation;
    private Dialog controls;

    private static Intent launcherIntent() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(5894);
        options = getSharedPreferences(RuntimeService.PREFS, MODE_PRIVATE);
        preferences = new LauncherPreferences(getPreferences(MODE_PRIVATE));
        applyLayout();
    }

    private void applyLayout() {
        boolean useGrid = WatchOptions.LAUNCHER_GRID.equals(options.getString(
                WatchOptions.LAUNCHER_LAYOUT, WatchOptions.DEFAULT_LAUNCHER_LAYOUT));
        if (list != null && useGrid == (grid != null)) {
            return;
        }
        list = new ListView(this);
        list.setBackgroundColor(getColor(R.color.pebble_dark_background));
        list.setDivider(null);
        list.setItemsCanFocus(true);
        list.setClipToPadding(false);
        if (useGrid) {
            grid = new LauncherGrid(this, list);
            gridTip = hint();
            gridTip.setText(R.string.launcher_pin_hint);
            gridTip.setVisibility(View.GONE);
            list.addFooterView(gridTip, null, false);
            list.setAdapter(grid);
        } else {
            grid = null;
            createList();
        }
        setContentView(list);
        list.requestFocus();
    }

    private TextView hint() {
        var hint = Ui.text(this, "", 12, getColor(R.color.pebble_dark_muted));
        hint.setGravity(Gravity.CENTER);
        int inset = Ui.dp(this, 6);
        hint.setPadding(inset, inset, inset, inset);
        return hint;
    }

    // Keep both actions in the same place even when the watch exposes Samsung Recents.
    final class Header extends LinearLayout {
        private final ImageButton recent;
        private final TextView status = hint();
        private final boolean labelled;

        Header(boolean labelled) {
            super(WearAppsActivity.this);
            this.labelled = labelled;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            if (labelled) {
                var title = Ui.title(getContext(), getString(R.string.wear_apps), 16, getColor(R.color.pebble_dark_ink));
                title.setGravity(Gravity.CENTER);
                title.setAccessibilityHeading(true);
                int margin = Ui.dp(getContext(), 15);
                title.setPadding(margin, 0, margin, Ui.dp(getContext(), 4));
                addView(title);
            } else {
                setPadding(0, Ui.dp(getContext(), 4), 0, 0);
            }
            var buttons = new LinearLayout(getContext());
            buttons.setGravity(Gravity.CENTER);
            addView(buttons);
            int size = Ui.dp(getContext(), 48);
            buttons.addView(shortcut(R.drawable.ic_grid_controls, getString(R.string.launcher_controls), getColor(R.color.pebble_dark_selected),
                    WearAppsActivity.this::showControls), size, size);
            recent = shortcut(R.drawable.ic_grid_recents, getString(R.string.launcher_recents), getColor(R.color.pebble_dark_surface),
                    WearAppsActivity.this::openRecents);
            recent.setOnLongClickListener(v -> {
                showControls();
                return true;
            });
            labelHold(recent, getString(R.string.launcher_controls));
            buttons.addView(recent, size, size);
            addView(status);
            bind(false, getString(R.string.launcher_loading));
        }

        private ImageButton shortcut(int icon, String label, int color, Runnable action) {
            var button = new ImageButton(getContext());
            button.setImageResource(icon);
            button.setContentDescription(label);
            button.setScaleType(ImageView.ScaleType.FIT_CENTER);
            button.setBackground(new InsetDrawable(new RippleDrawable(getColorStateList(R.color.pebble_dark_ripple),
                    Ui.shape(color, 24, getContext()), null), Ui.dp(getContext(), 5)));
            int inset = Ui.dp(getContext(), 13);
            button.setPadding(inset, inset, inset, inset);
            button.setOnClickListener(v -> action.run());
            return button;
        }

        void bind(boolean hasRecents, String message) {
            recent.setVisibility(hasRecents ? VISIBLE : GONE);
            if (message == null && labelled) message = getString(R.string.launcher_pin_hint);
            status.setText(message);
            status.setVisibility(message == null ? GONE : VISIBLE);
        }
    }

    static void labelHold(View view, String label) {
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK, label));
            }
        });
    }

    private void createList() {
        list.setPadding(Ui.dp(this, 15), Ui.dp(this, 23), Ui.dp(this, 15), Ui.dp(this, 32));
        listHeader = new Header(true);
        list.addHeaderView(listHeader, null, false);
        adapter = new ArrayAdapter<>(this, 0, new ArrayList<>()) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                var row = convertView instanceof AppRow recycled ? recycled : new AppRow();
                row.bind(getItem(position));
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setRecyclerListener(row -> {
            if (row instanceof AppRow appRow) {
                appRow.unbind();
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        options.registerOnSharedPreferenceChangeListener(settingsChanged);
        applyLayout();
        var filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        registerReceiver(packages, filter);
        refreshApps();
    }

    @Override protected void onStop() {
        options.unregisterOnSharedPreferenceChangeListener(settingsChanged);
        unregisterReceiver(packages);
        main.removeCallbacks(refresh);
        generation++;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (controls != null) {
            controls.dismiss();
        }
        loader.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void refreshApps() {
        int request = ++generation;
        var locale = getResources().getConfiguration().getLocales().get(0);
        loader.execute(() -> {
            var manager = getPackageManager();
            boolean nativeRecents = SamsungRecents.resolve(this) != null;
            var apps = new ArrayList<App>();
            for (var activity : manager.queryIntentActivities(launcherIntent(), 0)) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                var info = activity.activityInfo;
                if (info == null || !info.exported || !info.enabled || info.applicationInfo == null
                        || !info.applicationInfo.enabled || getPackageName().equals(info.packageName)) {
                    continue;
                }
                if (info.permission != null && checkSelfPermission(info.permission) != PackageManager.PERMISSION_GRANTED) {
                    continue;
                }
                apps.add(new App(new ComponentName(info.packageName, info.name), activity.loadLabel(manager), activity));
            }
            var collator = Collator.getInstance(locale);
            apps.sort((first, second) -> collator.compare(first.label().toString(), second.label().toString()));
            main.post(() -> {
                if (request == generation) {
                    recents = nativeRecents && !recentsUnavailable;
                    catalogue = apps;
                    showApps();
                }
            });
        });
    }

    private boolean suggestionsEnabled() {
        return grid != null && options.getBoolean(WatchOptions.FREQUENT_APPS, WatchOptions.DEFAULT_FREQUENT_APPS);
    }

    private void showApps() {
        var installed = new LinkedHashMap<String, App>();
        for (App app : catalogue) {
            if ((!recents && !recentsUnavailable) || !SamsungRecents.isRecents(app.component())) {
                installed.putIfAbsent(app.id(), app);
            }
        }
        preferences.installed(new ArrayList<>(installed.keySet()));
        var featured = new ArrayList<App>();
        for (String id : preferences.featured(suggestionsEnabled())) {
            featured.add(installed.get(id));
        }
        if (grid != null) {
            gridTip.setVisibility(installed.isEmpty() ? View.GONE : View.VISIBLE);
            grid.submit(featured, new ArrayList<>(installed.values()), recents);
            return;
        }
        listHeader.bind(recents, installed.isEmpty() ? getString(R.string.wear_apps_empty) : null);
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(featured);
        for (App app : installed.values()) {
            if (!pinned(app)) {
                adapter.add(app);
            }
        }
        adapter.notifyDataSetChanged();
    }

    boolean pinned(App app) {
        return preferences.pinned(app.id());
    }

    void togglePin(App app) {
        boolean pin = preferences.togglePin(app.id());
        showApps();
        Toast.makeText(this, (pin ? "Pinned " : "Unpinned ") + app.label(), Toast.LENGTH_SHORT).show();
    }

    void loadIcon(LauncherIcon icon, App app, int size) {
        icon.bind(app, size, loader, main);
    }

    void openRecents() {
        if (SamsungRecents.launch(this)) {
            finish();
        } else {
            recentsUnavailable = true;
            recents = false;
            Toast.makeText(this, "Recent apps unavailable on this watch", Toast.LENGTH_SHORT).show();
            showApps();
        }
    }

    void showControls() {
        if (controls != null && controls.isShowing()) return;
        var page = new WatchPage(this);
        page.title(getString(R.string.launcher_controls));
        page.row(R.drawable.watch_back, "Back shortcut", "Quiet Time by default", () -> {
            if (!RuntimeBridge.INSTANCE.canOpenMenu(false)) {
                Toast.makeText(this, "Open a Pebble watchface first", Toast.LENGTH_SHORT).show();
                return;
            }
            setResult(RESULT_HOLD_BACK);
            controls.dismiss();
            finish();
        });
        page.row(R.drawable.watch_settings, "Watch access", "Permissions", () ->
                startActivity(new Intent(this, WatchAccessActivity.class)));
        page.row(R.drawable.watch_help, "Gesture guide", "How to use Pebble", () -> WatchGuide.show(this));
        int update = WatchUpdates.stagedVersion(this);
        if (update > 0) {
            page.row(R.drawable.watch_update, "Watch update", "Build " + update + " ready", () -> {
                controls.dismiss();
                startActivity(new Intent(this, WatchUpdateActivity.class));
            });
        }
        if (preferences.hasSuggestions()) {
            page.row(R.drawable.watch_apps, "Reset suggestions", "Keeps pinned apps", () -> {
                preferences.clearSuggestions();
                controls.dismiss();
                showApps();
                Toast.makeText(this, "Suggestions reset. Pins kept.", Toast.LENGTH_SHORT).show();
            });
        }
        page.row(R.drawable.watch_restart, "Restart Pebble", "Start from home", () ->
                WatchAccessActivity.confirmRestart(this));
        controls = page.dialog(this);
        controls.show();
    }

    void openApp(App app) {
        try {
            startActivity(launcherIntent().setComponent(app.component())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            if (suggestionsEnabled()) {
                preferences.launched(app.id());
            }
            finish();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(this, R.string.wear_app_unavailable, Toast.LENGTH_SHORT).show();
            refreshApps();
        }
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            int pixels = Math.round(-event.getAxisValue(MotionEvent.AXIS_SCROLL)
                    * android.view.ViewConfiguration.get(this).getScaledVerticalScrollFactor());
            list.scrollListBy(pixels);
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    private final class AppRow extends LinearLayout {
        private final LauncherIcon icon;
        private final ImageView badge;
        private final TextView label;
        private final int size = Ui.dp(getContext(), 30);

        private AppRow() {
            super(WearAppsActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            int inset = Ui.dp(getContext(), 10);
            int gap = Ui.dp(getContext(), 2);
            setMinimumHeight(Ui.dp(getContext(), 52));
            setBackground(new InsetDrawable(new RippleDrawable(getColorStateList(R.color.pebble_dark_ripple),
                    Ui.shape(getColor(R.color.pebble_dark_surface), 25, getContext()), null), 0, gap, 0, gap));
            setPadding(inset, inset, inset, inset);
            setFocusable(true);
            var holder = new FrameLayout(getContext());
            icon = new LauncherIcon(getContext());
            holder.addView(icon, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
            badge = new ImageView(getContext());
            badge.setImageResource(R.drawable.ic_grid_pin);
            badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int mark = Ui.dp(getContext(), 14);
            holder.addView(badge, new FrameLayout.LayoutParams(mark, mark, Gravity.BOTTOM | Gravity.END));
            addView(holder, new LayoutParams(size + gap, size + gap));
            label = Ui.text(getContext(), "", 14, getColor(R.color.pebble_dark_ink));
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            var textLayout = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            textLayout.setMarginStart(Ui.dp(getContext(), 7));
            addView(label, textLayout);
        }

        private void unbind() {
            icon.unbind();
        }

        private void bind(App app) {
            boolean favourite = pinned(app);
            badge.setVisibility(favourite ? VISIBLE : GONE);
            label.setText(app.label());
            label.setTextColor(favourite ? getColor(R.color.pebble_dark_primary) : getColor(R.color.pebble_dark_ink));
            setContentDescription(app.label());
            setStateDescription(favourite ? "Pinned" : null);
            setOnClickListener(v -> openApp(app));
            setOnLongClickListener(v -> {
                togglePin(app);
                return true;
            });
            labelHold(this, favourite ? "Unpin" : "Pin");
            loadIcon(icon, app, size);
        }
    }
}
