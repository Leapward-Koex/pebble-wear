package org.pebbleos.phone

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** Each approval creates a non-daemon service. A lost reply never retries a switch. */
internal object GalaxyClient {
    private val exclusive = Mutex()

    fun ready() = Build.VERSION.SDK_INT >= 30 &&
        ShizukuRegistration.version() >= ShizukuRegistration.MIN_VERSION &&
        runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED &&
            Shizuku.getUid() == Process.SHELL_UID }.getOrDefault(false)

    suspend fun run(
        labels: Array<String>,
        mode: GalaxyRun.Mode,
        openWearable: () -> Boolean,
        stillSelected: () -> Boolean,
        progress: (Bundle) -> Unit
    ): String? {
        if (!ready()) return "Start Shizuku using wireless debugging and allow access."
        val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, GalaxyMirroringService::class.java.name))
            .tag("galaxy-mirroring").processNameSuffix("galaxy_mirroring")
            .version(BuildConfig.VERSION_CODE).daemon(false)
        val bound = CompletableDeferred<IGalaxyMirroring>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                bound.complete(IGalaxyMirroring.Stub.asInterface(service))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                bound.completeExceptionally(IllegalStateException("Service disconnected"))
            }
        }
        if (!exclusive.tryLock()) return "Another mirroring session is finishing. Try again shortly."
        try {
            withContext(Dispatchers.IO) { Shizuku.bindUserService(args, connection) }
            val service = withTimeout(8_000) { bound.await() }
            if (!withContext(Dispatchers.IO) { service.prepare(labels, mode.name) }) {
                return "This phone couldn’t start screen automation. Use Galaxy Wearable to change the switches manually."
            }
            if (!stillSelected() || !openWearable()) return "Keep this page open until Galaxy Wearable starts."
            withTimeout(GalaxyRun.TIMEOUT_MS + 3_000) {
                while (stillSelected() && ready()) {
                    delay(350)
                    if (!stillSelected() || !ready()) break
                    val reply = withContext(Dispatchers.IO) { service.step() }
                    progress(reply)
                    if (reply.getString("stop") != GalaxyRun.Stop.RUNNING.name) return@withTimeout
                }
            }
            return null
        } finally {
            try {
                withContext(NonCancellable) {
                    runCatching { Shizuku.unbindUserService(args, connection, false) }
                    withContext(Dispatchers.IO) {
                        runCatching { Shizuku.unbindUserService(args, connection, true) }
                    }
                }
            } finally {
                exclusive.unlock()
            }
        }
    }
}
