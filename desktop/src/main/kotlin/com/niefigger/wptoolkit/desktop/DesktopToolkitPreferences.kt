package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.common.ToolkitPreferences
import java.nio.file.Files
import java.nio.file.Path

internal class DesktopToolkitPreferences(private val directory: Path) {
    private val path = directory.resolve("toolkit-preferences.json")
    fun read(): ToolkitPreferences = ToolkitPreferences.decode(runCatching {
        if (!Files.isRegularFile(path)) null else Files.newInputStream(path).use {
            val bytes = it.readNBytes(ToolkitPreferences.MAX_BYTES + 1)
            if (bytes.size > ToolkitPreferences.MAX_BYTES) null else String(bytes, Charsets.UTF_8)
        }
    }.getOrNull())
    fun save(value: ToolkitPreferences): Boolean = runCatching {
        Files.createDirectories(directory)
        WindowsExportWriter.write(path, value.normalized().encode(), replace = true)
    }.isSuccess
}
