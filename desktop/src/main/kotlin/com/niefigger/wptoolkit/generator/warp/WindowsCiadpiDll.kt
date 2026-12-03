package com.niefigger.wptoolkit.generator.warp

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Only lifecycle crosses JNI; OkHttp uses the original SOCKS5 listener. */
internal class WindowsCiadpiDll private constructor(internal val port: Int) : WindowsDpiSession {
    override val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(loopback, port))
    @Volatile private var closed = false

    override fun status(): String = synchronized(lifecycle) {
        when {
            closed -> "ciadpi-dll-stopped"
            poisoned -> "ciadpi-dll-stop-failed"
            nativeRunning() -> "ciadpi-dll-running"
            else -> "ciadpi-dll-worker-ended"
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        synchronized(lifecycle) {
            if (nativeStop() != 0) {
                poisoned = true
                throw IOException("ciadpi DLL failed to stop; restart WP Toolkit before using the DLL again")
            }
            closed = true
        }
    }

    companion object {
        private val lifecycle = Any()
        private var poisoned = false
        private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        // A packaged launcher always uses its bundled library. The test
        // override and development fallback apply only outside jpackage.
        internal fun libraryPath(appPath: String?, testOverride: String?, workingDirectory: Path): Path {
            if (!appPath.isNullOrBlank()) {
                return Path.of(appPath).toAbsolutePath().normalize().parent.resolve("app/ciadpi.dll")
            }
            val developmentPath = testOverride?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                ?: Path.of("build/ciadpi/ciadpi.dll")
            return workingDirectory.toAbsolutePath().resolve(developmentPath).normalize()
        }

        private val loaded by lazy {
            val path = libraryPath(System.getProperty("jpackage.app-path"),
                System.getProperty("warp.ciadpi.library"), Path.of("")).toAbsolutePath()
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                throw IOException("Bundled ciadpi DLL missing or not a regular file")
            try { System.load(path.toString()) }
            catch (e: UnsatisfiedLinkError) { throw IOException("Unable to load ciadpi DLL", e) }
            true
        }

        fun ensureLoaded() { check(loaded) }

        // Both bundled and custom options are checked by the native allowlist.
        fun supports(strategy: DpiStrategySelector.Strategy): Boolean {
            ensureLoaded()
            return nativeSupports(strategy.arguments.toTypedArray())
        }

        fun validate(arguments: List<String>): String? = synchronized(lifecycle) {
            ensureLoaded()
            if (poisoned) return@synchronized "Restart WP Toolkit after the DLL stop timeout."
            when (nativeValidate(arguments.toTypedArray())) {
                0 -> null
                -2 -> "Stop the current generation before validating a DLL strategy."
                else -> "Invalid or unsupported original ciadpi DLL arguments."
            }
        }

        fun open(strategy: DpiStrategySelector.Strategy, log: (String) -> Unit): WindowsCiadpiDll =
            synchronized(lifecycle) {
                if (poisoned) throw IllegalStateException("Restart WP Toolkit after the DLL stop timeout")
                if (!supports(strategy)) throw IOException("Unsupported ciadpi DLL strategy")
                val port = nativeStart(strategy.arguments.toTypedArray())
                if (port !in 1..65535) throw IOException("Original ciadpi DLL initialization failed")
                val session = WindowsCiadpiDll(port)
                if (!nativeRunning()) {
                    session.close()
                    throw IOException("Original ciadpi DLL worker exited during startup")
                }
                try {
                    log("Original ciadpi DLL ready; loopback port=$port")
                    session
                } catch (e: Throwable) {
                    session.close()
                    throw e
                }
            }

        @JvmStatic private external fun nativeStart(args: Array<String>): Int
        @JvmStatic private external fun nativeSupports(args: Array<String>): Boolean
        @JvmStatic private external fun nativeValidate(args: Array<String>): Int
        @JvmStatic private external fun nativeStop(): Int
        @JvmStatic private external fun nativeRunning(): Boolean
    }
}
