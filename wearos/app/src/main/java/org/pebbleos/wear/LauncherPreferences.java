package org.pebbleos.wear;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LauncherPreferences {
    private static final String PINNED = "pinned";
    private static final String ORDER = "pinOrder";
    private static final String SCORE = "launchScore.";
    private final SharedPreferences storage;
    private final Set<String> pinned;
    private final List<String> order;
    private List<String> catalogue = List.of();
    private Map<String, Integer> scores = new HashMap<>();

    LauncherPreferences(SharedPreferences storage) {
        this.storage = storage;
        pinned = new HashSet<>(storage.getStringSet(PINNED, Set.of()));
        order = new ArrayList<>(Arrays.asList(storage.getString(ORDER, "").split("\n")));
        order.removeIf(String::isEmpty);
        storage.getAll().forEach((key, value) -> {
            if (key.startsWith(SCORE) && value instanceof Integer score) {
                scores.put(key.substring(SCORE.length()), score);
            }
        });
    }

    void installed(List<String> components) {
        catalogue = components;
        for (String component : LauncherOrder.pins(catalogue, pinned, order)) {
            if (!order.contains(component)) {
                order.add(component);
            }
        }
    }

    boolean pinned(String component) {
        return pinned.contains(component);
    }

    boolean togglePin(String component) {
        boolean pin = pinned.add(component);
        if (pin) {
            order.add(component);
        } else {
            pinned.remove(component);
            order.remove(component);
        }
        storage.edit().putStringSet(PINNED, new HashSet<>(pinned))
                .putString(ORDER, String.join("\n", order)).apply();
        return pin;
    }

    List<String> featured(boolean suggestions) {
        return LauncherOrder.featured(catalogue, LauncherOrder.pins(catalogue, pinned, order),
                suggestions ? scores : Map.of());
    }

    void launched(String component) {
        var updated = LauncherOrder.launched(catalogue, scores, component);
        var editor = storage.edit();
        for (String previous : scores.keySet()) {
            if (!updated.containsKey(previous)) {
                editor.remove(SCORE + previous);
            }
        }
        updated.forEach((name, score) -> editor.putInt(SCORE + name, score));
        editor.apply();
        scores = updated;
    }

    boolean hasSuggestions() {
        return !scores.isEmpty();
    }

    void clearSuggestions() {
        var editor = storage.edit();
        for (String name : scores.keySet()) {
            editor.remove(SCORE + name);
        }
        editor.apply();
        scores.clear();
    }
}
