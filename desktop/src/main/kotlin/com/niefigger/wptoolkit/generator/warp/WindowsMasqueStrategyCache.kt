package com.niefigger.wptoolkit.generator.warp

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinCrypt
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** DPAPI for the current user, never in the portable application directory. */
internal fun windowsMasqueCache(path: Path = WindowsMasqueAccountStore.defaultPath()
    .resolveSibling("warp-masque-strategies.v1.dpapi")) =
    MasqueStrategyCache(path.toFile(), object : MasqueProtection {
        override fun seal(data: ByteArray): ByteArray =
            Crypt32Util.cryptProtectData(data, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)

        override fun open(blob: ByteArray): ByteArray = try {
            Crypt32Util.cryptUnprotectData(blob, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
        } catch (_: Win32Exception) {
            throw CorruptMasqueCache()
        }
    }, install = { temp, target ->
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    })
