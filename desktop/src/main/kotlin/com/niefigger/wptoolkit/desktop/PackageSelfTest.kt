package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.proton.ProtonPresets
import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter
import com.niefigger.wptoolkit.generator.proton.ProtonParser
import com.niefigger.wptoolkit.generator.proton.ProtonStructuredExporter
import com.niefigger.wptoolkit.generator.warp.WarpGenerator
import com.niefigger.wptoolkit.generator.warp.WarpRegistration
import com.niefigger.wptoolkit.generator.warp.WarpConfExporter
import org.json.JSONObject
import kotlin.random.Random
import com.niefigger.wptoolkit.generator.warp.DpiStrategyCatalog
import com.niefigger.wptoolkit.generator.warp.WarpPresets
import com.niefigger.wptoolkit.generator.warp.WindowsCiadpiDll
import com.niefigger.wptoolkit.generator.warp.WindowsDpiTls
import com.sun.jna.Native
import com.sun.jna.platform.win32.Ole32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.skia.Surface
import com.niefigger.wptoolkit.generator.proton.ProtonDiagnostics
import com.niefigger.wptoolkit.generator.common.ToolkitPreferences
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/** Exercises the packaged classpath, native helper and loopback TLS without external network access. */
internal object PackageSelfTest {
    fun run(asset: (String) -> String): Int {
        val marker = System.getenv("WPTOOLKIT_PACKAGE_SMOKE")?.let { Path.of(it) }
            ?: return 2
        return try {
            // Force the JVM to load the signed BouncyCastle classes used by
            // WARP registration and Proton parsing, not just the TLS provider.
            val encoded = org.bouncycastle.util.encoders.Base64.toBase64String(ByteArray(32) { 7 })
            check(org.bouncycastle.util.encoders.Base64.decode(encoded).contentEquals(ByteArray(32) { 7 }))
            val privateKey = org.bouncycastle.crypto.params.X25519PrivateKeyParameters(ByteArray(32) { 7 }, 0)
            check(privateKey.generatePublicKey().encoded.size == 32)
            check(!privateKey.javaClass.signers.isNullOrEmpty()) { "X25519 class has no JAR signer" }
            check(!org.bouncycastle.util.encoders.Base64::class.java.signers.isNullOrEmpty()) {
                "Base64 class has no JAR signer"
            }
            check(Native.POINTER_SIZE == 8)
            val ole = Ole32.INSTANCE
            check(ole.CoInitializeEx(null, 0x2 or 0x4).toInt() >= 0)
            try {
                check(Native.WCHAR_SIZE == 2)
            } finally {
                ole.CoUninitialize()
            }
            runBlocking { withContext(Dispatchers.Main) {
                check(javax.swing.SwingUtilities.isEventDispatchThread())
            } }
            Surface.makeRasterN32Premul(2, 2).use { surface ->
                surface.canvas.clear(0xff000000.toInt())
            }
            val strategies = DpiStrategyCatalog.imported(asset("generator/byedpi-manager/strategies.tsv"))
            check(strategies.isNotEmpty())
            val strategy = DpiStrategyCatalog.strategies.first { it.id == "tlsrec" }
            check(WindowsCiadpiDll.supports(strategy))
            check(WindowsCiadpiDll.validate(strategy.arguments) == null)
            WindowsCiadpiDll.open(strategy) {}.use { check(it.status() == "ciadpi-dll-running") }
            check(WindowsDpiTls.conscrypt().label.startsWith("Conscrypt"))
            check(WindowsDpiTls.select(WindowsDpiTls.Mode.JSSE, log = {}).label == "JSSE")
            check(WarpPresets(asset).newSeed().port in 1..65535)
            check(ProtonPresets(asset).defaults().defaultI1.isNotBlank())
            verifyExports(asset, encoded)
            verifyNativeProbe()
            verifyLocalTls()
            verifyPreferences(marker.parent)
            check(asset("wptoolkit-version.txt").trim().isNotBlank())
            Files.writeString(marker, "OK")
            0
        } catch (failure: Throwable) {
            Files.writeString(marker, failure.stackTraceToString())
            1
        }
    }

    // Invoke the actual bundled EXE through the same Kotlin bridge as the UI.
    // Invalid input is deliberately rejected before a tunnel or socket is opened.
    private fun verifyNativeProbe() = runBlocking {
        val probe = checkNotNull(WindowsNativeProbe.locate()) { "Packaged probe not found" }
        val failure = runCatching { probe.probe("{}") }.exceptionOrNull()
        check(failure is ProtonDiagnostics.NativeFailure && failure.code == ProtonDiagnostics.Code.INVALID_CONFIG) {
            "Packaged Kotlin probe bridge failed: ${failure?.javaClass?.simpleName}"
        }
        check(WindowsNativeProbe.parseResponse("WP_NF_PROBE_V1 524\r\n") == 524)
        check(runCatching { WindowsNativeProbe.parseResponse("WP_NF_PROBE_V1 30001\n") }.isFailure)
    }

    // CI creates an ephemeral localhost certificate; no shipped private key.
    private fun verifyLocalTls() {
        val path = Path.of(checkNotNull(System.getenv("WPTOOLKIT_SMOKE_TLS_STORE")))
        val password = "fixture-only".toCharArray()
        val keys = KeyStore.getInstance("PKCS12")
        try {
            Files.newInputStream(path).use { keys.load(it, password) }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            km.init(keys, password)
            val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("fixture", keys.getCertificate("fixture"))
            }
            val context = SSLContext.getInstance("TLS")
            context.init(km.keyManagers, null, null)
            val tls = WindowsDpiTls.conscrypt(anchors)
            exchange(context, tls, "localhost", true)
            exchange(context, tls, "127.0.0.1", false)
        } finally {
            password.fill('\u0000')
        }
    }

    private fun exchange(context: SSLContext, tls: WindowsDpiTls.Selected, host: String, succeeds: Boolean) {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val listener = context.serverSocketFactory.createServerSocket(0, 1, loopback) as SSLServerSocket
        val executor = Executors.newSingleThreadExecutor()
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns { listOf(loopback) }
            .protocols(listOf(Protocol.HTTP_1_1)).retryOnConnectionFailure(false)
            .callTimeout(5, TimeUnit.SECONDS).apply { tls.configure(this) }.build()
        try {
            listener.soTimeout = 5000
            listener.enabledProtocols = arrayOf("TLSv1.3")
            listener.sslParameters = listener.sslParameters.apply { applicationProtocols = arrayOf("http/1.1") }
            val peer = executor.submit {
                listener.accept().use { socket ->
                    socket.soTimeout = 5000
                    val secure = socket as SSLSocket
                    try {
                        secure.startHandshake()
                        if (succeeds) {
                            check(secure.session.protocol == "TLSv1.3")
                            check(secure.applicationProtocol == "http/1.1")
                        }
                        val reader = secure.inputStream.bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = reader.readLine() ?: return@submit
                            if (line.isEmpty()) break
                        }
                        secure.outputStream.apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".toByteArray(Charsets.US_ASCII))
                            flush()
                        }
                    } catch (e: java.io.IOException) {
                        if (succeeds) throw e
                    }
                }
            }
            val request = Request.Builder().url("https://$host:${listener.localPort}/").build()
            val result = runCatching { client.newCall(request).execute().use { it.body.string() } }
            if (succeeds) check(result.getOrThrow() == "OK")
            else check(result.exceptionOrNull() is SSLException) { "Incorrect TLS hostname was not rejected" }
            peer.get(6, TimeUnit.SECONDS)
        } finally {
            listener.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            executor.shutdownNow()
        }
    }

    private fun verifyPreferences(directory: Path) {
        val temporary = Files.createTempDirectory(directory, "preferences-smoke-")
        try {
            val store = DesktopToolkitPreferences(temporary)
            check(store.read() == ToolkitPreferences())
            val value = ToolkitPreferences(theme = ToolkitPreferences.Theme.DARK, followLogs = false,
                localProxy = true, wireGuardRegistration = ToolkitPreferences.Registration.DIRECT)
            check(store.save(value))
            check(DesktopToolkitPreferences(temporary).read() == value)
        } finally {
            Files.deleteIfExists(temporary.resolve("toolkit-preferences.json"))
            Files.deleteIfExists(temporary)
        }
    }

    // Exercise actual exporters on synthetic keys and documentation-only IPs.
    // No registration, network access, user preferences or real credentials.
    private fun verifyExports(asset: (String) -> String, key: String) {
        val source = ProtonParser.Source("smoke.conf", """
            [Interface]
            PrivateKey = $key
            Address = 10.2.0.2/32
            [Peer]
            PublicKey = $key
            AllowedIPs = 0.0.0.0/0
            Endpoint = 192.0.2.1:51820
        """.trimIndent())
        val options = ProtonConfExporter.Options(defaultI1 = "<b 0x01020304>")
        for (format in ProtonConfExporter.Format.entries) {
            val batch = ProtonStructuredExporter.convert(listOf(source), options.copy(format = format))
            check(batch.errors.isEmpty() && batch.outputs.size == 1) {
                "Packaged Proton export failed: $format"
            }
            val output = batch.outputs.single()
            check(output.text.isNotBlank())
            when (format) {
                ProtonConfExporter.Format.AWG, ProtonConfExporter.Format.WIRESOCK ->
                    check(output.text.contains("[Interface]") && output.text.contains("[Peer]"))
                ProtonConfExporter.Format.NF_AWG -> {
                    val parsed = ProtonParser.parse(source.copy(text = output.text), nativeAwg = true)
                    check(parsed.awg["ip"] == "quic" && "i1" !in parsed.awg)
                    check(parsed.host == "192.0.2.1" && parsed.port == 51820)
                }
                ProtonConfExporter.Format.CLASH -> check(output.text.contains("proxies:"))
                ProtonConfExporter.Format.XRAY -> check(JSONObject(output.text).has("outbounds"))
            }
        }

        val generator = WarpGenerator(asset)
        val seed = generator.presets.newSeed(Random(42))
        val account = WarpRegistration.Account(key, key, "192.0.2.2", "2001:db8::2")
        val settings = WarpGenerator.Settings(endpointMode = WarpPresets.EndpointMode.CUSTOM,
            customEndpoint = "192.0.2.1:2408", domain = "example.com")
        for (format in WarpGenerator.Format.entries) {
            val output = generator.render(account, seed, settings.copy(format = format))
            check(output.text.isNotBlank()) { "Packaged WARP export failed: $format" }
            when (format) {
                WarpGenerator.Format.AWG, WarpGenerator.Format.WIRESOCK ->
                    check(output.text.contains("[Interface]") && output.text.contains("[Peer]"))
                WarpGenerator.Format.CLASH -> check(output.text.contains("proxies:"))
                WarpGenerator.Format.XRAY -> check(JSONObject(output.text).has("outbounds"))
            }
        }
        val domainOutput = generator.render(account, seed,
            settings.copy(variant = WarpConfExporter.Variant.DOMAIN))
        check(domainOutput.text.contains("I1 = "))
    }
}
