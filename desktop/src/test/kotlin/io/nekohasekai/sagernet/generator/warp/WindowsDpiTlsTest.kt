package io.nekohasekai.sagernet.generator.warp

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

    @Test fun verifiesTrustedCertificateAndHostname() {
        exchange("localhost", true, true)
        exchange("127.0.0.1", true, false)
        exchange("localhost", false, false)
    }

    private fun exchange(host: String, trust: Boolean, succeeds: Boolean) {
        val certificate = HeldCertificate.Builder().commonName("localhost")
            .addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusted = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val manager = if (trust) trusted.trustManager else WindowsDpiTls.systemTrustManager()
        val tls = WindowsDpiTls.conscrypt(manager)
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val context = javax.net.ssl.SSLContext.getInstance("TLS")
        context.init(arrayOf<javax.net.ssl.KeyManager>(serverCerts.keyManager),
            arrayOf<javax.net.ssl.TrustManager>(serverCerts.trustManager), null)
        val listener = context.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
        listener.soTimeout = 5000
        val executor = Executors.newSingleThreadExecutor()
        val peer = executor.submit {
            listener.accept().use { socket ->
                socket.soTimeout = 5000
                try {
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
        } finally {
            listener.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            executor.shutdownNow()
        }
    }
}
