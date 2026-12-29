package org.pebbleos.wear;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class WatchInstallerTest {
    private Context context;
    private PackageInfo installed;
    private PackageInfo candidate;
    private int nextVersion;

    @Before public void readWatchBuild() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        PackageManager manager = context.getPackageManager();
        installed = manager.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
        candidate = manager.getPackageArchiveInfo(context.getApplicationInfo().sourceDir,
                PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_CONFIGURATIONS | PackageManager.GET_ACTIVITIES);
        assertNotNull(candidate);
        nextVersion = Math.toIntExact(installed.getLongVersionCode() + 1);
        candidate.setLongVersionCode(nextVersion);
        WatchInstaller.verifyMetadata(installed, candidate, nextVersion);
    }

    @Test public void requiresTheExactNewerVersion() {
        File current = new File(context.getApplicationInfo().sourceDir);
        assertThrows(IOException.class, () -> WatchInstaller.verify(context, current, nextVersion - 1));
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion + 1));
        candidate.setLongVersionCode(nextVersion - 2);
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion - 2));
    }

    @Test public void requiresBothWatchMarkersEvenWithMatchingIdentity() {
        FeatureInfo[] original = candidate.reqFeatures;
        var optionalWatch = new FeatureInfo();
        optionalWatch.name = PackageManager.FEATURE_WATCH;
        candidate.reqFeatures = new FeatureInfo[]{optionalWatch};
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion));
        candidate.reqFeatures = original;
        candidate.activities = new ActivityInfo[0];
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion));
    }

    @Test public void rejectsWrongPackageAndMissingOrDifferentSigner() throws Exception {
        candidate.packageName = "org.example.other";
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion));
        candidate.packageName = installed.packageName;
        candidate.signingInfo = null;
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion));
        candidate.signingInfo = context.getPackageManager()
                .getPackageInfo("android", PackageManager.GET_SIGNING_CERTIFICATES).signingInfo;
        assertNotNull(candidate.signingInfo);
        assertThrows(IOException.class, () -> WatchInstaller.verifyMetadata(installed, candidate, nextVersion));
    }
}
