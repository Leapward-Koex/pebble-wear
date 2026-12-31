package org.pebbleos.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Runs one user-requested backup and watch update independently of the phone relay. */
internal class WatchUpdateService : Service() {
    private val updater by lazy { (application as PhoneApplication).watchUpdater }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var latestStartId = 0
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val openUpdate by lazy {
        val open = Intent(this, MainActivity::class.java)
            .putExtra("page", "Update")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        PendingIntent.getActivity(this, NOTIFICATION, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // A quick cancel and retry can queue two starts for a single pending request.
        if (updater.transfer.isRunning) return START_NOT_STICKY
        val state = updater.state.value
        try {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Watch updates", NotificationManager.IMPORTANCE_LOW)
            )
            startForeground(NOTIFICATION, notification(state))
        } catch (error: RuntimeException) {
            Log.w("WatchUpdate", "Could not start foreground transfer", error)
            updater.transfer.startFailed()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (state.progress == null) {
            // Cancelled before startup or the process was recreated. Never replay a send.
            stopSelf(startId)
            return START_NOT_STICKY
        }

        scope.launch {
            val wakeLock = holdCpu()
            val progress = launch { showProgress() }
            try {
                updater.runTransfer()
            } finally {
                progress.cancel()
                if (wakeLock?.isHeld == true) wakeLock.release()
                if (!updater.transfer.isRunning) stopSelf(latestStartId)
            }
        }
        return START_NOT_STICKY
    }

    private fun holdCpu(): PowerManager.WakeLock? = try {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PebbleFull:send-watch-update").apply {
                setReferenceCounted(false)
                acquire(WAKE_TIMEOUT)
            }
    } catch (error: SecurityException) {
        Log.w("WatchUpdate", "Could not keep CPU awake during transfer", error)
        null
    }

    private suspend fun showProgress() {
        // StateFlow coalesces updates while we limit how often we post to Android.
        updater.state.drop(1).collect { state ->
            if (state.progress != null && notifications.areNotificationsEnabled()) {
                try {
                    notifications.notify(NOTIFICATION, notification(state))
                } catch (error: SecurityException) {
                    Log.w("WatchUpdate", "Transfer notifications unavailable", error)
                }
                delay(500)
            }
        }
    }

    private fun notification(state: WatchUpdateState): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Watch update")
            .setContentText(state.transferStatus)
            .setContentIntent(openUpdate)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setProgress(100, state.progress ?: 0, state.progress == 100)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .build()

    override fun onDestroy() {
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "watch-updates"
        const val NOTIFICATION = 2
        // The watch allows up to 15 minutes per channel (automatic backup, then APK).
        const val WAKE_TIMEOUT = 2 * 15 * 60_000L
    }
}
