package org.pebbleos.phone;

import android.content.Context;
import java.io.IOException;
import java.util.Properties;

public final class WatchPayload {
    public static final String ASSET = "watch/pebble-watch.apk";
    public final long length;
    public final String sha256;

    private WatchPayload(long length, String sha256) {
        this.length = length;
        this.sha256 = sha256;
    }

    @androidx.annotation.Nullable
    public static WatchPayload read(Context context) {
        var assets = context.getAssets();
        try (var metadata = assets.open("watch/bundle.properties"); var apk = assets.openFd(ASSET)) {
            var values = new Properties();
            values.load(metadata);
            String digest = values.getProperty("sha256", "");
            if (!Integer.toString(BuildConfig.VERSION_CODE).equals(values.getProperty("versionCode"))
                    || !Long.toString(apk.getLength()).equals(values.getProperty("length"))
                    || !digest.matches("[a-f0-9]{64}")) {
                return null;
            }
            return new WatchPayload(apk.getLength(), digest);
        } catch (IOException unavailable) {
            return null;
        }
    }
}
