package io.nekohasekai.sagernet.generator.warp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import org.json.JSONObject
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class WindowsDpiTransport(private val store: WindowsDpiSettings) {
    private companion object {
        val registrationLock = Mutex()
    }

    suspend fun register(
        progress: (Int, Int, DpiStrategySelector.Strategy) -> Unit
    ): WarpRegistration.Account = registrationLock.withLock {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val calls = RegistrationCalls()
                continuation.invokeOnCancellation { calls.cancel() }
                try {
                    continuation.resume(register(calls, progress))
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }
    }

    private fun register(
        calls: RegistrationCalls,
        progress: (Int, Int, DpiStrategySelector.Strategy) -> Unit
    ): WarpRegistration.Account {
        val settings = store.settings()
        val log = WindowsDpiDiagnostics(store.diagnosticPath)
        val candidates = store.available(settings)
        val httpMode = store.httpMode()
        val tlsMode = store.tlsMode()
        val backend = store.backend()
        log.write("Start: backend=${backend.name}, strategies=${candidates.size}, timeout=${settings.timeout}s, protocol=${httpMode.name}, encoding=okhttp-auto-gzip, fake-sni-placeholder=google.com, complete-body-check=true, probe-attempts=2")
        try {
            val tls = WindowsDpiTls.select(tlsMode, httpMode, log::write)
            if (backend == WindowsDpiBackend.ORIGINAL) WindowsCiadpi.requireExecutable()
            if (backend == WindowsDpiBackend.DLL) WindowsCiadpiDll.ensureLoaded()
            val recentFailures = store.recentFailures()
            val validated = candidates.mapNotNull { original ->
                calls.checkCancelled()
                val strategy = WindowsDpiCompatibility.adapt(original)
                if (strategy.arguments != original.arguments) {
                    log.write("Adapted strategy ${original.id}: removed unsupported Linux-only flags")
                }
                val error = when {
                    backend == WindowsDpiBackend.DLL && !WindowsCiadpiDll.supports(strategy) -> "Experimental DLL: unsupported or out-of-range options"
                    backend == WindowsDpiBackend.DLL && strategy.id.startsWith("custom-") -> WindowsCiadpiDll.validate(strategy.arguments)
                    strategy.arguments.isEmpty() || backend == WindowsDpiBackend.DLL -> null
                    else -> WindowsByeDpi.validate(strategy.arguments)
                }
                if (error != null) log.write("Skipped incompatible strategy ${strategy.id}: ${error.take(180)}")
                if (error == null) strategy else null
            }.distinctBy { it.id }
            val compatible = WindowsDpiSelection.order(validated, store.preferred(settings), recentFailures)
            log.write("Compatible strategies=${compatible.size}/${candidates.size}; recent registration failures=${recentFailures.size}")
            if (backend == WindowsDpiBackend.DLL && compatible.isEmpty()) throw IOException("Enable a compatible catalog strategy, or select Original ciadpi (EXE).")
            var offset = 0
            var safeFailures = 0
            while (offset < compatible.size) {
                var checked = 0
                try {
                    return DpiStrategySelector.withWorkingStrategy(
                        compatible.drop(offset), null,
                        { strategy ->
                            val engine = try { WindowsDpiSession.open(backend, strategy, log::write) } catch (e: IOException) {
                                log.write("Initialization failed: ${e.message.orEmpty().take(180)}")
                                throw e
                            }
                            try {
                                ApiSession(engine, calls, settings.timeout, log, tls, httpMode)
                            } catch (failure: Throwable) {
                                engine.close()
                                throw failure
                            }
                        },
                        calls::checkCancelled, { index, _, strategy ->
                            checked = index
                            log.write("Strategy ${offset + index}/${compatible.size}: ${strategy.id}; recent_failure=${strategy.id in recentFailures}")
                            progress(offset + index, compatible.size, strategy)
                        },
                        ApiSession::probe
                    ) { match, api ->
                        val result = try {
                            WarpRegistration.register(api::request)
                        } catch (e: IOException) {
                            if (!api.postStarted) throw SafeBeforePostFailure(e)
                            val original = candidates.first { it.id == match.strategy.id }
                            val saved = store.recordFailure(original, settings, tlsMode, httpMode, backend)
                            log.write("Registration transport failed after POST started: ${match.strategy.id}; deferred_next_run=$saved; not repeating account registration")
                            throw IOException("Registration transport failed. No automatic POST retry. Generate again to try another strategy.", e)
                        }
                        calls.checkCancelled()
                        val original = candidates.first { it.id == match.strategy.id }
                        store.recordSuccess(match.copy(strategy = original), settings, tlsMode, httpMode, backend)
                        log.write("Registration succeeded: ${match.strategy.id}")
                        result
                    }
                } catch (e: SafeBeforePostFailure) {
                    calls.checkCancelled()
                    safeFailures++
                    offset += checked
                    if (checked == 0 || safeFailures >= 3 || offset >= compatible.size) throw e
                    log.write("Registration failed before POST headers started; continuing selection")
                }
            }
            throw IOException("No working ByeDPI strategy for Cloudflare WARP")
        } catch (e: Exception) {
            log.write("Registration ended: ${WindowsDpiTls.describeFailure(e)}")
            throw e
        }
    }

    private class SafeBeforePostFailure(cause: IOException) :
        IOException("Registration failed before sending POST headers", cause)

    private class ApiSession(
        private val engine: WindowsDpiSession,
        private val calls: RegistrationCalls,
        private val probeTimeout: Int,
        private val log: WindowsDpiDiagnostics,
        private val tls: WindowsDpiTls.Selected,
        private val httpMode: WindowsDpiTls.HttpMode
    ) : AutoCloseable {
        @Volatile var postStarted = false
            private set

        val client: OkHttpClient = WarpApi.clientBuilder()
            .proxy(engine.proxy)
            .apply { tls.configure(this) }
            .protocols(httpMode.protocols)
            .eventListener(object : okhttp3.EventListener() {
                override fun secureConnectStart(call: Call) { log.write("TLS start: provider=${tls.label}") }
                override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) {
                    log.write("TLS established: version=${handshake?.tlsVersion?.javaName}; cipher=${handshake?.cipherSuite?.javaName}; peer_certificates=${handshake?.peerCertificates?.size}; ${engine.status()}")
                }
                override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
                    val socket = connection.socket()
                    val alpn = if (socket is javax.net.ssl.SSLSocket) runCatching { socket.applicationProtocol }.getOrNull() else null
                    log.write("Negotiated HTTP protocol=${connection.protocol()}; alpn=${alpn?.ifBlank { "none" } ?: "unknown"}; socket=${socket.javaClass.simpleName}")
                }
                override fun callFailed(call: Call, ioe: IOException) {
                    log.write("Call failed: ${call.request().method}; ${WindowsDpiTls.describeFailure(ioe)}")
                }
                override fun requestHeadersStart(call: Call) {
                    if (call.request().method == "POST") postStarted = true
                    log.write("HTTP ${call.request().method} headers start")
                }
                override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
                    log.write("HTTP request headers sent; ${engine.status()}")
                }
                override fun responseBodyStart(call: Call) { log.write("HTTP response body start; ${engine.status()}") }
                override fun responseBodyEnd(call: Call, byteCount: Long) { log.write("HTTP response body end: bytes=$byteCount; ${engine.status()}") }
                override fun responseHeadersStart(call: Call) { log.write("Waiting for HTTP response headers") }
                override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                    log.write("HTTP ${response.code}; wire_encoding=${response.header("Content-Encoding")?.take(40) ?: "identity"}; wire_length=${response.header("Content-Length")?.take(24) ?: "unknown"}; ${engine.status()}")
                }
            })
            // The native engine owns one private stream; never race TCP routes.
            .fastFallback(false)
            .apply { engine.privateEngine?.let { native ->
                socketFactory(WindowsDpiSocketFactory(native))
                dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != WarpApi.HOST) throw UnknownHostException(hostname)
                    // OkHttp needs a route address. Native code resolves the only
                    // permitted upstream. This address is never used for TCP.
                    return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                }
                })
            } }
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()

        private fun requestWithClose(method: String, endpoint: String, body: JSONObject?, token: String?) =
            WarpApi.buildRequest(method, endpoint, body, token).newBuilder()
                .apply { if (httpMode == WindowsDpiTls.HttpMode.HTTP_1_1) header("Connection", "close") }
                .build()

        fun request(method: String, endpoint: String, body: JSONObject?, token: String?): JSONObject {
            // PATCH sets warp_enabled=true on the existing account; it never creates a new account.
            // POST must not be replayed after any possible transmission.
            val maxAttempts = if (method == "PATCH") 2 else 1
            for (attempt in 1..maxAttempts) {
                calls.checkCancelled()
                try {
                    val call = client.newCall(requestWithClose(method, endpoint, body, token))
                    return calls.execute(call) { response ->
                        check(response.isSuccessful) { "Cloudflare API HTTP ${response.code}" }
                        val data = WindowsDpiResponse.read(response) { log.write("$it; native=${engine.status()}") }
                        JSONObject(data.toString(Charsets.UTF_8))
                    }
                } catch (e: IOException) {
                    log.write("$method read/transport failed: ${e.javaClass.simpleName}; native=${engine.status()}")
                    calls.checkCancelled()
                    if (attempt == maxAttempts) throw e
                    log.write("Retrying PATCH on the same account, attempt ${attempt + 1}/$maxAttempts")
                }
            }
            error("Unreachable")
        }

        fun probe(): Boolean {
            val seconds = probeTimeout.toLong()
            val probeClient = client.newBuilder()
                .connectTimeout(seconds, TimeUnit.SECONDS)
                .readTimeout(seconds, TimeUnit.SECONDS)
                .writeTimeout(seconds, TimeUnit.SECONDS)
                .callTimeout(seconds, TimeUnit.SECONDS)
                .build()
            val start = System.nanoTime()
            try {
                val ok = WindowsDpiSelection.repeatProbe(calls::checkCancelled) { attempt ->
                    // Do not create accounts during strategy selection. Each
                    // independent GET must have an acceptable status and a full body.
                    val call = probeClient.newCall(requestWithClose("GET", "reg", null, null))
                    calls.execute(call) { response ->
                        val accepted = WindowsDpiSelection.acceptableProbeStatus(response.code)
                        if (!accepted) {
                            log.write("Probe $attempt/2 rejected: HTTP ${response.code}")
                            false
                        } else {
                            val body = WindowsDpiResponse.read(response) { log.write("$it; native=${engine.status()}") }
                            log.write("Probe $attempt/2 complete: HTTP ${response.code}; body_bytes=${body.size}")
                            true
                        }
                    }
                }
                log.write("Probe result=$ok elapsed=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)}ms; not a registration guarantee; native=${engine.status()}")
                return ok
            } catch (e: java.io.IOException) {
                log.write("Probe failed: ${e.javaClass.simpleName}; elapsed=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)}ms native=${engine.status()}")
                throw e
            }
        }

        override fun close() {
            try {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            } finally {
                engine.close()
                log.write("Session closed; native=${engine.status()}")
            }
        }
    }

    private class RegistrationCalls {
        @Volatile private var cancelled = false
        private var active: Call? = null

        fun checkCancelled() {
            if (cancelled) throw CancellationException()
        }

        fun cancel() {
            val call = synchronized(this) {
                cancelled = true
                active
            }
            call?.cancel()
        }

        fun <T> execute(call: Call, read: (okhttp3.Response) -> T): T {
            synchronized(this) {
                checkCancelled()
                active = call
            }
            try {
                return call.execute().use(read)
            } finally {
                synchronized(this) { active = null }
                checkCancelled()
            }
        }
    }
}
