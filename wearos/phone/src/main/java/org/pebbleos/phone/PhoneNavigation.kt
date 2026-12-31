package org.pebbleos.phone

/** One trail for the active tab, with an independent scroll position for each tab. */
internal class PhoneNavigation {
    private val trail = mutableListOf<String>()
    private val offsets = mutableMapOf<String, Int>()

    val parent get() = trail.lastOrNull()

    fun saveTrail() = ArrayList(trail)
    fun saveOffsets() = offsets.toMap()

    fun restore(page: String, parents: List<String>?, positions: Map<String, Int>) {
        trail.clear()
        offsets.clear()
        offsets.putAll(positions)
        if (parents != null) {
            trail.addAll(parents)
        } else if (page !in tabs) {
            when (page) {
                "Setup" -> trail.add("Overview")
                "Computer" -> trail.addAll(listOf("Overview", "Setup"))
                "HealthData" -> trail.add("Health")
                "Report" -> trail.addAll(listOf("Settings", "Reports"))
                else -> trail.add("Settings")
            }
        }
    }

    fun move(from: String, to: String, scroll: Int): Int {
        if (to == from) return scroll
        offsets[from] = scroll
        if (to in tabs) {
            trail.clear()
        } else if (to in trail) {
            trail.subList(trail.indexOf(to), trail.size).clear()
        } else {
            trail.add(from)
            return 0
        }
        return offsets[to] ?: 0
    }

    companion object {
        val tabs = setOf("Overview", "Health", "Settings")
        private val pages = tabs + setOf("HealthData", "Setup", "Computer", "Diagnostics", "Backups",
            "Display", "Controls", "Battery", "Recovery", "Reports", "Report", "About", "Update", "Notifications")

        fun destination(page: String?) = when (page) {
            "Shizuku" -> "Setup"
            "Watch" -> "Settings"
            in pages -> requireNotNull(page)
            else -> "Overview"
        }
    }
}
