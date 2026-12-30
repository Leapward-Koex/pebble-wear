package org.pebbleos.wear;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class FlashRestoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void interruptedRestoreUsesThePreferenceCommitAsItsDecision() throws Exception {
        for (boolean committed : new boolean[]{false, true}) {
            Path folder = temporary.newFolder().toPath();
            Path original = folder.resolve("flash.bin");
            Path rollback = folder.resolve("flash.rollback");
            Files.write(original, new byte[]{1});
            Files.createLink(rollback, original);
            Files.move(Files.write(folder.resolve("staged"), new byte[]{2}), original,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            var restore = new FlashRestore(folder, ignored -> {});
            restore.recover(committed);
            restore.recover(committed);
            assertEquals(committed ? 2 : 1, Files.readAllBytes(original)[0]);
            assertFalse(Files.exists(rollback));
        }
    }

    @Test public void cannotCommitIfTheDirectoryCouldNotBeSynced() throws Exception {
        Path folder = temporary.getRoot().toPath();
        Path original = Files.write(folder.resolve("flash.bin"), new byte[]{1});
        Path staged = Files.write(folder.resolve("staged"), new byte[]{2});
        AtomicBoolean synced = new AtomicBoolean();
        var restore = new FlashRestore(folder, ignored -> {
            if (!synced.getAndSet(true)) {
                throw new IOException("Unable to sync");
            }
        });
        assertThrows(IOException.class, () -> restore.apply(staged, new FlashRestore.Preferences() {
            @Override public boolean commit() {
                throw new AssertionError();
            }
            @Override public void revert() {
                throw new AssertionError();
            }
        }));
        assertEquals(1, Files.readAllBytes(original)[0]);
        assertFalse(Files.exists(folder.resolve("flash.rollback")));
    }

    @Test public void settingsFailureRestoresPreviousFlash() throws Exception {
        Path folder = temporary.getRoot().toPath();
        Path original = Files.write(folder.resolve("flash.bin"), new byte[]{1});
        Path staged = Files.write(folder.resolve("staged"), new byte[]{2});
        AtomicBoolean reverted = new AtomicBoolean();
        var restore = new FlashRestore(folder, ignored -> {});
        assertThrows(IOException.class, () -> restore.apply(staged, new FlashRestore.Preferences() {
            @Override public boolean commit() {
                return false;
            }
            @Override public void revert() {
                reverted.set(true);
            }
        }));
        assertTrue(reverted.get());
        assertEquals(1, Files.readAllBytes(original)[0]);
        assertFalse(Files.exists(folder.resolve("flash.rollback")));
    }
}
