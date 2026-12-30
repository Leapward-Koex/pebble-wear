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
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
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
    private static final Object CONTROLS = new Object();
    static final App QUICK_CONTROLS = new App(null, "Quick controls", null);

    record App(ComponentName component, CharSequence label, ResolveInfo activity) {
        String id() {
            return component == null ? "controls" : component.flattenToString();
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
    private TextView hint;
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
        list.setBackgroundColor(Color.BLACK);
        list.setDivider(null);
        list.setClipToPadding(false);
        if (useGrid) {
            grid = new LauncherGrid(this, list);
            list.setAdapter(grid);
        } else {
            grid = null;
            createList();
        }
        setContentView(list);
        list.requestFocus();
    }

    private void createList() {
        list.setPadding(Ui.dp(this, 24), Ui.dp(this, 16), Ui.dp(this, 24), Ui.dp(this, 30));
        var title = Ui.title(this, getString(R.string.wear_apps), 18);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 8));
        list.addHeaderView(title, null, false);
        var shortcuts = Ui.text(this, "Quick controls", 14, Ui.ACCENT);
        shortcuts.setGravity(Gravity.CENTER);
        shortcuts.setMinHeight(Ui.dp(this, 48));
        shortcuts.setBackground(Ui.shape(Ui.SURFACE, 24, this));
        list.addHeaderView(shortcuts, CONTROLS, true);
        hint = Ui.text(this, "Loading apps…", 12, Ui.MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4));
        list.addHeaderView(hint, null, false);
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
        list.setOnItemClickListener((parent, row, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (item == CONTROLS) {
                showControls();
            } else if (item instanceof App app) {
                openApp(app);
            }
        });
        list.setOnItemLongClickListener((parent, row, position, id) -> {
            if (parent.getItemAtPosition(position) instanceof App app) {
                togglePin(app);
                return true;
            }
            return false;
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
            if (grid == null || (!recents && !recentsUnavailable) || !SamsungRecents.isRecents(app.component())) {
                installed.putIfAbsent(app.id(), app);
            }
        }
        preferences.installed(new ArrayList<>(installed.keySet()));
        var featured = new ArrayList<App>();
        for (String id : preferences.featured(suggestionsEnabled())) {
            featured.add(installed.get(id));
        }
        if (grid != null) {
            grid.submit(featured, new ArrayList<>(installed.values()), recents);
            return;
        }
        hint.setText(catalogue.isEmpty() ? getString(R.string.wear_apps_empty) : "Hold to pin or unpin");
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
        controls = new Dialog(this, R.style.PebbleTheme);
        var scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        var body = Ui.column(this);
        body.setPadding(Ui.dp(this, 18), Ui.dp(this, 26), Ui.dp(this, 18), Ui.dp(this, 32));
        var title = Ui.title(this, "Quick controls", 16);
        title.setGravity(Gravity.CENTER);
        Ui.add(body, title);
        if (!recents && "samsung".equalsIgnoreCase(android.os.Build.MANUFACTURER)) {
            var notice = Ui.text(this, "Samsung Recent apps is unavailable on this watch.", 12, Ui.MUTED);
            notice.setGravity(Gravity.CENTER);
            Ui.add(body, notice);
        }
        Ui.add(body, Ui.button(this, "Hold Back", true, () -> {
            if (!RuntimeBridge.INSTANCE.canOpenMenu(false)) {
                Toast.makeText(this, "Open a Pebble watchface first", Toast.LENGTH_SHORT).show();
                return;
            }
            setResult(RESULT_HOLD_BACK);
            controls.dismiss();
            finish();
        }));
        var explanation = Ui.text(this, "Runs your Pebble Back shortcut (Quiet Time by default).", 12, Ui.MUTED);
        explanation.setGravity(Gravity.CENTER);
        Ui.add(body, explanation);
        if (preferences.hasSuggestions()) {
            Ui.add(body, Ui.button(this, "Reset suggestions", false, () -> {
                preferences.clearSuggestions();
                controls.dismiss();
                showApps();
                Toast.makeText(this, "Suggestions reset. Pins kept.", Toast.LENGTH_SHORT).show();
            }));
        }
        Ui.add(body, Ui.button(this, "Restart Pebble", false, () -> {
            controls.dismiss();
            WatchAccessActivity.confirmRestart(this);
        }));
        scroll.addView(body);
        controls.setContentView(scroll);
        controls.getWindow().getDecorView().setSystemUiVisibility(5894);
        controls.show();
    }

    void openApp(App app) {
        if (app == QUICK_CONTROLS) {
            showControls();
            return;
        }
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
        private final TextView label;
        private final int size = Ui.dp(getContext(), 28);

        private AppRow() {
            super(WearAppsActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            int inset = Ui.dp(getContext(), 12);
            setPadding(inset, 0, inset, 0);
            setMinimumHeight(Ui.dp(getContext(), 48));
            icon = new LauncherIcon(getContext());
            addView(icon, new LayoutParams(size, size));
            label = Ui.text(getContext(), "", 15, Ui.TEXT);
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            var textLayout = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            textLayout.setMarginStart(inset);
            addView(label, textLayout);
        }

        private void unbind() {
            icon.unbind();
        }

        private void bind(App app) {
            boolean favourite = pinned(app);
            label.setText(favourite ? "★ " + app.label() : app.label());
            label.setTextColor(favourite ? Ui.ACCENT : Ui.TEXT);
            loadIcon(icon, app, size);
        }
    }
}
