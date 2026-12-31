package org.pebbleos.wear;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.RemoteException;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.ChannelClient;
import com.google.android.gms.wearable.Wearable;
import java.io.*;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.pebbleos.bridge.BackupArchive;
import org.pebbleos.bridge.BackupSettings;
import org.pebbleos.bridge.BackupWire;
import org.pebbleos.bridge.WatchOptions;

final class WatchBackups implements BackupWire.Watch {
    private static final long TIMEOUT = TimeUnit.MINUTES.toMillis(15);
    private static final String COMMITTED = "flashRestoreCommitted";
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static volatile boolean maintenance;
    private final Context context;
    private final SharedPreferences preferences;
    private final File staged;
    private final String kernelHash;
    private final String flashHash;
    private final String[] compatibleBackupKernels;
    private Map<String, Object> settings;

    private WatchBackups(Context context) throws IOException {
        this.context = context;
        preferences = context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
        staged = new File(context.getNoBackupFilesDir(), "backup.flash");
        try {
            var guest = QemuEngine.guestManifest(context);
            kernelHash = guest.getString("pebbleos.elf");
            flashHash = guest.getString("flash.bin");
            if (guest.has("compatibleBackupKernels")) {
                var kernels = guest.getJSONArray("compatibleBackupKernels");
                compatibleBackupKernels = new String[kernels.length()];
                for (int i = 0; i < kernels.length(); i++) {
                    compatibleBackupKernels[i] = kernels.getString(i);
                }
            } else {
                // Earlier guest manifests could enable one migration.
                compatibleBackupKernels = new String[]{guest.optString("compatibleBackupKernel", null)};
            }
        } catch (JSONException invalid) {
            throw new IOException("Could not identify Pebble firmware.", invalid);
        }
    }

    static boolean restoring() {
        return maintenance;
    }

    private static FlashRestore storage(Context context) {
        return new FlashRestore(new File(context.getFilesDir(), "arm-guest-v1").toPath(), directory -> {
            try {
                var descriptor = Os.open(directory.toString(), OsConstants.O_RDONLY, 0);
                try {
                    Os.fsync(descriptor);
                } finally {
                    Os.close(descriptor);
                }
            } catch (ErrnoException failed) {
                throw new IOException("Could not sync Pebble storage.", failed);
            }
        });
    }

    static boolean recover(Context context) throws IOException {
        var preferences = context.getSharedPreferences(RuntimeService.PREFS, Context.MODE_PRIVATE);
        boolean committed = preferences.getBoolean(COMMITTED, false);
        storage(context).recover(committed);
        if (committed) {
            // The restored guest will publish fresh deadlines and foreground state on boot.
            if (!context.getSharedPreferences("deadlines", Context.MODE_PRIVATE).edit().clear().commit()) {
                throw new IOException("Could not reset alarm deadlines.");
            }
            AlarmBridge.restore(context);
            AlarmBridge.dismiss(context);
            if (!preferences.edit().remove(COMMITTED).remove(WatchOptions.ACTIVE_FACE)
                    .remove(WatchOptions.ACTIVE_APP).remove("lastApp").remove("worker").commit()) {
                throw new IOException("Could not finish Pebble restore.");
            }
        }
        return committed;
    }

    static void receive(Context context, ChannelClient.Channel channel, Executor executor) {
        ChannelClient client = Wearable.getChannelClient(context);
        if (!BuildConfig.FULL_EMULATION || !busy.compareAndSet(false, true)) {
            client.close(channel);
            return;
        }
        executor.execute(() -> {
            Handler main = new Handler(Looper.getMainLooper());
            Runnable close = () -> client.close(channel);
            PowerManager.WakeLock transfer = context.getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PebbleFull:backup");
            transfer.setReferenceCounted(false);
            main.postDelayed(close, TIMEOUT);
            try (var input = new DataInputStream(Tasks.await(client.getInputStream(channel), 15, TimeUnit.SECONDS));
                 var output = new DataOutputStream(Tasks.await(client.getOutputStream(channel), 15, TimeUnit.SECONDS))) {
                transfer.acquire(TIMEOUT);
                var watch = new WatchBackups(context);
                try {
                    BackupWire.serve(input, output, new File(context.getNoBackupFilesDir(), "transfer.pwb"), watch);
                } finally {
                    watch.staged.delete();
                }
            } catch (Exception failed) {
                Log.w("WatchBackups", "Backup request interrupted", failed);
            } finally {
                busy.set(false);
                main.removeCallbacks(close);
                close.run();
                if (transfer.isHeld()) {
                    transfer.release();
                }
            }
        });
    }

    private IFirmware begin() throws IOException {
        synchronized (WatchLink.class) {
            maintenance = true;
        }
        return RuntimeBridge.INSTANCE.beginBackup(context);
    }

    private void finish(boolean restart) {
        RuntimeBridge.INSTANCE.finishBackup(restart);
        maintenance = false;
    }

    @Override public void snapshot(File target) throws IOException {
        byte[] encoded;
        try {
            IFirmware firmware = begin();
            encoded = BackupSettings.encode(preferences.getAll());
            int mode = ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE
                    | ParcelFileDescriptor.MODE_WRITE_ONLY;
            try (var destination = ParcelFileDescriptor.open(staged, mode)) {
                if (!firmware.snapshotFlash(destination)) {
                    throw new IOException("Could not pause Pebble. Retry when idle.");
                }
            }
        } catch (RemoteException disconnected) {
            throw new IOException("Pebble stopped during backup.", disconnected);
        } finally {
            finish(false);
        }
        BackupArchive.write(target, staged, kernelHash, flashHash, encoded);
        staged.delete();
    }

    @Override public void prepare(File source) throws IOException {
        settings = BackupSettings.decode(BackupArchive.extract(source, staged, kernelHash, flashHash,
                compatibleBackupKernels));
    }

    @Override public void commit() throws IOException {
        boolean restart = false;
        try {
            IFirmware firmware = begin();
            if (preferences.getBoolean(COMMITTED, false)) {
                throw new IOException("Could not prepare watch storage.");
            }
            restart = true;
            if (!firmware.stopForRestore()) {
                throw new IOException("Could not stop Pebble. Retry when idle.");
            }
            Map<String, ?> previous = preferences.getAll();
            storage(context).apply(staged.toPath(), new FlashRestore.Preferences() {
                @Override public boolean commit() {
                    return edit(settings).putBoolean(COMMITTED, true).commit();
                }

                @Override public void revert() {
                    edit(previous).putBoolean(COMMITTED, false).commit();
                }
            });
        } catch (RemoteException disconnected) {
            throw new IOException("Pebble stopped before restore.", disconnected);
        } finally {
            finish(restart);
        }
    }

    @SuppressWarnings("unchecked")
    private SharedPreferences.Editor edit(Map<String, ?> values) {
        var editor = preferences.edit();
        for (String key : preferences.getAll().keySet()) {
            if (BackupSettings.portable(key)) {
                editor.remove(key);
            }
        }
        values.forEach((key, value) -> {
            if (!BackupSettings.portable(key)) {
                return;
            }
            if (value instanceof String text) {
                editor.putString(key, text);
            } else if (value instanceof Integer number) {
                editor.putInt(key, number);
            } else if (value instanceof Boolean flag) {
                editor.putBoolean(key, flag);
            } else if (value instanceof Set<?>) {
                editor.putStringSet(key, (Set<String>) value);
            }
        });
        return editor;
    }
}
