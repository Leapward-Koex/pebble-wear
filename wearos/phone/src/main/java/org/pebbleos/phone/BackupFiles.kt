package org.pebbleos.phone

import org.pebbleos.bridge.BackupWire
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal enum class BackupSlot(val label: String) {
    MANUAL("Manual backup"), UPDATE("Before update"), IMPORT("Imported backup")
}

internal data class BackupItem(val slot: BackupSlot, val file: File, val saved: Long, val bytes: Long)

internal class BackupFiles(root: File, node: String) {
    private val directory = File(root, "backups/" + MessageDigest.getInstance("SHA-256")
        .digest(node.toByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })

    private fun file(slot: BackupSlot) = File(directory, slot.name.lowercase() + ".pwb")

    fun items() = BackupSlot.entries.mapNotNull { slot ->
        val stored = file(slot)
        if (stored.isFile) {
            BackupItem(slot, stored, stored.lastModified(), stored.length())
        } else {
            null
        }
    }.sortedByDescending { it.saved }

    fun prepare(): File {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Backup storage unavailable")
        }
        val temporary = File.createTempFile("incoming", ".part", directory)
        if (!temporary.delete()) {
            throw IOException("Cannot open temporary file")
        }
        return temporary
    }

    fun commit(temporary: File, slot: BackupSlot) {
        require(temporary.parentFile == directory && temporary.extension == "part")
        BackupWire.verify(temporary)
        Files.move(temporary.toPath(), file(slot).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun importBackup(source: InputStream) {
        val temporary = prepare()
        try {
            FileOutputStream(temporary).use { destination ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = source.read(buffer)
                    if (count < 0) {
                        break
                    }
                    total += count
                    if (total > BackupWire.MAX_BYTES) {
                        throw IOException("Backup is too large")
                    }
                    destination.write(buffer, 0, count)
                }
                destination.fd.sync()
            }
            commit(temporary, BackupSlot.IMPORT)
        } finally {
            temporary.delete()
        }
    }
}
