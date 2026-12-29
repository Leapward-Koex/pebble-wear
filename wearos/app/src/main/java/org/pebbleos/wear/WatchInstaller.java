package org.pebbleos.wear;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;

final class WatchInstaller {
    private static final String RESULT_ACTION = "org.pebbleos.wear.WATCH_INSTALL_RESULT";
    private static final String EXPECTED_SESSION = "org.pebbleos.wear.EXPECTED_SESSION";

    private WatchInstaller() {}

    static void verify(Context context, File apk, int expectedVersion) throws IOException {
        if (apk == null || !apk.isFile() || apk.length() == 0) {
            throw new IOException("The watch update file is missing or empty.");
        }
        PackageManager manager = context.getPackageManager();
        try {
            PackageInfo installed = manager.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            PackageInfo update = manager.getPackageArchiveInfo(apk.getAbsolutePath(),
                    PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_CONFIGURATIONS | PackageManager.GET_ACTIVITIES);
            verifyMetadata(installed, update, expectedVersion);
        } catch (PackageManager.NameNotFoundException | RuntimeException error) {
            throw new IOException("Android could not verify the watch update.", error);
        }
    }

    static void verifyMetadata(PackageInfo installed, PackageInfo update, int expectedVersion) throws IOException {
        if (update == null || !installed.packageName.equals(update.packageName) || !isWatchBuild(update)) {
            throw new IOException("This file is not a Pebble Full watch update.");
        }
        if (expectedVersion <= installed.getLongVersionCode() || update.getLongVersionCode() != expectedVersion) {
            throw new IOException("The watch update must match the requested version and be newer than this build.");
        }
        if (!sameSigners(installed.signingInfo, update.signingInfo)) {
            throw new IOException("The watch update signature does not match the installed app.");
        }
    }

    private static boolean isWatchBuild(PackageInfo update) {
        // The phone build shares the watch's package name and signing certificate.
        if (update.reqFeatures == null || update.activities == null) {
            return false;
        }
        for (FeatureInfo feature : update.reqFeatures) {
            if (PackageManager.FEATURE_WATCH.equals(feature.name) && (feature.flags & FeatureInfo.FLAG_REQUIRED) != 0) {
                for (ActivityInfo activity : update.activities) {
                    if (MainActivity.class.getName().equals(activity.name)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean sameSigners(SigningInfo installed, SigningInfo update) {
        if (installed == null || update == null) {
            return false;
        }
        Signature[] current = installed.getApkContentsSigners();
        Signature[] incoming = update.getApkContentsSigners();
        if (current == null || incoming == null || current.length == 0 || current.length != incoming.length) {
            return false;
        }
        var trusted = new HashSet<>(Arrays.asList(current));
        return !trusted.contains(null) && trusted.size() == current.length
                && trusted.equals(new HashSet<>(Arrays.asList(incoming)));
    }

    static void install(Context context, File apk, int expectedVersion) throws IOException {
        verify(context, apk, expectedVersion);
        PackageManager manager = context.getPackageManager();
        try {
            if (!manager.canRequestPackageInstalls()) {
                throw new IOException("Allow Pebble Full to install updates on this watch.");
            }
            submit(context, apk, manager.getPackageInstaller());
        } catch (RuntimeException error) {
            throw new IOException("Android could not start the watch installer.", error);
        }
    }

    private static void submit(Context context, File apk, PackageInstaller installer) throws IOException {
        long size = apk.length();
        var parameters = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        parameters.setAppPackageName(context.getPackageName());
        parameters.setSize(size);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            parameters.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        int sessionId = installer.createSession(parameters);
        try (PackageInstaller.Session session = installer.openSession(sessionId)) {
            try (OutputStream output = session.openWrite("base.apk", 0, size)) {
                if (Files.copy(apk.toPath(), output) != size) {
                    throw new IOException("The watch update changed during installation.");
                }
                session.fsync(output);
            }
            Intent result = new Intent(context, ResultReceiver.class).setAction(RESULT_ACTION)
                    .putExtra(EXPECTED_SESSION, sessionId);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent callback = PendingIntent.getBroadcast(context, sessionId, result, flags);
            session.commit(callback.getIntentSender());
        } catch (IOException | RuntimeException error) {
            try {
                installer.abandonSession(sessionId);
            } catch (RuntimeException cleanupError) {
                error.addSuppressed(cleanupError);
            }
            throw error;
        }
    }

    public static final class ResultReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent result) {
            int sessionId = result.getIntExtra(EXPECTED_SESSION, -1);
            if (!RESULT_ACTION.equals(result.getAction()) || sessionId < 0
                    || result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != sessionId) {
                return;
            }
            int status = result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String description = result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Intent confirmation = null;
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                confirmation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                        ? result.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                        : result.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirmation == null) {
                    status = PackageInstaller.STATUS_FAILURE;
                    description = "Android did not provide a watch installation confirmation.";
                }
            }
            WatchUpdateActivity.onInstallerResult(context, status, description, confirmation);
        }
    }
}
