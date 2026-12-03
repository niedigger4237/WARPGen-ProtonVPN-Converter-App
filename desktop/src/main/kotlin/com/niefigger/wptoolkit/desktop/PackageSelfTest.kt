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

/** Exercises the actual packaged classpath and runtime without network access. */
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
            Files.writeString(marker, "OK")
            0
        } catch (failure: Throwable) {
            Files.writeString(marker, failure.stackTraceToString())
            1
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
