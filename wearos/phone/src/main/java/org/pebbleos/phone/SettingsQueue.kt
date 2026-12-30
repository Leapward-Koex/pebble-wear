package org.pebbleos.phone

internal class SettingsQueue<Change : Any> {
    private val pending = linkedMapOf<String, Change>()
    private var running: Pair<String, Change>? = null

    val changes get() = listOfNotNull(running?.second) + pending.values
    val isEmpty get() = running == null && pending.isEmpty()

    fun submit(key: String, change: Change) {
        pending[key] = change
    }

    fun start(): Change? {
        check(running == null)
        val key = pending.keys.firstOrNull() ?: return null
        val change = pending.remove(key) ?: return null
        running = key to change
        return change
    }

    fun finish(success: Boolean) {
        val (key, change) = checkNotNull(running)
        running = null
        if (!success && !pending.containsKey(key)) {
            pending[key] = change
        }
    }

    fun clear() {
        running = null
        pending.clear()
    }
}
