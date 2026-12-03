package com.niefigger.wptoolkit.generator.warp

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.security.Security
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket

class WindowsDpiTlsTest {
    @Test fun providerLoadsWithoutGlobalRegistration() {
        val before = Security.getProviders().map { it.name }
        val logs = mutableListOf<String>()
        val selected = WindowsDpiTls.select(WindowsDpiTls.Mode.CONSCRYPT) { logs.add(it) }
        assertTrue(logs.joinToString(), selected.label.startsWith("Conscrypt "))
        assertEquals(before, Security.getProviders().map { it.name })
        assertEquals("JSSE", WindowsDpiTls.select(WindowsDpiTls.Mode.JSSE) {}.label)
    }

    @Test fun diagnosticIncludesNestedCertificateError() {
        val failure = javax.net.ssl.SSLHandshakeException("handshake failed").apply {
            initCause(java.security.cert.CertificateException("Unknown authType: GENERIC"))
        }
        val detail = WindowsDpiTls.describeFailure(failure)
        assertTrue(detail.contains("SSLHandshakeException"))
        assertTrue(detail.contains("Unknown authType: GENERIC"))
        assertFalse(WindowsDpiTls.describeFailure(java.io.IOException("secret body")).contains("secret body"))
    }

    @Test fun verifiesTrustedCertificateAndHostname() {
        exchange("localhost", true, true)
        exchange("127.0.0.1", true, false)
        exchange("localhost", false, false)
    }

    private fun exchange(host: String, trust: Boolean, succeeds: Boolean) {
        val certificate = HeldCertificate.Builder().commonName("localhost")
            .addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val anchors = if (trust) java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("test", certificate.certificate)
        } else null
        val logs = mutableListOf<String>()
        val tls = WindowsDpiTls.conscrypt(anchors) { logs.add(it) }
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val context = javax.net.ssl.SSLContext.getInstance("TLS")
        context.init(arrayOf<javax.net.ssl.KeyManager>(serverCerts.keyManager),
            arrayOf<javax.net.ssl.TrustManager>(serverCerts.trustManager), null)
        val listener = context.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
        listener.soTimeout = 5000
        listener.enabledProtocols = arrayOf("TLSv1.3")
        listener.sslParameters = listener.sslParameters.apply { applicationProtocols = arrayOf("http/1.1") }
        val executor = Executors.newSingleThreadExecutor()
        val peer = executor.submit {
            listener.accept().use { socket ->
                socket.soTimeout = 5000
                try {
                    val secure = socket as javax.net.ssl.SSLSocket
                    secure.startHandshake()
                    if (succeeds) {
                        assertEquals("TLSv1.3", secure.session.protocol)
                        assertEquals("http/1.1", secure.applicationProtocol)
                        val names = (secure.session as javax.net.ssl.ExtendedSSLSession).requestedServerNames
                        assertTrue(names.any { it is javax.net.ssl.SNIHostName && it.asciiName == "localhost" })
                    }
                    val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (true) {
                        val line = reader.readLine() ?: return@submit
                        if (line.isEmpty()) break
                    }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".toByteArray())
                        flush()
                    }
                } catch (e: java.io.IOException) {
                    if (succeeds) throw e
                }
            }
        }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .dns { listOf(loopback) }
            .protocols(listOf(Protocol.HTTP_1_1))
            .callTimeout(5, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .apply { tls.configure(this) }.build()
        try {
            val request = Request.Builder().url("https://$host:${listener.localPort}/").build()
            val result = runCatching { client.newCall(request).execute().use { it.body.string() } }
            if (succeeds) assertEquals("OK", result.getOrThrow())
            else assertTrue("Expected TLS verification failure: $result", result.exceptionOrNull() is SSLException)
            peer.get(6, TimeUnit.SECONDS)
            assertTrue(logs.any { it.contains("org.conscrypt") })
        } finally {
            listener.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            executor.shutdownNow()
        }
    }

    @Test fun peerControlledDiagnosticValuesCannotLeakSecrets() {
        val secret = "private-key-and-short-token"
        assertEquals("other", DpiResponse.diagnosticEncoding(secret, "identity"))
        assertEquals("unknown", DpiResponse.diagnosticLength(secret))
        assertEquals("gzip", DpiResponse.diagnosticEncoding("GZIP", "identity"))
        assertEquals("123", DpiResponse.diagnosticLength("123"))
        val failure = javax.net.ssl.SSLHandshakeException("PrivateKey = " + secret).apply {
            initCause(java.security.cert.CertificateException("token=" + secret))
        }
        val description = WindowsDpiTls.describeFailure(failure)
        assertTrue(description.contains("SSLHandshakeException"))
        assertTrue(description.contains("CertificateException"))
        assertFalse(description.contains(secret))
    }
}
