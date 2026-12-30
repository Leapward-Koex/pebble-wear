package org.pebbleos.wear;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.pebbleos.bridge.ui.Ui;

/** Lists the Wear OS activities the user can launch on this watch. */
public final class WearAppsActivity extends Activity {
    static final int RESULT_HOLD_BACK = RESULT_FIRST_USER;
    private static final Object CONTROLS = new Object();
    private static final String PINNED = "pinned";
    private record App(ComponentName component, CharSequence label, ResolveInfo activity) {
        String id() {
            return component.flattenToString();
        }
    }

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<ComponentName, Bitmap> icons = new LruCache<>(1024 * 1024) {
        @Override protected int sizeOf(ComponentName component, Bitmap icon) {
            return icon.getAllocationByteCount();
        }
    };
    private final Runnable refresh = this::refreshApps;
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            main.removeCallbacks(refresh);
            main.postDelayed(refresh, 200);
        }
    };
    private final Set<String> pinned = new HashSet<>();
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
        pinned.addAll(getPreferences(MODE_PRIVATE).getStringSet(PINNED, Set.of()));
        list = new ListView(this);
        list.setBackgroundColor(Color.BLACK);
        list.setDivider(null);
        list.setClipToPadding(false);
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
        setContentView(list);
        list.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        var filter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        registerReceiver(packages, filter);
        refreshApps();
    }

    @Override protected void onStop() {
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
        icons.evictAll();
        var locale = getResources().getConfiguration().getLocales().get(0);
        loader.execute(() -> {
            var manager = getPackageManager();
            var apps = new ArrayList<App>();
            for (var activity : manager.queryIntentActivities(launcherIntent(), 0)) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                var info = activity.activityInfo;
                if (!info.exported || getPackageName().equals(info.packageName)) {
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
                    catalogue = apps;
                    showApps();
                }
            });
        });
    }

    private void showApps() {
        hint.setText(catalogue.isEmpty() ? getString(R.string.wear_apps_empty) : "Hold to pin or unpin");
        adapter.setNotifyOnChange(false);
        adapter.clear();
        var remaining = new ArrayList<App>();
        for (var app : catalogue) {
            if (pinned.contains(app.id())) {
                adapter.add(app);
            } else {
                remaining.add(app);
            }
        }
        adapter.addAll(remaining);
        adapter.notifyDataSetChanged();
    }

    private void togglePin(App app) {
        boolean pin = pinned.add(app.id());
        if (!pin) {
            pinned.remove(app.id());
        }
        getPreferences(MODE_PRIVATE).edit().putStringSet(PINNED, new HashSet<>(pinned)).apply();
        showApps();
        Toast.makeText(this, (pin ? "Pinned " : "Unpinned ") + app.label(), Toast.LENGTH_SHORT).show();
    }

    private void showControls() {
        controls = new Dialog(this, R.style.PebbleTheme);
        var scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        var body = Ui.column(this);
        body.setPadding(Ui.dp(this, 18), Ui.dp(this, 26), Ui.dp(this, 18), Ui.dp(this, 32));
        var title = Ui.title(this, "Quick controls", 16);
        title.setGravity(Gravity.CENTER);
        Ui.add(body, title);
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
        Ui.add(body, Ui.button(this, "Restart Pebble", false, () -> {
            controls.dismiss();
            WatchAccessActivity.confirmRestart(this);
        }));
        scroll.addView(body);
        controls.setContentView(scroll);
        controls.getWindow().getDecorView().setSystemUiVisibility(5894);
        controls.show();
    }

    private void openApp(App app) {
        try {
            startActivity(launcherIntent().setComponent(app.component())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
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
        private final ImageView icon;
        private final TextView label;
        private final int size = Ui.dp(getContext(), 28);
        private Future<?> loading;
        private App bound;

        private AppRow() {
            super(WearAppsActivity.this);
            setGravity(Gravity.CENTER_VERTICAL);
            int inset = Ui.dp(getContext(), 12);
            setPadding(inset, 0, inset, 0);
            setMinimumHeight(Ui.dp(getContext(), 48));
            icon = new ImageView(getContext());
            addView(icon, new LayoutParams(size, size));
            label = Ui.text(getContext(), "", 15, Ui.TEXT);
            label.setMaxLines(2);
            label.setEllipsize(TextUtils.TruncateAt.END);
            var textLayout = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            textLayout.setMarginStart(inset);
            addView(label, textLayout);
        }

        private void unbind() {
            bound = null;
            if (loading != null) {
                loading.cancel(false);
                loading = null;
            }
        }

        private void bind(App app) {
            unbind();
            bound = app;
            boolean favourite = pinned.contains(app.id());
            label.setText(favourite ? "★ " + app.label() : app.label());
            label.setTextColor(favourite ? Ui.ACCENT : Ui.TEXT);
            Bitmap cached = icons.get(app.component());
            icon.setImageBitmap(cached);
            if (cached != null || loader.isShutdown()) {
                return;
            }
            int request = generation;
            loading = loader.submit(() -> {
                var drawable = app.activity().loadIcon(getPackageManager());
                if (drawable == null) {
                    return;
                }
                var image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                drawable.setBounds(0, 0, size, size);
                drawable.draw(new Canvas(image));
                main.post(() -> {
                    if (request == generation) {
                        icons.put(app.component(), image);
                        if (bound == app) {
                            icon.setImageBitmap(image);
                        }
                    }
                });
            });
        }
    }
}
