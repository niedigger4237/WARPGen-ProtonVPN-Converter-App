package com.niefigger.wptoolkit.generator.warp

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.niefigger.wptoolkit.BuildConfig
import com.niefigger.wptoolkit.generator.common.GeneratorLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import javax.net.ssl.*

/** The Android process uses the platform TLS implementation with a private
 * test trust anchor, normal hostname verification and a loopback-only DNS. */
class RegistrationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val build = GeneratorLog.Build(BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA,
        BuildConfig.VERSION_CODE, android.os.Build.VERSION.SDK_INT)

    private fun asset(path: String) = instrumentation.targetContext.assets.open(path)
        .bufferedReader().use { it.readText() }

    private val fixture by lazy {
        val assets = instrumentation.context.assets
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(
            assets.open("loopback.pk8").use { it.readBytes() }))
        val cert = assets.open("loopback.crt").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val password = CharArray(0)
        val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("loopback", key, password, arrayOf(cert))
        }
        val roots = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("loopback", cert)
        }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }
        val tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
        Log.i("WG157", build.header)
        tls to (tm.trustManagers.single() as X509TrustManager)
    }

    private enum class Case { OK, STALL, CUT_GZIP, OPEN_CHUNK, LOST_PATCH, CANCEL, FORBIDDEN, LIMITED, UNTRUSTED }

    private inner class Api(val masque: Boolean, val case: Case = Case.OK) : Closeable {
        val methods = CopyOnWriteArrayList<String>()
        val limits = WarpRateLimit()
        val post = CompletableDeferred<Unit>()
        val peer = if (masque) MasqueKeys.generate().publicKeyDer else Base64.toBase64String(ByteArray(32) { 7 })
        private val address = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
        private val listener = fixture.first.serverSocketFactory.createServerSocket(0, 4, address)
        private val executor = Executors.newSingleThreadExecutor()
        val client = WarpApi.clientBuilder().apply {
            if (case != Case.UNTRUSTED) sslSocketFactory(fixture.first.socketFactory, fixture.second)
            if (case in setOf(Case.STALL, Case.OPEN_CHUNK, Case.LOST_PATCH)) readTimeout(1100, TimeUnit.MILLISECONDS)
            dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) = listOf(address).also { check(hostname == "localhost") }
            })
            addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host in WarpApiHosts.ordered && request.isHttps)
                val url = request.url.newBuilder().host("localhost").port(listener.localPort).build()
                chain.proceed(request.newBuilder().url(url).build())
            }
        }.build()

        private val server = executor.submit {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { serve(it) }
                } catch (e: IOException) {
                    if (!listener.isClosed && case != Case.UNTRUSTED) throw e
                }
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 4500
            val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val out = socket.getOutputStream()
            fun send(value: String) {
                out.write(value.toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            fun expectClose() {
                try {
                    check(input.read() == -1) { "connection reused unexpectedly" }
                } catch (e: java.net.SocketTimeoutException) {
                    throw AssertionError("socket not released", e)
                } catch (_: IOException) { /* peer reset */ }
            }
            val request = input.readLine() ?: return
            check(request.endsWith(" HTTP/1.1"))
            val method = request.substringBefore(' ')
            var length = 0
            while (true) {
                val h = input.readLine() ?: error("short request")
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt()
            }
            if (method != "GET") check(length in 1..65536)
            repeat(length) { check(input.read() >= 0) }
            methods += method
            if (method == "GET") {
                val status = when (case) {
                    Case.FORBIDDEN -> 403
                    Case.LIMITED -> 429
                    else -> 404
                }
                send("HTTP/1.1 $status Test\r\nRetry-After: 90\r\nContent-Length: 4\r\n\r\n")
                expectClose()
                return
            }
            val content = """{"id":"local-secret","token":"test-secret","config":{"interface":{"addresses":{"v4":"192.0.2.2","v6":"2001:db8::2"}},"peers":[{"public_key":"$peer","endpoint":{"v4":"162.159.198.2:443"}}]}}""".toByteArray()
            if (method == "POST") {
                if (case == Case.STALL || case == Case.CANCEL) {
                    send("HTTP/1.1 200 OK\r\nContent-Length: 90\r\n\r\n{")
                    post.complete(Unit)
                    expectClose()
                    return
                }
                val gzip = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(content) } }.toByteArray()
                if (case == Case.CUT_GZIP) gzip[gzip.size - 5] = (gzip[gzip.size - 5].toInt() xor 1).toByte()
                send("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Encoding: gzip\r\n\r\n${gzip.size.toString(16)}\r\n")
                out.write(gzip)
                send(if (case == Case.OPEN_CHUNK) "\r\n" else "\r\n0\r\n\r\n")
                expectClose()
            } else {
                check(method == "PATCH" && masque)
                if (case != Case.LOST_PATCH) {
                    send("HTTP/1.1 200 OK\r\nContent-Length: ${content.size}\r\n\r\n")
                    out.write(content)
                    out.flush()
                }
                expectClose()
            }
        }

        suspend fun enroll() {
            if (masque) WarpApi.registerMasque(WarpApi.Connection.Direct, client, limits)
            else WarpApi.register(WarpApi.Connection.Direct, client, limits)
        }

        override fun close() {
            listener.close()
            executor.shutdown()
            client.connectionPool.evictAll()
            assertTrue(executor.awaitTermination(7, TimeUnit.SECONDS))
            server.get()
            assertEquals(0, client.dispatcher.runningCallsCount())
            assertEquals(0, client.connectionPool.connectionCount())
        }
    }

    private fun checked(trace: WarpRegistrationTrace, api: Api) {
        for (event in trace.events) {
            val line = event.fields() + " " + event.timings()
            assertFalse(line.contains("secret") || line.contains(api.peer))
            Log.i("WG157", "case=${api.case} masque=${api.masque} $line")
        }
    }

    @Test fun authenticatedPreflightMutationAndFreshPatch() = runBlocking {
        for (masque in listOf(false, true)) repeat(3) {
            Api(masque).use { api ->
                val trace = WarpRegistrationTrace()
                try { withContext(trace) { api.enroll() } } finally { checked(trace, api) }
                assertEquals(if (masque) listOf("GET", "POST", "PATCH") else listOf("GET", "POST"), api.methods)
                assertEquals(api.methods, trace.events.map { it.step.name })
                assertTrue(trace.events.all { it.apiHttp == okhttp3.Protocol.HTTP_1_1 && it.code == null })
                val body = requireNotNull(trace.events[1].body)
                assertTrue(body.chunked && body.encoding == "gzip" && body.received > 0)
            }
        }
    }

    @Test fun partialBodiesLostHeadersAndApiRejections() = runBlocking {
        for (case in listOf(Case.STALL, Case.CUT_GZIP, Case.OPEN_CHUNK, Case.LOST_PATCH,
                Case.LIMITED, Case.FORBIDDEN, Case.UNTRUSTED)) {
            Api(true, case).use { api ->
                val trace = WarpRegistrationTrace()
                val failure = runCatching { withContext(trace) { api.enroll() } }.exceptionOrNull()
                checked(trace, api)
                assertNotNull(failure)
                val last = trace.events.last()
                val methods = when (case) {
                    Case.LIMITED, Case.FORBIDDEN -> listOf("GET")
                    Case.UNTRUSTED -> emptyList()
                    Case.LOST_PATCH -> listOf("GET", "POST", "PATCH")
                    else -> listOf("GET", "POST")
                }
                assertEquals(methods, api.methods.toList())
                when (case) {
                    Case.UNTRUSTED -> assertEquals(WarpRegistrationTrace.Code.TLS, last.code)
                    Case.LIMITED -> assertEquals(WarpRegistrationTrace.Code.RATE_LIMIT, last.code)
                    Case.FORBIDDEN -> assertEquals(WarpRegistrationTrace.Code.HTTP, last.code)
                    Case.LOST_PATCH -> assertEquals(WarpRegistrationTrace.Phase.HEADERS, last.phase)
                    else -> assertEquals(WarpRegistrationTrace.Phase.READ, last.phase)
                }
            }
        }
    }

    @Test fun cancellationClosesBlockedResponse() = runBlocking {
        Api(true, Case.CANCEL).use { api ->
            val trace = WarpRegistrationTrace()
            val attempt = launch(trace) { api.enroll() }
            withTimeout(10000) { api.post.await() }
            withTimeout(3000) { attempt.cancelAndJoin() }
            checked(trace, api)
            assertTrue(attempt.isCancelled)
            assertEquals(listOf("GET", "POST"), api.methods.toList())
        }
    }

    @Test fun switchingMasqueTunnelHttpDoesNotChangeApiOrRepeatEnrollment() = runBlocking {
        Api(true).use { api ->
            val model = WarpViewModel(::asset, this,
                registerMasqueNetwork = { WarpApi.registerMasque(it, api.client, api.limits) },
                strategyNetwork = { null },
                probe = { raw ->
                    // The registration client is real. Only the tunnel probe is simulated.
                    val node = org.json.JSONObject(raw).getJSONArray("outbounds").getJSONObject(0)
                    assertEquals(api.peer, node.getJSONObject("credentials").getString("public_key"))
                    val http = if (node.getBoolean("use_http2")) 2 else 3
                    currentCoroutineContext()[MasqueTrace]!!.accept("2,$http" + ",0".repeat(13))
                    31
                })
            try {
                model.protocol(WarpViewModel.Protocol.MASQUE)
                for (http in MasqueExporter.Http.entries) {
                    model.masqueSettings(MasqueExporter.Settings(http = http), selectHttp = true)
                    model.generate()
                    val state = withTimeout(15000) { model.state.first { !it.busy } }
                    assertNull(state.error)
                    assertEquals(http, state.result?.candidate?.choice?.http)
                    model.editConfiguration()
                }
                assertEquals(listOf("GET", "POST", "PATCH"), api.methods.toList())
                val logs = GeneratorLog.export(GeneratorLog.merge(model.logs.value, emptyList()), build)
                assertTrue("stage=PATCH" in logs && "api_http=http/1.1" in logs)
                assertFalse("secret" in logs || api.peer in logs)
            } finally { model.dispose() }
        }
    }

    @Test fun editorDistinguishesRegistrationFromProbeAndReusesAccount() = runBlocking {
        for (manual in listOf(true, false)) for (fail in listOf(false, true)) {
            Api(false, if (fail) Case.STALL else Case.OK).use { api ->
                var probes = 0
                val model = WarpViewModel(::asset, this,
                    registerNetwork = { WarpApi.register(it, api.client, api.limits) },
                    probe = { probes++; 25 })
                if (manual) model.mode(null)
                try {
                    repeat(if (fail) 1 else 2) {
                        model.generate()
                        val state = withTimeout(15000) { model.state.first { !it.busy } }
                        if (fail) assertTrue(state.error?.contains("POST") == true)
                        else {
                            assertNull(state.error)
                            assertNotNull(state.output)
                            model.editConfiguration()
                        }
                    }
                    val text = GeneratorLog.export(GeneratorLog.merge(model.logs.value, emptyList()), build)
                    assertTrue(text.contains("git=" + BuildConfig.GIT_SHA) && text.contains("stage=GET"))
                    assertTrue(text.contains("stage=POST") && text.contains("api_http=http/1.1"))
                    assertTrue(text.contains("connect_us=") && text.contains("tls_us=") && text.contains("read_us="))
                    assertFalse(text.contains("secret") || text.contains(api.peer))
                    assertEquals(!fail, text.contains(" REGISTERED "))
                    assertEquals(!manual && !fail, probes > 0)
                    assertEquals(listOf("GET", "POST"), api.methods.toList())
                } finally { model.dispose() }
            }
        }
    }
}
