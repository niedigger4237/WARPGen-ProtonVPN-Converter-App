package com.niefigger.wptoolkit.desktop

import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

// Ask Windows Network List Manager for an opaque network GUID only. Multiple
// connections (including VPN), virtual adapters and unavailable APIs disable reuse.
internal fun windowsPhysicalNetwork(): UUID? = runCatching {
    val root = System.getenv("SystemRoot") ?: return null
    val shell = Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    if (!shell.isAbsolute) return null
    val script = """
        ${'$'}ErrorActionPreference = 'Stop'
        ${'$'}manager = [Activator]::CreateInstance([Type]::GetTypeFromCLSID([Guid]'DCB00C01-570F-4A9B-8D69-199FDBA5723B'))
        ${'$'}connections = @(${'$'}manager.GetNetworkConnections() | Where-Object { ${'$'}_.IsConnected })
        if (${'$'}connections.Count -ne 1) { exit 1 }
        ${'$'}adapter = ${'$'}connections[0].GetAdapterId()
        ${'$'}physical = @(Get-NetAdapter -Physical | Where-Object { ${'$'}_.InterfaceGuid -eq ${'$'}adapter })
        if (${'$'}physical.Count -ne 1) { exit 1 }
        [Console]::Write(${'$'}connections[0].GetNetwork().GetNetworkId().ToString())
    """.trimIndent()
    val process = ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command", script)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        process.outputStream.close()
        process.inputStream.use { input ->
            if (!process.waitFor(4, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            val value = input.readNBytes(37).toString(Charsets.US_ASCII)
            if (value.length != 36) return null
            UUID.fromString(value).takeUnless { it == UUID(0, 0) }
        }
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}.getOrNull()
