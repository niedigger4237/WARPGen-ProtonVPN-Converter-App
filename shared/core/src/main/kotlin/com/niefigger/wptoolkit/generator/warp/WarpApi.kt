package com.niefigger.wptoolkit.generator.warp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ConnectionPool
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import org.json.JSONException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** Blocking API transport. Call from an IO dispatcher. */
object WarpApi {
    sealed interface Connection {
        object Direct : Connection
        object LocalProxy : Connection
        data class CustomProxy(val host: String, val port: Int, val type: Proxy.Type) : Connection
    }

    internal const val HOST = "api.cloudflareclient.com"

    internal fun clientBuilder() = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)

    private val base by lazy { clientBuilder().build() }

    fun request(method: String, endpoint: String, body: JSONObject?, token: String?,
                connection: Connection): JSONObject {
        WarpRateLimit.shared.check()
        val client = client(connection)
        return try {
            client.newCall(buildRequest(method, endpoint, body, token)).execute().use(::readResponse)
        } finally {
            client.connectionPool.evictAll()
        }
    }

    /** Reuse one client for the registration, and cancel its active HTTP call
     * when the owning coroutine is cancelled. Never replay an ambiguous POST. */
    internal suspend fun register(connection: Connection): WarpRegistration.Account =
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val calls = RegistrationCalls()
                continuation.invokeOnCancellation { calls.cancel() }
                try {
                    calls.checkCancelled()
                    WarpRateLimit.shared.check()
                    val client = client(connection)
                    val account = try {
                        if (connection == Connection.Direct) {
                            // Read-only preflight chooses a host before any account is created.
                            val probeClient = client.newBuilder()
                                .connectTimeout(5, TimeUnit.SECONDS)
                                .readTimeout(5, TimeUnit.SECONDS)
                                .callTimeout(10, TimeUnit.SECONDS)
                                .build()
                            val host = WarpApiHosts.select(calls::checkCancelled, WarpRateLimit.shared::check) { candidate ->
                                calls.execute(probeClient.newCall(buildModernRequest(candidate, "GET", "reg", null, null))) { response ->
                                    checkRateLimit(response)
                                    check(DpiProbe.acceptableStatus(response.code)) {
                                        "Cloudflare API preflight HTTP ${response.code}"
                                    }
                                }
                            }
                            WarpRegistration.registerModern { method, endpoint, body, token ->
                                WarpRequestPolicy.execute(method, calls::checkCancelled, WarpRateLimit.shared::check) {
                                    calls.execute(client.newCall(buildModernRequest(host, method, endpoint, body, token)), ::readResponse)
                                }
                            }
                        } else {
                            // Keep existing explicit proxy and native DPI paths unchanged.
                            WarpRegistration.register { method, endpoint, body, token ->
                                WarpRequestPolicy.execute(method, calls::checkCancelled, WarpRateLimit.shared::check) {
                                    calls.execute(client.newCall(buildRequest(method, endpoint, body, token)), ::readResponse)
                                }
                            }
                        }
                    } finally {
                        client.connectionPool.evictAll()
                    }
                    continuation.resume(account)
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                }
            }
        }

    private fun client(connection: Connection): OkHttpClient {
        val proxy = when (connection) {
            Connection.Direct -> Proxy.NO_PROXY
            Connection.LocalProxy -> Proxy(Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", 10808))
            is Connection.CustomProxy -> {
                require(connection.type == Proxy.Type.HTTP || connection.type == Proxy.Type.SOCKS)
                require(connection.host.isNotBlank() && connection.port in 1..65535)
                Proxy(connection.type, InetSocketAddress.createUnresolved(connection.host, connection.port))
            }
        }
        // Reuse TLS setup, but isolate the pool to one operation. POST and PATCH
        // may reuse their connection; no idle socket remains owned afterward.
        return base.newBuilder().proxy(proxy).connectionPool(ConnectionPool()).build()
    }

    internal fun buildRequest(method: String, endpoint: String, body: JSONObject?, token: String?): Request {
        require(method in setOf("POST", "PATCH", "GET"))
        require(endpoint.matches(Regex("reg(/[A-Za-z0-9_-]+)?")))
        val payload = if (method == "GET") null else
            (body?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
        // OkHttp must not replay POST even on HTTP follow-up responses.
        val requestBody = if (method == "POST") object : RequestBody() {
            private val delegate = requireNotNull(payload)
            override fun contentType() = delegate.contentType()
            override fun contentLength() = delegate.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
        } else payload
        val request = Request.Builder()
            .url("https://$HOST/v0i1909051800/$endpoint")
            .header("User-Agent", "CloudflareWarp/1.0")
            .method(method, requestBody)
        if (!token.isNullOrEmpty()) request.header("Authorization", "Bearer $token")
        return request.build()
    }

    internal fun buildModernRequest(host: String, method: String, endpoint: String,
                                    body: JSONObject?, token: String?): Request {
        require(host in WarpApiHosts.ordered)
        return buildRequest(method, endpoint, body, token).newBuilder()
            .url("https://$host/v0a2158/$endpoint")
            .header("User-Agent", "okhttp/3.12.1")
            .header("CF-Client-Version", "a-7.21-0721")
            .build()
    }

    internal fun checkRateLimit(response: Response, log: (String) -> Unit = {}) {
        WarpRateLimit.shared.rejectIfLimited(response.code, response.header("Retry-After"), response.request.method, log)
    }

    internal fun checkStatus(response: Response, log: (String) -> Unit = {}) {
        checkRateLimit(response, log)
        check(response.isSuccessful) { "Cloudflare API HTTP ${response.code}" }
    }

    internal fun readResponse(response: Response, log: (String) -> Unit): JSONObject {
        checkStatus(response, log)
        val bytes = DpiResponse.read(response, log)
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            JSONObject(text)
        } catch (_: CharacterCodingException) {
            throw IllegalStateException("Invalid Cloudflare response encoding")
        } catch (_: JSONException) {
            // JSON parser exceptions can include parts of the response body.
            throw IllegalStateException("Invalid Cloudflare JSON response")
        } finally {
            bytes.fill(0)
        }
    }

    internal fun readResponse(response: Response): JSONObject = readResponse(response) {}
}
