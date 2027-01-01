package org.pebbleos.bridge;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class BackupWireTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();
    private static final String KERNEL = "a".repeat(64);
    private static final String TEMPLATE = "b".repeat(64);
    private static final String OLD_KERNEL = "de8da1ea2a157f3a5da98852b5f1bf59d2c38fd11bd2be774201dccd33319171";
    private static final String PREVIEW_55_KERNEL = "cb373410e501feaa73780f6796bfab5fce044072243e8ad3732c37bc00d56938";
    private static final String PREVIEW_63_KERNEL = "035f64f0ddd83c3d4b135dcb3c77847792606d766daad970f70ddfe103423ce9";
    private static final String PREVIEW_65_KERNEL = "5456d5d8319d7a6fe342840d679fcb69851d1de668aecfec5725dd17f64b2bae";
    private static final String HEALTH_SYNC_KERNEL = "3f189a0e4f449b86f1e0a9ee9a84b1ca4fe13777b629a6b2fcf9f2c6e001e8bd";
    private static final String OLD_FLASH = "1ec7f60be669323db5e0a69ca19183116a85cb5fd5ecbb47deb8e29451a1ffc8";
    private static final Map<String, Object> SETTINGS = Map.of(
            WatchOptions.TOUCH_ONLY, true, WatchOptions.AOD_DATE, false, AmbientStyle.KEY, AmbientStyle.DEFAULT,
            WatchOptions.GESTURE_UP, "menu", WatchOptions.SPACING, 6, "profile.Snow", "area,paper,6",
            WatchOptions.RUNNING_APPS, Set.of("Run", "Timer"), WatchOptions.ADAPTIVE_SLEEP, true,
            WatchOptions.LAUNCHER_LAYOUT, WatchOptions.LAUNCHER_LIST, WatchOptions.FREQUENT_APPS, false);

    private File image() throws IOException {
        File flash = directory.newFile();
        try (var data = new RandomAccessFile(flash, "rw")) {
            data.setLength(BackupArchive.FLASH_BYTES);
            byte[] prefix = new byte[256 * 1024];
            new Random(42).nextBytes(prefix);
            data.write(prefix);
            data.seek(BackupArchive.FLASH_BYTES - 1);
            data.write(13);
        }
        return flash;
    }

    @Test public void settingsFilterSecretsAndRejectInvalidEntries() throws Exception {
        var local = new HashMap<>(SETTINGS);
        local.put(WatchOptions.CONNECTION, true);
        local.put("worker", 42);
        local.put("stagedWatchDigest", "local only");
        assertEquals(SETTINGS, BackupSettings.decode(BackupSettings.encode(local)));
        var wide = Map.of(WatchOptions.SPACING, WatchOptions.MAX_SPACING, "profile.Snow", "area,paper,39");
        assertEquals(wide, BackupSettings.decode(BackupSettings.encode(wide)));
        for (Map<String, ?> invalid : List.of(Map.of(WatchOptions.SPACING, WatchOptions.MAX_SPACING + 1),
                Map.of(WatchOptions.RUNNING_APPS, Set.of("")), Map.of(WatchOptions.AOD_MODE, "bad"),
                Map.of("profile.Snow", "area,paper,-1"), Map.of(AmbientStyle.KEY, "bad"))) {
            assertThrows(IOException.class, () -> BackupSettings.encode(invalid));
        }
        var unknown = new ByteArrayOutputStream();
        var data = new DataOutputStream(unknown);
        data.writeInt(1);
        data.writeUTF(WatchOptions.CONNECTION);
        data.writeBoolean(true);
        assertThrows(IOException.class, () -> BackupSettings.decode(unknown.toByteArray()));
    }

    @Test public void adaptiveMotionRetainsCompatibilityModeAndDefaultsOnForOlderBackups() throws Exception {
        var previous = BackupSettings.decode(BackupSettings.encode(SETTINGS));
        assertEquals(true, previous.getOrDefault(WatchOptions.ADAPTIVE_MOTION, WatchOptions.DEFAULT_ADAPTIVE_MOTION));
        var disabled = Map.of(WatchOptions.ADAPTIVE_MOTION, false);
        assertEquals(disabled, BackupSettings.decode(BackupSettings.encode(disabled)));
        assertThrows(IOException.class, () -> BackupSettings.encode(Map.of(WatchOptions.ADAPTIVE_MOTION, "false")));
    }

    @Test public void pixelGridAndLegacyProfilesSurviveBackupTogether() throws Exception {
        var settings = new HashMap<>(SETTINGS);
        settings.put(WatchOptions.GRID_COLOUR, 0xff123456);
        settings.put(WatchOptions.GRID_OPACITY, 0);
        var dark = new WatchOptions.DisplayProfile("nearest", "raw", 50, 0xff000000, 65);
        settings.put("profile.Dark", dark.encode());
        var restored = BackupSettings.decode(BackupSettings.encode(settings));
        assertEquals(settings, restored);
        assertEquals(dark, WatchOptions.DisplayProfile.parse((String) restored.get("profile.Dark")));
        assertEquals(new WatchOptions.DisplayProfile("area", "paper", 6, 0xff1e2121, 100),
                WatchOptions.DisplayProfile.parse((String) restored.get("profile.Snow")));
    }

    @Test public void invalidPixelGridSettingsCannotEnterABackup() {
        for (Map<String, ?> invalid : List.of(
                Map.of(WatchOptions.GRID_COLOUR, 0x7f123456), Map.of(WatchOptions.GRID_COLOUR, "red"),
                Map.of(WatchOptions.GRID_OPACITY, -1), Map.of(WatchOptions.GRID_OPACITY, 101),
                Map.of(WatchOptions.GRID_OPACITY, "50"), Map.of("profile.Snow", "area,paper,6,-1"),
                Map.of("profile.Snow", "area,paper,6,0,100"), Map.of("profile.Snow", "area,paper,6,-1,101"),
                Map.of("profile.Snow", "area,paper,6,-1,50,"))) {
            assertThrows(IOException.class, () -> BackupSettings.encode(invalid));
        }
    }

    @Test public void launcherPreferencesAreOptionalAndValidated() throws Exception {
        var older = Map.of(WatchOptions.TOUCH_ONLY, true);
        assertEquals(older, BackupSettings.decode(BackupSettings.encode(older)));
        assertEquals(WatchOptions.LAUNCHER_GRID, WatchOptions.DEFAULT_LAUNCHER_LAYOUT);
        assertTrue(WatchOptions.DEFAULT_FREQUENT_APPS);
        var current = Map.of(WatchOptions.LAUNCHER_LAYOUT, WatchOptions.LAUNCHER_GRID,
                WatchOptions.FREQUENT_APPS, true);
        assertEquals(current, BackupSettings.decode(BackupSettings.encode(current)));
        assertThrows(IOException.class, () -> BackupSettings.encode(Map.of(WatchOptions.LAUNCHER_LAYOUT, "other")));
        assertThrows(IOException.class, () -> BackupSettings.encode(Map.of(WatchOptions.LAUNCHER_LAYOUT, false)));
        assertThrows(IOException.class, () -> BackupSettings.encode(Map.of(WatchOptions.FREQUENT_APPS, "true")));
    }

    @Test public void alertSettingsRoundTripWithoutRecentSourcesOrDemoResults() throws Exception {
        var apps = new HashSet<String>();
        for (int index = 0; index < AlertOptions.MAX_APPS; index++) {
            apps.add("App " + index);
        }
        var settings = new HashMap<>(SETTINGS);
        settings.put(AlertOptions.MODE, AlertOptions.HYBRID);
        settings.put(AlertOptions.VIBRATION, AlertOptions.OFF);
        settings.put(AlertOptions.RAISE, false);
        settings.put(AlertOptions.DND, true);
        settings.put(AlertOptions.DISMISS, false);
        settings.put(AlertOptions.WEAR_APPS, apps);
        var local = new HashMap<>(settings);
        local.put(AlertOptions.RECENT, Set.of("Recent source"));
        local.put(AlertOptions.MESSAGE, "Demo result");
        local.put(AlertOptions.DEMO, true);
        assertEquals(settings, BackupSettings.decode(BackupSettings.encode(local)));
        apps.add("One more");
        assertThrows(IOException.class, () -> BackupSettings.encode(settings));
        var empty = Map.of(AlertOptions.WEAR_APPS, Set.of());
        assertEquals(empty, BackupSettings.decode(BackupSettings.encode(empty)));
    }

    @Test public void malformedAlertSettingsAreRejected() throws Exception {
        for (Map<String, ?> invalid : List.of(
                Map.of(AlertOptions.MODE, AlertOptions.OFF), Map.of(AlertOptions.VIBRATION, AlertOptions.HYBRID),
                Map.of(AlertOptions.RAISE, "true"), Map.of(AlertOptions.DISMISS, 1), Map.of(AlertOptions.DND, 0),
                Map.of(AlertOptions.WEAR_APPS, "Clock"), Map.of(AlertOptions.WEAR_APPS, Set.of(123)),
                Map.of(AlertOptions.WEAR_APPS, Set.of("Clock\nExtra")),
                Map.of(AlertOptions.WEAR_APPS, Set.of("界".repeat(14))))) {
            assertThrows(IOException.class, () -> BackupSettings.encode(invalid));
        }
        var bytes = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(bytes)) {
            data.writeInt(1);
            data.writeUTF(AlertOptions.WEAR_APPS);
            data.writeInt(2);
            data.writeUTF("Clock");
            data.writeUTF("Clock");
        }
        assertThrows(IOException.class, () -> BackupSettings.decode(bytes.toByteArray()));
    }

    @Test public void damagedOrIncompatibleArchiveCannotBeRestored() throws Exception {
        File archive = directory.newFile();
        File staging = directory.newFile();
        BackupArchive.write(archive, image(), KERNEL, TEMPLATE, BackupSettings.encode(SETTINGS));
        BackupWire.verify(archive);
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, TEMPLATE, TEMPLATE));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, KERNEL));
        assertEquals(0, staging.length());
        try (var data = new RandomAccessFile(archive, "rw")) {
            long length = data.length();
            data.seek(length);
            data.write(0);
            assertThrows(IOException.class, () -> BackupWire.verify(archive));
            data.setLength(length);
            data.seek(0);
            int first = data.read();
            data.seek(0);
            data.write(first ^ 1);
            assertThrows(IOException.class, () -> BackupWire.verify(archive));
            data.seek(0);
            data.write(first);
            data.setLength(length - 1);
            assertThrows(IOException.class, () -> BackupWire.verify(archive));
        }
    }

    @Test public void previewRestoreRequiresExplicitOptInForEachKernelAndIntactBackup() throws Exception {
        checkPreviewRestore(OLD_KERNEL, PREVIEW_55_KERNEL);
        checkPreviewRestore(PREVIEW_55_KERNEL, OLD_KERNEL);
        checkPreviewRestore(PREVIEW_63_KERNEL, PREVIEW_55_KERNEL);
        checkPreviewRestore(PREVIEW_65_KERNEL, PREVIEW_63_KERNEL);
        checkPreviewRestore(HEALTH_SYNC_KERNEL, PREVIEW_55_KERNEL);
    }

    private void checkPreviewRestore(String kernel, String otherKernel) throws Exception {
        File archive = directory.newFile(), staging = directory.newFile(), flash = image();
        BackupArchive.write(archive, flash, kernel, OLD_FLASH, BackupSettings.encode(SETTINGS));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH, otherKernel));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, TEMPLATE, kernel));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, "invalid", OLD_FLASH, kernel));
        assertEquals(0, staging.length());
        byte[] settings = BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH,
                OLD_KERNEL, PREVIEW_55_KERNEL, PREVIEW_63_KERNEL, PREVIEW_65_KERNEL, HEALTH_SYNC_KERNEL);
        assertEquals(SETTINGS, BackupSettings.decode(settings));
        assertEquals(UpdateWire.sha256(flash), UpdateWire.sha256(staging));
        try (var data = new RandomAccessFile(archive, "rw")) {
            int first = data.read();
            data.seek(0);
            data.write(first ^ 1);
        }
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH, kernel));
    }

    @Test public void migrationCannotAcceptOtherKernelsOrFlashTemplates() throws Exception {
        File archive = directory.newFile(), staging = directory.newFile(), flash = image();
        String unknown = "c".repeat(64);
        BackupArchive.write(archive, flash, unknown, OLD_FLASH, BackupSettings.encode(SETTINGS));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH, OLD_KERNEL));
        assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, OLD_FLASH, OLD_KERNEL, unknown));
        for (String kernel : List.of(OLD_KERNEL, PREVIEW_55_KERNEL, PREVIEW_63_KERNEL, PREVIEW_65_KERNEL, HEALTH_SYNC_KERNEL)) {
            BackupArchive.write(archive, flash, kernel, TEMPLATE, BackupSettings.encode(SETTINGS));
            assertThrows(IOException.class, () -> BackupArchive.extract(archive, staging, KERNEL, TEMPLATE, kernel));
        }
        assertEquals(0, staging.length());
    }

    @Test public void roundTripKeepsAllFlashAndSettings() throws Exception {
        var watch = new TestWatch();
        var archive = new File(directory.getRoot(), "backup.pwb");
        AtomicInteger progress = new AtomicInteger();
        exchange(watch, (input, output) -> BackupWire.backup(input, output, archive, progress::set));
        assertEquals(100, progress.getAndSet(0));
        assertTrue(archive.length() < BackupArchive.FLASH_BYTES);
        assertFalse(watch.committed);
        exchange(watch, (input, output) -> BackupWire.restore(input, output, archive, progress::set));
        assertEquals(100, progress.get());
        assertTrue(watch.committed);
        assertEquals(SETTINGS, watch.preferences);
        assertEquals(UpdateWire.sha256(watch.flash), UpdateWire.sha256(watch.staging));
    }

    @Test public void disconnectAfterValidationDoesNotCommit() throws Exception {
        var watch = new TestWatch();
        var backup = directory.newFile();
        watch.snapshot(backup);
        var phone = new ByteArrayOutputStream();
        byte[] success = {1, 1, 2};
        BackupWire.restore(new DataInputStream(new ByteArrayInputStream(success)),
                new DataOutputStream(phone), backup, null);
        var truncated = new DataInputStream(new ByteArrayInputStream(phone.toByteArray(), 0, phone.size() - 4));
        var replies = new DataOutputStream(new ByteArrayOutputStream());
        assertThrows(IOException.class, () -> BackupWire.serve(truncated, replies, directory.newFile(), watch));
        assertEquals(SETTINGS, watch.preferences);
        assertFalse(watch.committed);
    }

    @Test public void invalidOrInterruptedTransfersNeverReplaceSavedBackup() throws Exception {
        var archive = new File(directory.getRoot(), "backup.pwb");
        var request = new DataOutputStream(new ByteArrayOutputStream());
        for (int length : new int[] {-1, 100, BackupWire.MAX_BYTES + 1}) {
            var reply = new ByteArrayOutputStream();
            var watch = new DataOutputStream(reply);
            watch.writeByte(1);
            watch.writeInt(length);
            var input = new DataInputStream(new ByteArrayInputStream(reply.toByteArray()));
            assertThrows(IOException.class, () -> BackupWire.backup(input, request, archive, null));
            assertFalse(archive.exists());
        }
        Files.write(archive.toPath(), new byte[]{42});
        assertThrows(IOException.class, () -> BackupWire.backup(null, request, archive, null));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(archive.toPath()));
    }

    private final class TestWatch implements BackupWire.Watch {
        final File flash = image();
        final File staging = directory.newFile();
        Map<String, Object> preferences;
        boolean committed;

        TestWatch() throws IOException {}

        @Override public void snapshot(File target) throws IOException {
            BackupArchive.write(target, flash, KERNEL, TEMPLATE, BackupSettings.encode(SETTINGS));
        }

        @Override public void prepare(File source) throws IOException {
            preferences = BackupSettings.decode(BackupArchive.extract(source, staging, KERNEL, TEMPLATE));
        }

        @Override public void commit() {
            committed = true;
        }
    }

    private interface Transfer {
        void run(DataInputStream input, DataOutputStream output) throws IOException;
    }

    private void exchange(TestWatch watch, Transfer operation) throws Exception {
        try (var watchEnd = new PipedInputStream(128 * 1024);
             var phoneEnd = new PipedInputStream(128 * 1024);
             var requests = new DataOutputStream(new PipedOutputStream(watchEnd));
             var replies = new DataOutputStream(new PipedOutputStream(phoneEnd))) {
            FutureTask<Void> server = new FutureTask<>(() -> {
                try (replies) {
                    BackupWire.serve(new DataInputStream(watchEnd), replies, directory.newFile(), watch);
                }
                return null;
            });
            new Thread(server).start();
            operation.run(new DataInputStream(phoneEnd), requests);
            server.get(10, TimeUnit.SECONDS);
        }
    }
}
