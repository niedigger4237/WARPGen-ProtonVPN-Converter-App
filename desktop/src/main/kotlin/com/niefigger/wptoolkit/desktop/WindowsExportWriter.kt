package com.niefigger.wptoolkit.desktop

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** Single exports replace only after a complete write; batch exports never overwrite. */
internal object WindowsExportWriter {
    fun write(target: Path, text: String, replace: Boolean) {
        val path = target.toAbsolutePath()
        val bytes = text.toByteArray(Charsets.UTF_8)
        try {
            if (replace) replaceFile(path, bytes)
            else createFile(path, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun replaceFile(path: Path, bytes: ByteArray) {
        require(!Files.exists(path, LinkOption.NOFOLLOW_LINKS) ||
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Destination is not a regular file" }
        val temp = Files.createTempFile(path.parent, ".wptoolkit-", ".tmp")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun createFile(path: Path, bytes: ByteArray) {
        val stream = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        try {
            stream.use { it.write(bytes) }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(path) }
            throw e
        }
    }
}
