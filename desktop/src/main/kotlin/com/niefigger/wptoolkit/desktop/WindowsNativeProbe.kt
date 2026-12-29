package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.warp.MasqueTrace
import kotlinx.coroutines.currentCoroutineContext
import com.niefigger.wptoolkit.generator.proton.ProtonDiagnostics
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Private one-shot helper: no listener, credential files, or shell arguments. */
internal class WindowsNativeProbe(private val executable: Path) {
    companion object {
        fun locate(): WindowsNativeProbe? {
            val launcher = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() } ?: return null
            val path = Path.of(launcher).toAbsolutePath().parent.resolve("app/nf-probe.exe")
            return if (Files.isRegularFile(path)) WindowsNativeProbe(path) else null
        }
        internal fun parseResponse(text: String): Int {
            val match = Regex("WP_NF_PROBE_V1 ([1-9][0-9]{0,5})\\r?\\n").matchEntire(text)
                ?: error("Invalid native probe response")
            return match.groupValues[1].toInt().also { require(it <= 30000) }
        }
    }
    private val gate = Mutex()
    suspend fun probe(config: String): Int = gate.withLock {
        val bytes = config.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..262144)
        try {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    ensureActive()
                    val trace = currentCoroutineContext()[MasqueTrace]
                    val process = ProcessBuilder(executable.toString())
                        .apply { if (trace != null) environment()["WP_NF_DIAGNOSTICS"] = "2" }
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                    // Cancellation or timeout kills the helper even during blocked pipe IO.
                    val watchdog = launch(start = CoroutineStart.UNDISPATCHED) {
                        try { delay(35000) } finally {
                            if (process.isAlive) process.destroyForcibly()
                        }
                    }
                    try {
                        process.outputStream.use { it.write(bytes) }
                        if (!process.waitFor(35, TimeUnit.SECONDS)) throw ProtonDiagnostics.NativeFailure(ProtonDiagnostics.Code.TIMEOUT)
                        val response = process.inputStream.use { it.readNBytes(353) }
                        ensureActive()
                        check(response.size <= 352)
                        val text = response.toString(Charsets.US_ASCII)
                        if (process.exitValue() != 0) {
                            val code = Regex("WP_NF_PROBE_V1 ERR ([A-Z_]+)\\r?\\n").matchEntire(text)?.groupValues?.get(1)
                            throw ProtonDiagnostics.NativeFailure(if (code == null) ProtonDiagnostics.Code.PROCESS_FAILURE else ProtonDiagnostics.nativeCode(code))
                        }
                        val first = text.substringBefore('\n')
                        if (trace == null || first.length + 1 >= text.length) parseResponse(text)
                        else {
                            val latency = parseResponse(first + "\n")
                            val second = text.substringAfter('\n').removeSuffix("\n").removeSuffix("\r")
                            if (second.startsWith("WP_NF_PROBE_V2 ")) trace.accept(second.substringAfter(' '))
                            latency
                        }
                    } finally {
                        watchdog.cancel()
                        if (process.isAlive) process.destroyForcibly()
                        withContext(NonCancellable + Dispatchers.IO) {
                            process.waitFor(5, TimeUnit.SECONDS)
                            runCatching { process.inputStream.close() }
                            runCatching { process.outputStream.close() }
                            runCatching { process.errorStream.close() }
                        }
                    }
                }
            }
        } finally { bytes.fill(0) }
    }
}
