package org.pebbleos.phone

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.pebbleos.bridge.UpdateWire
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.FutureTask

internal class WatchUpdateTransfer(private val context: Context) {
    private val client = Wearable.getChannelClient(context)
    private val executor = Dispatchers.IO.asExecutor()
    private var channel: ChannelClient.Channel? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    private suspend fun <Resource> acquire(task: Task<Resource>, release: (Resource) -> Unit): Resource {
        return try {
            withTimeout(20_000L) { task.await() }
        } catch (cancelled: CancellationException) {
            // Wear OS can deliver the resource after the caller has stopped waiting.
            task.addOnSuccessListener(executor) { resource -> runCatching { release(resource) } }
            throw cancelled
        }
    }

    fun close() {
        val opened = channel ?: return
        channel = null
        runCatching { client.close(opened) }
        val incoming = input
        val outgoing = output
        executor.execute { runCatching { incoming?.close() } }
        executor.execute { runCatching { outgoing?.close() } }
    }

    suspend fun send(node: String, payload: WatchPayload, progress: (Int) -> Unit): String =
        exchange(node, UpdateWire.PATH, progress) { incoming, outgoing, report ->
            context.assets.open(WatchPayload.ASSET).use { source ->
                UpdateWire.send(incoming, outgoing, source, payload.versionCode, payload.length, payload.sha256) { bytes ->
                    report((100L * bytes / payload.length).toInt())
                }
            }
        }

    suspend fun exchange(
        node: String,
        path: String,
        progress: (Int) -> Unit,
        operation: (DataInputStream, DataOutputStream, (Int) -> Unit) -> String
    ): String {
        try {
            val opened = acquire(client.openChannel(node, path)) { client.close(it) }
            channel = opened
            val incoming = acquire(client.getInputStream(opened)) { it.close() }
            input = incoming
            val outgoing = acquire(client.getOutputStream(opened)) { it.close() }
            output = outgoing
            return withTimeout(20 * 60_000L) {
                var lastProgress = SystemClock.elapsedRealtime()
                val watchdog = launch {
                    while (true) {
                        delay(30_000L)
                        if (SystemClock.elapsedRealtime() - lastProgress >= 90_000L) {
                            close()
                            throw IOException("The watch stopped responding.")
                        }
                    }
                }
                try {
                    suspendCancellableCoroutine { continuation ->
                        val worker = FutureTask<Unit> {
                            var previous = -1
                            val result = runCatching {
                                operation(DataInputStream(incoming), DataOutputStream(outgoing)) { value ->
                                    if (!continuation.isActive) {
                                        throw IOException("Transfer cancelled.")
                                    }
                                    val percent = value.coerceIn(0, 100)
                                    if (percent != previous) {
                                        previous = percent
                                        launch {
                                            lastProgress = SystemClock.elapsedRealtime()
                                            progress(percent)
                                        }
                                    }
                                }
                            }
                            continuation.resumeWith(result)
                        }
                        continuation.invokeOnCancellation {
                            close()
                            worker.cancel(true)
                        }
                        executor.execute(worker)
                    }
                } finally {
                    watchdog.cancel()
                }
            }
        } finally {
            close()
        }
    }
}
