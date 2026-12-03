package com.niefigger.wptoolkit.desktop

import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsExportWriterTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun singleExportReplacesCompleteContentAndRemovesTemporaryFile() {
        val directory = temp.root.toPath()
        val target = directory.resolve("test.conf")
        Files.writeString(target, "old configuration")
        WindowsExportWriter.write(target, "new configuration", replace = true)
        assertEquals("new configuration", Files.readString(target))
        assertEquals(listOf("test.conf"), directory.toFile().list()!!.toList())
    }

    @Test fun batchExportNeverOverwritesExistingFile() {
        val target = temp.root.toPath().resolve("test.conf")
        WindowsExportWriter.write(target, "first", replace = false)
        assertThrows(FileAlreadyExistsException::class.java) {
            WindowsExportWriter.write(target, "second", replace = false)
        }
        assertEquals("first", Files.readString(target))
    }

    @Test fun refusesToReplaceDirectory() {
        val directory = temp.newFolder("target").toPath()
        val original = directory.resolve("existing.conf")
        Files.writeString(original, "existing")
        assertThrows(IllegalArgumentException::class.java) {
            WindowsExportWriter.write(directory, "new", replace = true)
        }
        assertEquals("existing", Files.readString(original))
    }
}
