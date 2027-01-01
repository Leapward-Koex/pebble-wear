package org.pebbleos.phone

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.DataMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.AlertOptions
import org.pebbleos.bridge.WatchOptions

internal data class AlertDemo(val running: Boolean = false, val message: String = "")

internal data class SettingsState(
    val options: DataMap? = null,
    val saving: Boolean = false,
    val refreshing: Boolean = false,
    val failed: Boolean = false,
    val unsent: Boolean = false
)

private class SettingChange(val command: String, val values: DataMap) {
    private val face = values.getString(WatchOptions.ACTIVE_FACE).orEmpty()
    val key = if (command == WatchOptions.APPEARANCE) { "style/$face" } else { command }

    fun preview(options: DataMap) {
        if (command != WatchOptions.APPEARANCE) {
            options.putAll(values)
            return
        }
        val settings = values.getDataMap(WatchOptions.APPEARANCE)
        if (face.isEmpty()) {
            if (settings != null) {
                options.putAll(settings)
            }
            return
        }
        val profiles = DataMap()
        options.getDataMap(WatchOptions.PROFILES)?.let { profiles.putAll(it) }
        if (settings == null) {
            profiles.remove(face)
        } else {
            profiles.putDataMap(face, settings)
        }
        options.putDataMap(WatchOptions.PROFILES, profiles)
    }
}

internal class WatchSettingsModel(private val application: Application) : AndroidViewModel(application) {
    private val current = MutableStateFlow(SettingsState())
    val state = current.asStateFlow()
    private val demo = MutableStateFlow(AlertDemo())
    val demoState = demo.asStateFlow()
    private var demoJob: Job? = null
    private val pending = SettingsQueue<SettingChange>()
    private val mirroring = GalaxyModeSwitch()
    private var selected: String? = null
    private var confirmed: DataMap? = null
    private var operation: Job? = null
    private var lastReply = -1L

    fun select(node: String?) {
        if (selected != node) {
            operation?.cancel()
            operation = null
            demoJob?.cancel()
            demo.value = AlertDemo()
            pending.clear()
            mirroring.reset()
            selected = node
            confirmed = null
            lastReply = -1L
            current.value = SettingsState()
        }
    }

    fun cache(node: String, result: DataMap, requestStarted: Long) {
        if (node == selected && operation?.isActive != true && pending.isEmpty && requestStarted > lastReply) {
            confirmed = result
            lastReply = requestStarted
            current.value = SettingsState(result)
        }
    }

    fun refresh() {
        if (operation?.isActive != true && pending.isEmpty) {
            sync()
        }
    }

    fun edit(command: String, values: DataMap) {
        if (command == AlertOptions.MODE) mirroring.reset()
        if (!demo.value.running) demo.value = AlertDemo()
        val change = SettingChange(command, values)
        pending.submit(change.key, change)
        if (operation?.isActive == true || current.value.failed && current.value.unsent) {
            publish(failed = current.value.failed)
        } else {
            sync()
        }
    }

    // The demo is a one-shot request. A timeout must never queue a second alert.
    fun sendDemo(node: String) {
        if (node != selected || demo.value.running) return
        val settings = current.value
        val blocked = when {
            settings.unsent -> "Finish saving watch settings before sending a demo."
            settings.refreshing -> "Wait for watch settings to finish syncing."
            settings.failed || settings.options == null -> "Reconnect the watch and refresh settings first."
            !settings.options.containsKey(AlertOptions.MODE) -> "Update Pebble Full on the watch first."
            else -> null
        }
        if (blocked != null) {
            demo.value = AlertDemo(message = blocked)
            return
        }
        demo.value = AlertDemo(running = true)
        demoJob = viewModelScope.launch {
            val message = try {
                val reply = withTimeout(15_000) { application.watchRequest(node, AlertOptions.DEMO) }
                reply.getString(AlertOptions.MESSAGE)?.takeIf { it.isNotBlank() }
                    ?: "The watch didn’t confirm the demo. Check the watch before trying again."
            } catch (timeout: TimeoutCancellationException) {
                "The watch didn’t respond in time. Check the watch before trying again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "Couldn’t reach the watch. Check the Wear OS connection."
            }
            currentCoroutineContext().ensureActive()
            if (selected == node) demo.value = AlertDemo(message = message)
        }
    }

    fun retry() {
        if (current.value.failed) {
            sync()
        }
    }

    fun discard() {
        if (current.value.failed) {
            pending.clear()
            mirroring.reset()
            refresh()
        }
    }

    fun takeMirroringSetup(node: String?): Boolean {
        if (!pending.isEmpty || current.value.failed) return false
        return mirroring.take(node, confirmed?.getString(AlertOptions.MODE))
    }

    private fun publish(failed: Boolean = false, refreshing: Boolean = false) {
        val preview = if (pending.isEmpty) {
            confirmed
        } else {
            DataMap().apply {
                confirmed?.let { putAll(it) }
                pending.changes.forEach { it.preview(this) }
            }
        }
        current.value = SettingsState(preview, !pending.isEmpty && !failed, refreshing, failed, !pending.isEmpty)
    }

    private fun sync() {
        val node = selected ?: return
        operation = viewModelScope.launch {
            do {
                val change = pending.start()
                publish(refreshing = change == null)
                val response = try {
                    withTimeout(15_000) {
                        application.watchRequest(node, change?.command ?: "read") {
                            if (change != null) {
                                putAll(change.values)
                            }
                        }
                    }
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (node != selected) {
                    return@launch
                }
                lastReply = SystemClock.elapsedRealtime()
                if (change != null) {
                    pending.finish(response != null)
                }
                if (response == null) {
                    publish(failed = true)
                    return@launch
                }
                if (change?.command == AlertOptions.MODE) {
                    mirroring.saved(node, confirmed?.getString(AlertOptions.MODE),
                        change.values.getString(AlertOptions.MODE), response.getString(AlertOptions.MODE))
                }
                confirmed = response
            } while (!pending.isEmpty)
            publish()
        }
    }
}
