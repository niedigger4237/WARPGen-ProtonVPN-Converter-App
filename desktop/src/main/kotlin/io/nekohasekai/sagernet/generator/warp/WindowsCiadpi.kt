package io.nekohasekai.sagernet.generator.warp

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal enum class WindowsDpiBackend(val label: String) {
    ORIGINAL("Original ciadpi (EXE)"), DLL("Original ciadpi (DLL, experimental)"), JNI("Native JNI (private stream)");
    companion object {
        fun parse(value: String) = entries.firstOrNull { it.name == value } ?: ORIGINAL
    }
}

/** A/B transport seam. TLS, request validation, and registration logic remain shared. */
internal interface WindowsDpiSession : Closeable {
    val proxy: Proxy
    val privateEngine: WindowsByeDpi? get() = null
    fun status(): String
    companion object {
        fun open(backend: WindowsDpiBackend, strategy: DpiStrategySelector.Strategy, log: (String) -> Unit): WindowsDpiSession =
            when (backend) {
                WindowsDpiBackend.ORIGINAL -> WindowsCiadpi.open(strategy, log)
                WindowsDpiBackend.DLL -> WindowsCiadpiDll.open(strategy, log)
                WindowsDpiBackend.JNI -> object : WindowsDpiSession {
                    override val privateEngine = WindowsByeDpi.open(strategy)
                    override val proxy = Proxy.NO_PROXY
                    override fun status() = privateEngine.status()
                    override fun close() = privateEngine.close()
                }
            }
    }
}

/** Original executable, no shell, service installation or system proxy changes.
 * The listener is loopback-only and exists only during the current strategy.
 * The native validator restricts strategy options before starting upstream. */
internal class WindowsCiadpi private constructor(
    private val process: Process,
    internal val port: Int,
    private val hook: Thread
) : WindowsDpiSession {
    override val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(loopback, port))
    override fun status(): String = if (process.isAlive) "ciadpi-running" else "ciadpi-exited code=${process.exitValue()}"

    override fun close() {
        try { stop(process) }
        finally { runCatching { Runtime.getRuntime().removeShutdownHook(hook) } }
    }

    companion object {
        private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        fun requireExecutable(): Path {
            val path = System.getProperty("warp.ciadpi.executable")?.let { Path.of(it) }
                ?: System.getProperty("jpackage.app-path")?.let { Path.of(it).toAbsolutePath().parent.resolve("app/ciadpi.exe") }
                ?: Path.of("build/ciadpi/ciadpi.exe")
            if (!Files.isRegularFile(path)) throw IOException("Bundled original ciadpi.exe missing")
            return path.toAbsolutePath()
        }

        private fun stop(process: Process) {
            if (!process.isAlive) return
            process.destroy()
            try {
                if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    if (!process.waitFor(2, TimeUnit.SECONDS)) throw IOException("ciadpi did not stop")
                }
            } catch (e: InterruptedException) {
                process.destroyForcibly()
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while stopping ciadpi", e)
            }
        }

        fun open(strategy: DpiStrategySelector.Strategy, log: (String) -> Unit): WindowsCiadpi {
            if (strategy.arguments.isNotEmpty()) {
                WindowsByeDpi.validate(strategy.arguments)?.let { throw IOException("Unsupported strategy: $it") }
            }
            val exe = requireExecutable()
            // The port is chosen by the OS. Releasing the reservation before
            // launch is necessary for the unmodified upstream listener.
            // If a bind/startup fails, no request is sent to WARP.
            val port = ServerSocket(0, 1, loopback).use { it.localPort }
            val args = strategy.arguments.map { it.replace("{sni}", "google.com") }
            val process = ProcessBuilder(listOf(exe.toString(), "--ip", "127.0.0.1", "--port", port.toString(), "--no-udp") + args)
                .directory(exe.parent.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            val hook = Thread({ runCatching { stop(process) } }, "ciadpi-stop")
            try {
                Runtime.getRuntime().addShutdownHook(hook)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                while (System.nanoTime() < deadline && process.isAlive) {
                    val ready = runCatching {
                        Socket(Proxy.NO_PROXY).use { socket ->
                            socket.connect(InetSocketAddress(loopback, port), 200)
                            socket.soTimeout = 200
                            socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                            socket.getInputStream().read() == 5 && socket.getInputStream().read() == 0
                        }
                    }.getOrDefault(false)
                    if (ready && process.isAlive) {
                        log("Original ciadpi ready; pid=${process.pid()}; loopback port=$port")
                        return WindowsCiadpi(process, port, hook)
                    }
                    Thread.sleep(50)
                }
                throw IOException("Original ciadpi failed to start or accept SOCKS5")
            } catch (e: Throwable) {
                try { stop(process) }
                finally { runCatching { Runtime.getRuntime().removeShutdownHook(hook) } }
                throw e
            }
        }
    }
}
