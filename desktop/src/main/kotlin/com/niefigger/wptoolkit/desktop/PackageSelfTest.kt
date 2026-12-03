package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.proton.ProtonPresets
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
            Files.writeString(marker, "OK")
            0
        } catch (failure: Throwable) {
            Files.writeString(marker, failure.stackTraceToString())
            1
        }
    }
}
