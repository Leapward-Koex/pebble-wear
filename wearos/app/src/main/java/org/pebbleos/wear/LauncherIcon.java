package org.pebbleos.wear;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.util.LruCache;
import android.widget.ImageView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

final class LauncherIcon extends ImageView {
    private record Key(String component, String source, int resource, int size, int density, int mode) {}

    private static final LruCache<Key, Bitmap> CACHE = new LruCache<>(2 * 1024 * 1024) {
        @Override protected int sizeOf(Key key, Bitmap icon) {
            return icon.getAllocationByteCount();
        }
    };

    private Key bound;
    private Future<?> loading;

    LauncherIcon(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static void invalidatePackage(String packageName) {
        if (packageName != null) {
            String prefix = packageName + "/";
            for (var key : CACHE.snapshot().keySet()) {
                if (key.component().startsWith(prefix)) {
                    CACHE.remove(key);
                }
            }
        }
    }

    void unbind() {
        bound = null;
        if (loading != null) {
            loading.cancel(false);
            loading = null;
        }
    }

    void bind(WearAppsActivity.App app, int size, ExecutorService loader, Handler main) {
        unbind();
        if (app == WearAppsActivity.QUICK_CONTROLS) {
            setImageResource(R.drawable.ic_grid_controls);
            return;
        }
        var configuration = getResources().getConfiguration();
        var info = app.activity();
        var key = new Key(app.id(), info.activityInfo.applicationInfo.sourceDir,
                info.getIconResource(), size, configuration.densityDpi, configuration.uiMode);
        bound = key;
        Bitmap cached = CACHE.get(key);
        setImageBitmap(cached);
        if (cached != null || loader.isShutdown()) {
            return;
        }
        PackageManager manager = getContext().getPackageManager();
        loading = loader.submit(() -> {
            Bitmap image = CACHE.get(key);
            if (image == null) {
                image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                var canvas = new Canvas(image);
                try {
                    var icon = info.loadIcon(manager).mutate();
                    icon.setBounds(0, 0, size, size);
                    icon.draw(canvas);
                } catch (RuntimeException unavailable) {
                    var fallback = manager.getDefaultActivityIcon();
                    fallback.setBounds(0, 0, size, size);
                    fallback.draw(canvas);
                }
            }
            Bitmap loaded = image;
            main.post(() -> {
                if (key == bound && !loader.isShutdown()) {
                    CACHE.put(key, loaded);
                    setImageBitmap(loaded);
                }
            });
        });
    }
}
