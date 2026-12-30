package org.pebbleos.wear;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.gms.wearable.DataMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.pebbleos.bridge.WatchOptions;
import static org.junit.Assert.*;
import static org.pebbleos.bridge.AlertOptions.*;

@RunWith(AndroidJUnit4.class)
public final class AlertPreferencesTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final String file = "alert-test-" + System.nanoTime();
    private final SharedPreferences prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE);

    @After public void cleanUp() {
        context.deleteSharedPreferences(file);
    }

    private DataMap change(String key, Object value) {
        var command = new DataMap();
        command.putString(WatchOptions.COMMAND, key);
        if (value instanceof Boolean flag) command.putBoolean(key, flag);
        if (value instanceof Integer number) command.putInt(key, number);
        if (value instanceof String text) command.putString(key, text);
        if (value instanceof List<?> items) {
            var apps = new ArrayList<String>();
            for (Object item : items) apps.add((String) item);
            command.putStringArrayList(key, apps);
        }
        AlertPreferences.apply(prefs, DataMap.fromByteArray(command.toByteArray()));
        return reply();
    }

    private DataMap reply() {
        var reply = new DataMap();
        AlertPreferences.reply(prefs, reply);
        return DataMap.fromByteArray(reply.toByteArray());
    }

    @Test public void existingWatchesGetDefaultsAndQueuedEditsPreserveOtherValues() {
        prefs.edit().putBoolean(WatchOptions.TOUCH_ONLY, true).apply();
        assertEquals(new Settings(PEBBLE, PEBBLE, true, true, true, Set.of()), AlertPreferences.read(prefs));
        var defaults = reply();
        assertFalse(defaults.containsKey(RECENT));
        assertTrue(defaults.getStringArrayList(WEAR_APPS).isEmpty());
        change(MODE, WEAR);
        change(VIBRATION, OFF);
        change(RAISE, false);
        change(DND, false);
        change(DISMISS, false);
        change(MODE, HYBRID);
        var saved = change(WEAR_APPS, List.of("Timer", "Chat"));
        assertEquals(List.of("Chat", "Timer"), saved.getStringArrayList(WEAR_APPS));
        assertEquals(HYBRID, saved.getString(MODE));
        assertEquals(OFF, saved.getString(VIBRATION));
        assertFalse(saved.getBoolean(RAISE, true));
        assertFalse(saved.getBoolean(DND, true));
        assertFalse(saved.getBoolean(DISMISS, true));
        assertEquals(new Settings(HYBRID, OFF, false, false, false, Set.of("Timer", "Chat")),
                AlertPreferences.read(prefs));
        change(WEAR_APPS, List.of());
        assertTrue(AlertPreferences.read(prefs).wearApps().isEmpty());
        assertTrue(prefs.getBoolean(WatchOptions.TOUCH_ONLY, false));
    }

    @Test public void malformedCommandsNeverWritePreferences() {
        change(WEAR_APPS, List.of("Timer"));
        var initial = prefs.getAll();
        assertThrows(IllegalArgumentException.class, () -> change(MODE, false));
        assertThrows(IllegalArgumentException.class, () -> change(MODE, OFF));
        assertThrows(IllegalArgumentException.class, () -> change(VIBRATION, HYBRID));
        assertThrows(IllegalArgumentException.class, () -> change(DND, 0));
        assertThrows(IllegalArgumentException.class, () -> change(RAISE, "true"));
        assertThrows(IllegalArgumentException.class, () -> change(DISMISS, null));
        assertThrows(IllegalArgumentException.class, () -> change(RECENT, List.of("Mail")));
        assertThrows(IllegalArgumentException.class, () -> change(WEAR_APPS, "Chat"));
        assertThrows(IllegalArgumentException.class, () -> change(WEAR_APPS, List.of("Mail", "Mail")));
        assertThrows(IllegalArgumentException.class, () -> change(WEAR_APPS, List.of("Mail", " bad")));
        var tooMany = new ArrayList<String>();
        for (int i = 0; i <= MAX_APPS; i++) tooMany.add("App " + i);
        assertThrows(IllegalArgumentException.class, () -> change(WEAR_APPS, tooMany));
        assertEquals(initial, prefs.getAll());
    }
}
