package org.pebbleos.phone;

import android.content.ComponentName;
import android.content.Context;
import android.os.Binder;
import android.util.Log;
import androidx.annotation.Keep;
import org.pebbleos.bridge.Wire;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Shizuku runs this binder in a short-lived shell process. Its sole action uses a fixed endpoint. */
@Keep
public final class PebbleRegistrationService extends IPebbleRegistration.Stub {
    static final String PEBBLE_PACKAGE = "coredevices.coreapp";
    static final ComponentName RECEIVER = new ComponentName(
        PEBBLE_PACKAGE, PEBBLE_PACKAGE + ".debug.QemuSetupReceiver");
    private static final String[] ARGUMENTS = {
        "broadcast", "--user", "current", "-a", PEBBLE_PACKAGE + ".ADD_QEMU_WATCH",
        "-n", RECEIVER.flattenToString(), "--es", "host", Wire.LOOPBACK_HOST,
        "--ei", "port", Integer.toString(Wire.PORT), "--ez", "pebble_wear", "true"
    };

    private final int appUid;

    public PebbleRegistrationService(Context context) {
        appUid = context.getApplicationInfo().uid;
    }

    static String computerCommand() {
        return "adb shell am " + String.join(" ", ARGUMENTS);
    }

    static boolean broadcastCompleted(BufferedReader reader) throws IOException {
        boolean completed = false;
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            String message = line.trim().toLowerCase(Locale.ROOT);
            if (message.contains("permission denial") || message.contains("securityexception")
                    || message.contains("error:") || message.contains("exception occurred")) {
                return false;
            }
            if (message.matches("broadcast completed:\\s*result=(?:0|-1)(?:,.*)?")) {
                completed = true;
            }
        }
        return completed;
    }

    @Override public boolean addWatch() {
        if (Binder.getCallingUid() != appUid) {
            throw new SecurityException("Unexpected Pebble Wear caller");
        }
        try {
            String[] command = new String[ARGUMENTS.length + 1];
            command[0] = "/system/bin/am";
            System.arraycopy(ARGUMENTS, 0, command, 1, ARGUMENTS.length);
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            FutureTask<Boolean> output = new FutureTask<>(() -> {
                try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    return broadcastCompleted(reader);
                }
            });
            try {
                new Thread(output, "Pebble-registration-output").start();
                return process.waitFor(8, TimeUnit.SECONDS) && process.exitValue() == 0
                        && output.get(1, TimeUnit.SECONDS);
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
                output.cancel(true);
            }
        } catch (IOException | ExecutionException | TimeoutException error) {
            Log.w("PebbleRegistration", "Could not send Android's broadcast command", error);
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override public void destroy() {
        System.exit(0);
    }
}
