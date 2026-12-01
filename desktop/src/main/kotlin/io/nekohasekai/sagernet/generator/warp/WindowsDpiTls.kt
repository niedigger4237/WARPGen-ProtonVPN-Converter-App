package io.nekohasekai.sagernet.generator.warp

import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.security.KeyStore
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

    internal fun conscrypt(trustManager: X509TrustManager): Selected {
        Conscrypt.checkAvailability()
        val provider = Conscrypt.newProvider()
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
        return Selected("Conscrypt ${version.major()}.${version.minor()}.${version.patch()}", factory, trustManager)
    }

    fun select(mode: Mode, log: (String) -> Unit): Selected {
        if (mode == Mode.JSSE) return Selected("JSSE").also { log("TLS provider: JSSE (selected)") }
        return try {
            conscrypt(systemTrustManager()).also { log("TLS provider: ${it.label}") }
        } catch (e: Exception) {
            log("Conscrypt initialization failed: ${e.javaClass.simpleName}; using JSSE")
            Selected("JSSE")
        } catch (e: LinkageError) {
            log("Conscrypt initialization failed: ${e.javaClass.simpleName}; using JSSE")
            Selected("JSSE")
        }
    }
}
