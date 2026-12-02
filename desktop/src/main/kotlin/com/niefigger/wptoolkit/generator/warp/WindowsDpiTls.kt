package com.niefigger.wptoolkit.generator.warp

import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.conscrypt.Conscrypt
import java.security.KeyStore
import java.net.InetAddress
import java.net.Socket
import java.io.IOException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Scoped to the built-in Windows ByeDPI client; never change global JCA providers. */
internal object WindowsDpiTls {
    enum class Mode {
        CONSCRYPT, JSSE;
        companion object {
            fun parse(value: String): Mode = entries.firstOrNull { it.name == value } ?: CONSCRYPT
        }
    }

    enum class HttpMode(val protocols: List<Protocol>, val alpn: List<String>) {
        HTTP_1_1(listOf(Protocol.HTTP_1_1), listOf("http/1.1")),
        HTTP_2_AUTO(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), listOf("h2", "http/1.1"));
        companion object {
            fun parse(value: String): HttpMode = entries.firstOrNull { it.name == value } ?: HTTP_1_1
        }
    }

    class Selected(
        val label: String,
        private val factory: SSLSocketFactory? = null,
        private val trustManager: X509TrustManager? = null
    ) {
        fun configure(builder: OkHttpClient.Builder) {
            if (factory != null && trustManager != null)
                builder.sslSocketFactory(factory, trustManager)
        }
    }

    internal fun systemTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
    }

    internal fun conscrypt(trustedStore: KeyStore? = null, httpMode: HttpMode = HttpMode.HTTP_1_1, log: (String) -> Unit = {}): Selected {
        Conscrypt.checkAvailability()
        val provider = Conscrypt.newProvider()
        // Do not mix the SunJSSE trust manager with BoringSSL TLS 1.3
        // (Conscrypt issue #1033, authType GENERIC vs UNKNOWN).
        // Use the same JDK trusted CA set, but Conscrypt's own PKIX validator.
        val anchors = trustedStore ?: KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            systemTrustManager().acceptedIssuers.forEachIndexed { index, certificate ->
                setCertificateEntry("jdk-ca-$index", certificate)
            }
        }
        val tmf = TrustManagerFactory.getInstance("PKIX", provider)
        tmf.init(anchors)
        val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().single()
        check(Conscrypt.isConscrypt(trustManager))
        check(trustManager.acceptedIssuers.isNotEmpty()) { "No trusted CA certificates" }
        log("TLS trust manager: ${trustManager.javaClass.name}; trusted_ca_count=${trustManager.acceptedIssuers.size}")
        val context = SSLContext.getInstance("TLS", provider)
        context.init(null, arrayOf<TrustManager>(trustManager), null)
        val factory = context.socketFactory
        // The transport wraps a standard JVM TCP socket, not an Android descriptor.
        Conscrypt.setUseEngineSocket(factory, true)
        factory.createSocket().use { socket ->
            check(socket is SSLSocket && Conscrypt.isConscrypt(socket))
            check("TLSv1.3" in socket.supportedProtocols)
        }
        val version = Conscrypt.version()
        return Selected("Conscrypt ${version.major()}.${version.minor()}.${version.patch()}", HostTlsFactory(factory, httpMode, log), trustManager)
    }

    /** OkHttp selects its platform globally. Configure Conscrypt's own socket
     * explicitly without changing JVM providers or the default hostname verifier.
     * Offer only the protocols supported by the matching OkHttp client. */
    private class HostTlsFactory(
        private val delegate: SSLSocketFactory,
        private val httpMode: HttpMode,
        private val log: (String) -> Unit
    ) : SSLSocketFactory() {
        private fun configured(socket: Socket, host: String): Socket {
            try {
                check(socket is SSLSocket && Conscrypt.isConscrypt(socket))
                val isDns = !host.contains(':') && !host.matches(Regex("[0-9.]+"))
                if (isDns) Conscrypt.setHostname(socket, host)
                Conscrypt.setApplicationProtocols(socket, httpMode.alpn.toTypedArray())
                // Require hostname verification inside TLS as well as OkHttp's
                // independent post-handshake hostname verification.
                val parameters = socket.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                socket.sslParameters = parameters
                log("TLS socket: class=${socket.javaClass.simpleName}; sni=${if (isDns) "DNS" else "IP/no-SNI"}; offered_alpn=${httpMode.alpn.joinToString(",")}; endpoint_id=HTTPS")
                return socket
            } catch (e: Exception) {
                socket.close()
                throw IOException("Conscrypt socket configuration failed", e)
            }
        }
        override fun getDefaultCipherSuites() = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites() = delegate.supportedCipherSuites
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            configured(delegate.createSocket(s, host, port, autoClose), host)
        override fun createSocket(host: String, port: Int): Socket =
            configured(delegate.createSocket(host, port), host)
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            configured(delegate.createSocket(host, port, local, localPort), host)
        override fun createSocket(host: InetAddress, port: Int): Socket =
            configured(delegate.createSocket(host, port), host.hostAddress)
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            configured(delegate.createSocket(host, port, local, localPort), host.hostAddress)
    }

    /** Limit diagnostics to exception classes and TLS/certificate-specific messages.
     * Do not include arbitrary HTTP errors, payloads, URLs or credentials. */
    internal fun describeFailure(failure: Throwable): String {
        val parts = mutableListOf<String>()
        var current: Throwable? = failure
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        while (current != null && parts.size < 8 && seen.add(current)) {
            val e = current
            val detail = if (e is SSLException || e is java.security.cert.CertificateException ||
                e is java.security.GeneralSecurityException) {
                e.message.orEmpty()
                    .replace(Regex("(?i)https?://[^\\s]+"), "[url]")
                    .replace(Regex("(?i)bearer\\s+[^\\s]+"), "[redacted]")
                    .replace(Regex("[A-Za-z0-9_+/=-]{32,}"), "[redacted]")
                    .replace(Regex("[\\r\\n\\t]+"), " ").take(300)
            } else ""
            parts += e.javaClass.name + if (detail.isBlank()) "" else ": $detail"
            current = e.cause
        }
        return parts.joinToString(" <- ")
    }

    fun select(mode: Mode, httpMode: HttpMode = HttpMode.HTTP_1_1, log: (String) -> Unit): Selected {
        if (mode == Mode.JSSE) return Selected("JSSE").also { log("TLS provider: JSSE (selected)") }
        return try {
            conscrypt(httpMode = httpMode, log = log).also { log("TLS provider: ${it.label}") }
        } catch (e: Exception) {
            log("Conscrypt initialization failed: ${describeFailure(e)}; using JSSE")
            Selected("JSSE")
        } catch (e: LinkageError) {
            log("Conscrypt initialization failed: ${describeFailure(e)}; using JSSE")
            Selected("JSSE")
        }
    }
}
