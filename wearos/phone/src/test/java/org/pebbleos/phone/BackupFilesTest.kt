package org.pebbleos.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.pebbleos.bridge.BackupArchive
import org.pebbleos.bridge.BackupSettings
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class BackupFilesTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun snapshot(files: BackupFiles): File {
        val flash = temporary.newFile()
        RandomAccessFile(flash, "rw").use { storage ->
            storage.setLength(BackupArchive.FLASH_BYTES.toLong())
            storage.writeUTF("Current watchface")
        }
        val archive = files.prepare()
        BackupArchive.write(archive, flash, "1".repeat(64), "2".repeat(64), BackupSettings.encode(emptyMap<String, Any>()))
        return archive
    }

    @Test
    fun userAndAutomaticCopiesAreIndependentPerWatch() {
        val files = BackupFiles(temporary.root, "node/first")
        val manual = snapshot(files)
        val source = manual.readBytes()
        files.commit(manual, BackupSlot.MANUAL)
        files.commit(snapshot(files), BackupSlot.UPDATE)
        files.importBackup(source.inputStream())
        assertEquals(BackupSlot.entries.toSet(), files.items().map { it.slot }.toSet())
        assertTrue(BackupFiles(temporary.root, "node/second").items().isEmpty())
        val current = files.items().single { it.slot == BackupSlot.MANUAL }
        assertArrayEquals(source, current.file.readBytes())
        assertFalse(manual.exists())
    }

    @Test
    fun brokenImportCannotReplaceVerifiedBackupOrLeavePartialFiles() {
        val files = BackupFiles(temporary.root, "watch")
        val snapshot = snapshot(files)
        val source = snapshot.readBytes()
        snapshot.delete()
        files.importBackup(source.inputStream())
        val item = files.items().single()
        assertThrows(IOException::class.java) { files.importBackup(source.copyOf(32).inputStream()) }
        val corrupt = source.copyOf()
        corrupt[0] = corrupt[0].inc()
        assertThrows(IOException::class.java) { files.importBackup(corrupt.inputStream()) }
        assertArrayEquals(source, item.file.readBytes())
        assertEquals(listOf(item.file), item.file.parentFile!!.listFiles()!!.toList())
    }
}
