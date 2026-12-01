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
        log.write("Start: strategies=${candidates.size}, timeout=${settings.timeout}s, protocol=HTTP/1.1")
        try {
        val compatible = candidates.filter { strategy ->
            calls.checkCancelled()
            val error = if (strategy.arguments.isEmpty()) null else WindowsByeDpi.validate(strategy.arguments)
            if (error != null) log.write("Skipped incompatible strategy ${strategy.id}: ${error.take(180)}")
            error == null
        }
        log.write("Compatible strategies=${compatible.size}/${candidates.size}")
        return DpiStrategySelector.withWorkingStrategy(
            compatible,
            store.preferred(settings),
            { strategy ->
                val engine = try { WindowsByeDpi.open(strategy) } catch (e: java.io.IOException) {
                    log.write("Initialization failed: ${e.message.orEmpty().take(180)}")
                    throw e
                }
                try {
                    ApiSession(engine, calls, settings.timeout, log)
                } catch (failure: Throwable) {
                    engine.close()
                    throw failure
                }
            },
            calls::checkCancelled, { index, total, strategy ->
                log.write("Strategy $index/$total: ${strategy.id}")
                progress(index, total, strategy)
            },
            ApiSession::probe
        ) { match, api ->
            val result = WarpRegistration.register { method, endpoint, body, token ->
                val call = api.client.newCall(WarpApi.buildRequest(method, endpoint, body, token))
                calls.execute(call, WarpApi::readResponse)
            }
            calls.checkCancelled()
            if (settings.rememberSuccessful) store.remember(match)
            log.write("Registration succeeded: ${match.strategy.id}")
            result
        }
        } catch (e: Exception) {
            log.write("Registration ended: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private class ApiSession(
        private val engine: WindowsByeDpi,
        private val calls: RegistrationCalls,
        private val probeTimeout: Int,
        private val log: WindowsDpiDiagnostics
    ) : AutoCloseable {
        val client: OkHttpClient = WarpApi.clientBuilder()
            .proxy(Proxy.NO_PROXY)
            .protocols(listOf(Protocol.HTTP_1_1))
            .eventListener(object : okhttp3.EventListener() {
                override fun secureConnectStart(call: Call) { log.write("TLS start") }
                override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) {
                    log.write("TLS established: version=${handshake?.tlsVersion?.javaName}; ${engine.status()}")
                }
                override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
                    log.write("Negotiated HTTP protocol=${connection.protocol()}")
                }
                override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
                    log.write("HTTP request headers sent; ${engine.status()}")
                }
                override fun responseHeadersStart(call: Call) { log.write("Waiting for HTTP response headers") }
                override fun responseHeadersEnd(call: Call, response: okhttp3.Response) { log.write("HTTP ${response.code}; ${engine.status()}") }
            })
            // The native engine owns one private stream; never race TCP routes.
            .fastFallback(false)
            .socketFactory(WindowsDpiSocketFactory(engine))
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != WarpApi.HOST) throw UnknownHostException(hostname)
                    // OkHttp needs a route address. Native code resolves the only
                    // permitted upstream. This address is never used for TCP.
                    return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                }
            })
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .build()

        fun probe(): Boolean {
            val seconds = probeTimeout.toLong()
            val probeClient = client.newBuilder()
                .connectTimeout(seconds, TimeUnit.SECONDS)
                .readTimeout(seconds, TimeUnit.SECONDS)
                .writeTimeout(seconds, TimeUnit.SECONDS)
                .callTimeout(seconds, TimeUnit.SECONDS)
                .build()
            val call = probeClient.newCall(WarpApi.buildRequest("GET", "reg", null, null))
            val start = System.nanoTime()
            try {
                val ok = calls.execute(call) { it.code in 200..499 && it.code != 429 }
                log.write("Probe result=$ok elapsed=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)}ms native=${engine.status()}")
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
