package org.pebbleos.phone

import org.pebbleos.bridge.AlertOptions

internal data class GalaxyApp(val pkg: String, val label: String) {
    // Only compare to a fresh launcher query. Never use a stored label to operate a switch.
    val identity get() = "$pkg/$label"
    fun ledgerKey(node: String) = "$node/$pkg"
}

internal fun reusableApps(approved: Set<String>, available: List<GalaxyApp>, exceptions: List<String>): List<GalaxyApp> {
    if (approved.size !in 1..GalaxyRun.LIMIT) return emptyList()
    val matches = available.filter { app ->
        app.identity in approved && exceptions.none { it.equals(app.label, ignoreCase = true) }
    }
    return if (matches.size == approved.size) matches else emptyList()
}

/** Only verified DISABLE changes have a string entry. The reusable selection is a separate set. */
internal fun changedApps(node: String, history: Map<String, *>): Set<GalaxyApp> {
    val prefix = "$node/"
    return history.mapNotNullTo(mutableSetOf()) { (key, value) ->
        if (value is String && key.startsWith(prefix)) GalaxyApp(key.removePrefix(prefix), value) else null
    }
}

/** One foreground launch per confirmed delivery change. Reads and optimistic previews never arm it. */
internal class GalaxyModeSwitch {
    private data class Switch(val node: String, val destination: String)
    private var pending: Switch? = null

    fun saved(node: String, before: String?, requested: String?, confirmed: String?) {
        pending = if (confirmed != null && requested == confirmed && confirmed != before &&
            AlertOptions.validMode(before) && AlertOptions.validMode(confirmed)) {
            Switch(node, confirmed)
        } else null
    }

    fun reset() { pending = null }

    fun take(node: String?, mode: String?): Boolean {
        val expected = pending ?: return false
        reset()
        return node == expected.node && mode == expected.destination
    }
}
