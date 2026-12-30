package org.pebbleos.wear;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

final class SamsungRecents {
    private static final String PACKAGE = "com.samsung.android.apps.wearable.recent";

    private SamsungRecents() {}

    static boolean isRecents(ComponentName component) {
        return component != null && PACKAGE.equals(component.getPackageName());
    }

    static Intent resolve(Context context) {
        try {
            Intent launcher = resolve(context, Intent.CATEGORY_LAUNCHER);
            return launcher != null ? launcher : resolve(context, Intent.CATEGORY_INFO);
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private static Intent resolve(Context context, String category) {
        Intent request = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(PACKAGE);
        var manager = context.getPackageManager();
        for (var candidate : manager.queryIntentActivities(request, PackageManager.MATCH_SYSTEM_ONLY)) {
            var activity = candidate.activityInfo;
            if (activity == null || !PACKAGE.equals(activity.packageName) || !activity.exported
                    || !activity.enabled || activity.applicationInfo == null || !activity.applicationInfo.enabled
                    || (activity.applicationInfo.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) {
                continue;
            }
            if (activity.permission != null
                    && context.checkSelfPermission(activity.permission) != PackageManager.PERMISSION_GRANTED) {
                continue;
            }
            return request.setClassName(activity.packageName, activity.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        }
        return null;
    }

    static boolean launch(Context context) {
        Intent intent = resolve(context);
        if (intent == null) {
            return false;
        }
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }
}
