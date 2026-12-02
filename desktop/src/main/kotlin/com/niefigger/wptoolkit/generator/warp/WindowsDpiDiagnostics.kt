package com.niefigger.wptoolkit.generator.warp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant

/** Per-attempt diagnostics: never write request bodies, headers, tokens or keys. */
internal class WindowsDpiDiagnostics(private val file: Path) {
    init {
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, "", StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
        }
    }
    @Synchronized fun write(message: String) {
        runCatching {
            Files.writeString(file, "${Instant.now()} ${message.replace('\n', ' ').replace('\r', ' ')}\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }
}
