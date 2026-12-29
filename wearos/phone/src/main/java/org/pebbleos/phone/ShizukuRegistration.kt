package org.pebbleos.phone

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal object ShizukuRegistration {
    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"
    const val MIN_VERSION = 13
    private val registration = Mutex()

    fun version(): Int = try {
        if (Shizuku.pingBinder()) {
            Shizuku.getVersion().coerceAtLeast(0)
        } else {
            0
        }
    } catch (_: RuntimeException) {
        0
    }

    suspend fun awaitReady(timeoutMillis: Long = 4_000L): Int {
        val ready = CompletableDeferred<Unit>()
        val listener = Shizuku.OnBinderReceivedListener { ready.complete(Unit) }
        Shizuku.addBinderReceivedListenerSticky(listener, Handler(Looper.getMainLooper()))
        try {
            return withTimeoutOrNull(timeoutMillis) {
                ready.await()
                version()
            } ?: 0
        } finally {
            Shizuku.removeBinderReceivedListener(listener)
        }
    }

    suspend fun addWatch(): Boolean {
        check(registration.tryLock()) { "Watch registration already in progress" }
        try {
            // Retry only a failed bind. A dropped reply after dispatch could conceal a successful registration.
            val result = bindAndSend(retryable = true)
            if (result != null) {
                return result
            }
            delay(200)
            return bindAndSend(retryable = false) ?: error("Shizuku disconnected before registration")
        } finally {
            registration.unlock()
        }
    }

    private suspend fun bindAndSend(retryable: Boolean): Boolean? = coroutineScope {
        check(awaitReady() >= MIN_VERSION) { "Shizuku is unavailable" }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Shizuku permission is required")
        }
        val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, PebbleRegistrationService::class.java.name))
            .processNameSuffix("pebble_setup")
            .tag("pebble-setup")
            .version(BuildConfig.VERSION_CODE)
            .daemon(false)
        val remote = CompletableDeferred<IPebbleRegistration?>()
        val disconnected = Shizuku.OnBinderDeadListener { remote.complete(null) }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (binder.isBinderAlive) {
                    remote.complete(IPebbleRegistration.Stub.asInterface(binder))
                } else {
                    remote.complete(null)
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                remote.complete(null)
            }
        }
        Shizuku.addBinderDeadListener(disconnected)
        try {
            withContext(Dispatchers.IO) { Shizuku.bindUserService(args, connection) }
            val service = if (retryable) {
                withTimeoutOrNull(6_000L) { remote.await() }
            } else {
                withTimeout(6_000L) { remote.await() }
            }
            if (service == null || !service.asBinder().isBinderAlive) {
                return@coroutineScope null
            }
            val result = async(Dispatchers.IO) { service.addWatch() }
            withTimeout(10_000L) { result.await() }
        } finally {
            Shizuku.removeBinderDeadListener(disconnected)
            // Shizuku 13 caches callbacks by tag. Detach before stopping the short-lived service.
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) {
                    runCatching { Shizuku.unbindUserService(args, connection, false) }
                }
                withContext(Dispatchers.IO) {
                    runCatching { Shizuku.unbindUserService(args, connection, true) }
                }
            }
        }
    }
}
