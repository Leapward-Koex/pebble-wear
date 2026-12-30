package org.pebbleos.wear;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class WatchAccessTest {
    // Read existing grants. Never toggle permissions or restart the user's running watch.
    @Test public void resumeShowsAccessAndCancellingRecoveryKeepsPebbleOpen() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var intent = new Intent(context, WatchAccessActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try (ActivityScenario<WatchAccessActivity> scenario = ActivityScenario.launch(intent)) {
            scenario.onActivity(activity -> {
                var body = activity.findViewById(android.R.id.content);
                assertNotNull(label(body, "Watch access"));
                assertNotNull(label(body, "Gesture guide"));
                var steps = label(body, "Steps");
                assertNotNull(steps);
                assertEquals(granted(activity, Manifest.permission.ACTIVITY_RECOGNITION),
                        label((View) steps.getParent(), "Allowed") != null);

                String heart = Build.VERSION.SDK_INT >= 36
                        ? "android.permission.health.READ_HEART_RATE" : Manifest.permission.BODY_SENSORS;
                String background = Build.VERSION.SDK_INT >= 36
                        ? "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" : "android.permission.BODY_SENSORS_BACKGROUND";
                var rate = label(body, "Heart rate");
                assertNotNull(rate);
                assertEquals(granted(activity, heart) && (Build.VERSION.SDK_INT < 33 || granted(activity, background)),
                        label((View) rate.getParent(), "Allowed") != null);
                activity.getIntent().putExtra(WatchAccessActivity.RECOVERY, true);
            });
            scenario.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED);
            scenario.onActivity(activity -> {
                var body = activity.findViewById(android.R.id.content);
                assertNotNull(label(body, "Recovery"));
                assertTrue(label(body, "Safe restart").performClick());
                var dialog = WindowInspector.getGlobalWindowViews().stream()
                        .filter(root -> label(root, "Safe restart?") != null).findFirst().orElseThrow();
                assertTrue(label(dialog, "Cancel").performClick());
            });
            scenario.onActivity(activity -> {
                assertFalse(activity.isFinishing());
                assertTrue(WindowInspector.getGlobalWindowViews().stream()
                        .noneMatch(root -> label(root, "Safe restart?") != null));
            });
        }
    }

    private static boolean granted(WatchAccessActivity activity, String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static TextView label(View root, String name) {
        var matches = new ArrayList<View>();
        root.findViewsWithText(matches, name, View.FIND_VIEWS_WITH_TEXT);
        for (View view : matches) {
            if (view instanceof TextView label && name.contentEquals(label.getText())) return label;
        }
        return null;
    }
}
