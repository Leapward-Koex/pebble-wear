package org.pebbleos.wear;

import android.Manifest;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class WatchGuideTest {
    @Test public void moreExplainsControlsAndDoneClosesGuideOnce() {
        var completions = new AtomicInteger();
        try (var scenario = ActivityScenario.launch(WatchAccessActivity.class)) {
            scenario.onActivity(owner -> {
                Dialog dialog = WatchGuide.create(owner, completions::incrementAndGet);
                dialog.show();
                try {
                    assertNotNull(label(dialog, "Pebble menu"));
                    assertTrue(label(dialog, "More").performClick());
                    assertEquals(0, completions.get());
                    assertNotNull(label(dialog, "Gesture guide"));
                    assertTrue(label(dialog, "Done").performClick());
                    assertFalse(dialog.isShowing());
                    assertEquals(1, completions.get());
                } finally {
                    dialog.dismiss();
                }
            });
        }
    }

    @Test public void accessNeedsExplicitConsentAndCanBeDeferred() {
        try (var scenario = ActivityScenario.launch(WatchAccessActivity.class)) {
            scenario.onActivity(owner -> {
                for (String purpose : new String[]{WatchPermissions.ACTIVITY, WatchPermissions.ALARMS,
                        WatchPermissions.NOTIFICATIONS, WatchPermissions.MICROPHONE}) {
                    var requests = new AtomicInteger();
                    var dialog = WatchPrompts.create(owner, purpose, requests::incrementAndGet);
                    dialog.show();
                    try {
                        assertTrue(label(dialog, "Not now").performClick());
                        assertEquals(0, requests.get());
                        assertFalse(dialog.isShowing());
                        dialog.show();
                        String action = WatchPermissions.ALARMS.equals(purpose) ? "Open settings" : "Continue";
                        assertTrue(label(dialog, action).performClick());
                        assertEquals(1, requests.get());
                        assertFalse(dialog.isShowing());
                    } finally {
                        dialog.dismiss();
                    }
                }
            });
        }
    }

    @Test public void manualPermissionResponseAndGuideDismissalSurviveReopening() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String file = "watch-guide-test";
        var context = new ContextWrapper(app) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return app.getSharedPreferences(file, mode);
            }
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_DENIED;
            }
        };
        try {
            context.getSharedPreferences(file, 0).edit().clear().apply();
            assertTrue(WatchGuide.needed(context));
            WatchGuide.complete(context);
            assertFalse(WatchGuide.needed(context));

            WatchPermissions.queue(context, WatchPermissions.ACTIVITY);
            String activity = Manifest.permission.ACTIVITY_RECOGNITION;
            WatchPermissions.recordResult(context, new String[]{activity}, new int[]{PackageManager.PERMISSION_DENIED});
            WatchPermissions.queue(context, WatchPermissions.ACTIVITY);
            assertTrue(WatchPermissions.denied(context, activity));
            assertNull(WatchPermissions.take(context));
            WatchPermissions.queue(context, WatchPermissions.REVIEW);
            assertEquals(WatchPermissions.REVIEW, WatchPermissions.take(context));
        } finally {
            app.deleteSharedPreferences(file);
        }
    }

    private static TextView label(Dialog dialog, String text) {
        var matches = new ArrayList<View>();
        dialog.getWindow().getDecorView().findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT);
        for (View view : matches) {
            if (view instanceof TextView label && text.contentEquals(label.getText())) return label;
        }
        throw new AssertionError("Missing " + text);
    }
}
