package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.warp.MasqueTrace
import kotlinx.coroutines.currentCoroutineContext
import com.niefigger.wptoolkit.nativecore.nfprobeliteapi.Nfprobeliteapi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Explicit experimental Lite binding. No fallback to the ordinary probe. Keep the admission slot until native cleanup returns. */
internal object AndroidNativeProbe {
    private val gate = Mutex()

    fun create(): (suspend (String) -> Int)? =
        try {
            if (Nfprobeliteapi.version() == "WP_NF_PROBE_V1") ({ config: String -> probe(config) })
            else null
        } catch (_: LinkageError) { null }
        catch (_: Exception) { null }

    private suspend fun probe(config: String): Int = gate.withLock {
        require(config.toByteArray(Charsets.UTF_8).size in 1..262144)
        coroutineScope {
            val session = Nfprobeliteapi.newSession()
            val canceller = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() }
                finally { session.cancel() }
            }
            try {
                val ms = try { withContext(Dispatchers.IO) { session.run(config) } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { throw ProtonDiagnostics.NativeFailure(ProtonDiagnostics.nativeCode(e.message)) }
                ensureActive()
                require(ms in 1L..30000L)
                currentCoroutineContext()[MasqueTrace]?.let { trace ->
                    try { trace.accept(session.diagnostics()) } catch (_: NoSuchMethodError) { /* V1 */ }
                }
                ms.toInt()
            } finally {
                withContext(NonCancellable) {
                    session.cancel()
                    canceller.cancel()
                    canceller.join()
                }
            }
        }
    }
}
