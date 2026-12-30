package org.pebbleos.wear;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class LauncherOrder {
    static final int FEATURED_COUNT = 6;
    private static final int LAUNCH_WEIGHT = 1000;

    private LauncherOrder() {}

    static List<String> pins(List<String> catalogue, Set<String> pinned, List<String> savedOrder) {
        var result = new LinkedHashSet<String>();
        var installed = new java.util.HashSet<>(catalogue);
        for (String name : savedOrder) {
            if (pinned.contains(name) && installed.contains(name)) {
                result.add(name);
            }
        }
        // Older versions stored an unordered set and displayed pins alphabetically.
        for (String name : catalogue) {
            if (pinned.contains(name)) {
                result.add(name);
            }
        }
        return new ArrayList<>(result);
    }

    static List<String> featured(List<String> catalogue, List<String> pins, Map<String, Integer> scores) {
        var result = new LinkedHashSet<>(pins);
        if (result.size() >= FEATURED_COUNT) {
            return new ArrayList<>(result);
        }
        var candidates = new ArrayList<String>();
        for (String component : catalogue) {
            if (!result.contains(component) && scores.getOrDefault(component, 0) > 0) {
                candidates.add(component);
            }
        }
        candidates.sort(Comparator.<String>comparingInt(scores::get).reversed());
        for (String component : candidates) {
            result.add(component);
            if (result.size() == FEATURED_COUNT) {
                break;
            }
        }
        return new ArrayList<>(result);
    }

    static Map<String, Integer> launched(List<String> catalogue, Map<String, Integer> scores, String launched) {
        var updated = new HashMap<String, Integer>();
        for (String component : catalogue) {
            // A launch loses half its weight after roughly 17 more launches. No timers or usage log.
            int weight = Math.round(Math.max(0, scores.getOrDefault(component, 0)) * 0.96f);
            if (component.equals(launched)) {
                weight += LAUNCH_WEIGHT;
            }
            if (weight >= LAUNCH_WEIGHT / 20) {
                updated.put(component, weight);
            }
        }
        return updated;
    }
}
