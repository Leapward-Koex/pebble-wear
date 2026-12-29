package org.pebbleos.wear;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.ChannelClient;
import com.google.android.gms.wearable.Wearable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.pebbleos.bridge.UpdateWire;
import org.pebbleos.bridge.WatchOptions;

final class WatchUpdates {
    private static final String DIGEST = "stagedWatchDigest";
    private static final int NOTIFICATION = 104;
    private static final String CHANNEL = "watch-updates";
    private static final long TRANSFER_TIMEOUT = TimeUnit.MINUTES.toMillis(15);
    private static final Object FILE_LOCK = new Object();

    private WatchUpdates() {}

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
    }

    private static File directory(Context context) {
        return new File(context.getNoBackupFilesDir(), "watch-updates");
    }

    private static File stagedFile(Context context, int version) {
        return new File(directory(context), "ready-" + version + ".apk");
    }

    static int stagedVersion(Context context) {
        int version = preferences(context).getInt(WatchOptions.STAGED_VERSION_CODE, 0);
        return version > BuildConfig.VERSION_CODE && stagedFile(context, version).isFile() ? version : 0;
    }

    static void receive(Context context, ChannelClient.Channel channel, Executor executor) {
        ChannelClient client = Wearable.getChannelClient(context);
        executor.execute(() -> {
            Handler main = new Handler(Looper.getMainLooper());
            Runnable close = () -> client.close(channel);
            PowerManager.WakeLock transfer = context.getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PebbleFull:watch-update");
            transfer.setReferenceCounted(false);
            main.postDelayed(close, TRANSFER_TIMEOUT);
            try (var input = new DataInputStream(Tasks.await(client.getInputStream(channel), 15, TimeUnit.SECONDS));
                 var output = new DataOutputStream(Tasks.await(client.getOutputStream(channel), 15, TimeUnit.SECONDS))) {
                transfer.acquire(TRANSFER_TIMEOUT);
                UpdateWire.receive(input, output, directory(context), BuildConfig.VERSION_CODE,
                        (apk, version, digest) -> stage(context, apk, version, digest));
            } catch (Exception error) {
                Log.w("WatchUpdates", "Watch update interrupted", error);
            } finally {
                main.removeCallbacks(close);
                close.run();
                if (transfer.isHeld()) {
                    transfer.release();
                }
            }
        });
    }

    private static void stage(Context context, File apk, int version, String digest) throws IOException {
        WatchInstaller.verify(context, apk, version);
        synchronized (FILE_LOCK) {
            int previous = stagedVersion(context);
            if (previous > version) {
                throw new IOException("A newer update is already on the watch.");
            }
            if (previous == version && !digest.equals(preferences(context).getString(DIGEST, ""))) {
                throw new IOException("Another signed file is already waiting for this build.");
            }
            Files.move(apk.toPath(), stagedFile(context, version).toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!preferences(context).edit().putInt(WatchOptions.STAGED_VERSION_CODE, version)
                    .putString(DIGEST, digest).putBoolean(WatchOptions.REVIEW_UPDATE, true).commit()) {
                throw new IOException("Could not save the watch update.");
            }
            if (previous > 0 && previous != version) {
                stagedFile(context, previous).delete();
            }
        }
        notifyReady(context);
    }

    static void install(Context context, int version) throws IOException {
        synchronized (FILE_LOCK) {
            File apk = stagedFile(context, version);
            if (version <= BuildConfig.VERSION_CODE || version != stagedVersion(context)) {
                throw new IOException("The update has changed. Reopen the watch update.");
            }
            if (!UpdateWire.sha256(apk).equals(preferences(context).getString(DIGEST, ""))) {
                clear(context, version);
                throw new IOException("The file changed. Send the update again from your phone.");
            }
            WatchInstaller.install(context, apk, version);
        }
    }

    static void requestReview(Context context) throws IOException {
        if (stagedVersion(context) == 0) {
            throw new IOException("No pending watch update.");
        }
        preferences(context).edit().putBoolean(WatchOptions.REVIEW_UPDATE, true).apply();
        notifyReady(context);
    }

    static boolean takeReview(Context context) {
        SharedPreferences settings = preferences(context);
        if (!settings.getBoolean(WatchOptions.REVIEW_UPDATE, false)) {
            return false;
        }
        settings.edit().remove(WatchOptions.REVIEW_UPDATE).apply();
        return stagedVersion(context) > 0;
    }

    static void notifyReady(Context context) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()) {
                return;
            }
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Watch updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
            var open = PendingIntent.getActivity(context, NOTIFICATION, new Intent(context, WatchUpdateActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            manager.notify(NOTIFICATION, new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("Pebble Full update")
                    .setContentText("Tap to review the update from your phone.")
                    .setContentIntent(open).setLocalOnly(true).setOnlyAlertOnce(true).build());
        } catch (RuntimeException unavailable) {
            Log.w("WatchUpdates", "Review the update when Pebble Full opens", unavailable);
        }
    }

    static void cleanInstalled(Context context) {
        int version = preferences(context).getInt(WatchOptions.STAGED_VERSION_CODE, 0);
        if (version > 0 && version <= BuildConfig.VERSION_CODE) {
            clear(context, version);
        }
    }

    private static void clear(Context context, int version) {
        preferences(context).edit().remove(WatchOptions.STAGED_VERSION_CODE)
                .remove(DIGEST).remove(WatchOptions.REVIEW_UPDATE).apply();
        stagedFile(context, version).delete();
        context.getSystemService(NotificationManager.class).cancel(NOTIFICATION);
    }
}
