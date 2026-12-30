package org.pebbleos.wear;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A durable link to the previous image stays until the settings transaction is committed. */
final class FlashRestore {
    private final Path flash;
    private final Path previous;

    interface Sync {
        void directory(Path path) throws IOException;
    }
    private final Sync sync;

    FlashRestore(Path directory, Sync sync) {
        this.sync = sync;
        flash = directory.resolve("flash.bin");
        previous = directory.resolve("flash.rollback");
    }

    interface Preferences {
        boolean commit();
        void revert();
    }

    void apply(Path staged, Preferences preferences) throws IOException {
        Files.createLink(previous, flash);
        boolean savingSettings = false;
        try {
            sync.directory(flash.getParent());
            replace(staged);
            savingSettings = true;
            if (!preferences.commit()) {
                throw new IOException("Could not save watch settings.");
            }
        } catch (IOException | RuntimeException failure) {
            try {
                if (savingSettings) {
                    preferences.revert();
                }
            } finally {
                recover(false);
            }
            throw failure;
        }
    }

    void recover(boolean committed) throws IOException {
        if (Files.exists(previous)) {
            if (!committed) {
                replace(previous);
            }
            Files.deleteIfExists(previous);
            sync.directory(flash.getParent());
        }
    }

    private void replace(Path image) throws IOException {
        Files.move(image, flash, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        sync.directory(flash.getParent());
    }
}
