package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.warp.MasqueNetwork
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

// Ask Windows Network List Manager for an opaque network GUID only. Multiple
// connections (including VPN), virtual adapters and unavailable APIs disable reuse.
internal fun windowsPhysicalNetwork(): UUID? = physicalSnapshot(false)?.first
internal fun windowsMasqueNetwork(): MasqueNetwork? = physicalSnapshot(true)?.second

private fun physicalSnapshot(routes: Boolean): Pair<UUID, MasqueNetwork?>? = runCatching {
    val root = System.getenv("SystemRoot") ?: return null
    val shell = Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    if (!shell.isAbsolute) return null
    val topology = if (!routes) "" else """
        ${'$'}index = ${'$'}physical[0].ifIndex
        ${'$'}paths = @(Get-NetRoute -InterfaceIndex ${'$'}index -PolicyStore ActiveStore |
            Where-Object { ${'$'}_.DestinationPrefix -in '0.0.0.0/0','::/0' } |
            ForEach-Object { "${'$'}(${'$'}_.DestinationPrefix),${'$'}(${'$'}_.NextHop),${'$'}(${'$'}_.RouteMetric),${'$'}(${'$'}_.InterfaceMetric)" })
        if (${'$'}paths.Count -lt 1 -or ${'$'}paths.Count -gt 12) { exit 1 }
        [Console]::Write("|${'$'}adapter|" + (${'$'}paths -join '|'))
    """.trimIndent()
    val script = """
        ${'$'}ErrorActionPreference = 'Stop'
        ${'$'}manager = [Activator]::CreateInstance([Type]::GetTypeFromCLSID([Guid]'DCB00C01-570F-4A9B-8D69-199FDBA5723B'))
        ${'$'}connections = @(${'$'}manager.GetNetworkConnections() | Where-Object { ${'$'}_.IsConnected })
        if (${'$'}connections.Count -ne 1) { exit 1 }
        ${'$'}adapter = ${'$'}connections[0].GetAdapterId()
        ${'$'}physical = @(Get-NetAdapter -Physical | Where-Object { ${'$'}_.InterfaceGuid -eq ${'$'}adapter })
        if (${'$'}physical.Count -ne 1) { exit 1 }
        [Console]::Write(${'$'}connections[0].GetNetwork().GetNetworkId().ToString())
        $topology
    """.trimIndent()
    val process = ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command", script)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        process.outputStream.close()
        process.inputStream.use { input ->
            if (!process.waitFor(4, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            val parts = input.readNBytes(2049).toString(Charsets.US_ASCII).split('|')
            val id = parts.first().takeIf { it.length == 36 }?.let(UUID::fromString)
                ?.takeUnless { it == UUID(0, 0) } ?: return null
            if (!routes) return if (parts.size == 1) id to null else null
            if (parts.size !in 3..14) return null
            val paths = parts.drop(2)
            val adapter = UUID.fromString(parts[1])
            id to MasqueNetwork.capture(adapter.toString(), "windows", id.toString(),
                paths.any { it.startsWith("0.0.0.0/0,") }, paths.any { it.startsWith("::/0,") },
                paths + adapter.toString())
        }
    } finally {
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(1, TimeUnit.SECONDS)
        }
    }
}.getOrNull()
