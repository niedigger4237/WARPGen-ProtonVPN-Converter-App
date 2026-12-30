package com.niefigger.wptoolkit.generator.warp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class WarpDpiTransport(private val context: Context) {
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
                val trace = continuation.context[WarpRegistrationTrace] ?: WarpRegistrationTrace()
                trace.prepare(WarpRegistrationTrace.Route.BYEDPI)
                try {
                    val result = register(calls, trace, progress)
                    trace.finish()
                    continuation.resume(result)
                } catch (e: Exception) {
                    trace.finish(e)
                    continuation.resumeWithException(e)
                }
            }
        }
    }

    private fun register(
        calls: RegistrationCalls,
        trace: WarpRegistrationTrace,
        progress: (Int, Int, DpiStrategySelector.Strategy) -> Unit
    ): WarpRegistration.Account {
        WarpRateLimit.shared.check()
        val revision = AndroidDpiSettings.revision()
        val settings = AndroidDpiSettings.settings(context)
        val (match, account) = DpiStrategySelector.withWorkingStrategy(
            AndroidDpiSettings.available(context, settings),
            AndroidDpiSettings.preferred(context, settings),
            { strategy ->
                val engine = NativeByeDpi.open(strategy)
                try {
                    ApiSession(engine, calls, trace, settings.timeout)
                } catch (failure: Throwable) {
                    engine.close()
                    throw failure
                }
            },
            calls::checkCancelled, progress,
            ApiSession::probe
        ) { match, api ->
            val result = try {
                api.registration.legacy(api.client)
            } catch (e: java.io.IOException) {
                calls.checkCancelled()
                AndroidDpiSettings.forgetFailed(context, match, revision)
                throw e
            }
            match to result
        }
        calls.checkCancelled()
        if (settings.rememberSuccessful) AndroidDpiSettings.remember(context, match, revision)
        return account
    }

    private class ApiSession(
        private val engine: NativeByeDpi,
        private val calls: RegistrationCalls,
        trace: WarpRegistrationTrace,
        private val probeTimeout: Int
    ) : AutoCloseable {
        val registration = WarpApi.RegistrationSession(calls, trace, WarpRateLimit.shared)
        val client: OkHttpClient = WarpApi.clientBuilder()
            .proxy(Proxy.NO_PROXY)
            // The native engine owns one private stream; never race TCP routes.
            .fastFallback(false)
            .socketFactory(WarpDpiSocketFactory(engine))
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
            return DpiProbe.repeat(calls::checkCancelled) {
                registration.probeLegacy(probeClient)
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
}
