package com.niefigger.wptoolkit.generator.warp

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** DPAPI current-user scope; not part of the portable settings directory. */
internal class WindowsWarpAccountStore(private val path: Path = defaultPath()) : WarpAccountStore {
    // Unknown accessibility is not equivalent to absence: fail closed on load.
    override fun exists(): Boolean = !Files.notExists(path, LinkOption.NOFOLLOW_LINKS)

    @Synchronized
    override fun load(): WarpRegistration.Account? {
        if (!exists()) return null
        try {
            check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            val blob = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { WarpAccountBlob.read(it, 1) }
            val clear = Crypt32Util.cryptUnprotectData(blob, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
            try { return WarpAccountCodec.decode(clear) } finally { clear.fill(0) }
        } catch (_: LinkageError) {
            throw IllegalStateException("Windows credential protection is unavailable")
        } catch (_: Exception) {
            throw IllegalStateException("Cannot read saved WARP account. Clear it before registering again.")
        }
    }

    @Synchronized
    override fun save(account: WarpRegistration.Account) {
        val clear = WarpAccountCodec.encode(account)
        try {
            val blob = Crypt32Util.cryptProtectData(clear, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN)
            check(blob.size <= WarpAccountCodec.MAX_ENCRYPTED_SIZE)
            Files.createDirectories(path.parent)
            check(!exists() || Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            val temp = Files.createTempFile(path.parent, ".warp-", ".tmp")
            try {
                Files.write(temp, blob, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { Files.deleteIfExists(temp) }
        } catch (_: LinkageError) {
            throw IllegalStateException("Windows credential protection is unavailable")
        } catch (_: Exception) {
            throw IllegalStateException("Cannot save encrypted WARP account")
        } finally { clear.fill(0) }
    }

    @Synchronized
    override fun clear() {
        try { Files.deleteIfExists(path) } catch (_: Exception) {
            throw IllegalStateException("Cannot clear saved WARP account")
        }
    }

    companion object {
        private fun defaultPath(): Path {
            val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            val base = if (local != null) Path.of(local) else
                Path.of(System.getProperty("user.home"), "AppData", "Local")
            return base.resolve("WPToolkit").resolve("warp-wireguard.v1.dpapi")
        }
    }
}
