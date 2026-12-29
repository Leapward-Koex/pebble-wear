package org.pebbleos.phone;

import android.content.Context;
import java.io.IOException;
import java.util.Properties;

public final class WatchPayload {
    public static final String ASSET = "watch/pebble-watch.apk";
    public final int versionCode;
    public final long length;
    public final String sha256;

    private WatchPayload(int versionCode, long length, String sha256) {
        this.versionCode = versionCode;
        this.length = length;
        this.sha256 = sha256;
    }

    @androidx.annotation.Nullable
    public static WatchPayload read(Context context) {
        var assets = context.getAssets();
        try (var metadata = assets.open("watch/bundle.properties"); var apk = assets.openFd(ASSET)) {
            var values = new Properties();
            values.load(metadata);
            String version = values.getProperty("versionCode", "");
            int versionCode = Integer.parseInt(version);
            long length = apk.getLength();
            String digest = values.getProperty("sha256", "");
            if (versionCode <= 0 || versionCode > BuildConfig.VERSION_CODE || !Integer.toString(versionCode).equals(version)
                    || length < 4 || length > 80L * 1024 * 1024 || !Long.toString(length).equals(values.getProperty("length"))
                    || !digest.matches("[a-f0-9]{64}")) {
                return null;
            }
            return new WatchPayload(versionCode, length, digest);
        } catch (IOException | IllegalArgumentException unavailable) {
            return null;
        }
    }
}
