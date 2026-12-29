package com.niefigger.wptoolkit.generator.warp

import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Standalone JVM worker. Test-only AES key arrives over a pipe, outside argv and the filesystem.
fun main(args: Array<String>) = runBlocking {
    val (directory, id, phase) = args
    val key = SecretKeySpec(Base64.getDecoder().decode(readln()), "AES")
    val store = MasqueStrategyCache(File(directory, "protected"), object : MasqueProtection {
        override fun seal(data: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(data)
        }

        override fun open(blob: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            return cipher.doFinal(blob, 12, blob.size - 12)
        }
    }, install = { temp, target ->
        java.nio.file.Files.move(temp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    })
    val account = MasqueAccount("unused", "example", "172.16.0.2", "2001:db8::1",
        "162.159.198.1", 443, "synthetic", "unused")
    val candidate = MasqueChoice(MasqueExporter.Format.NF_CORE, MasqueExporter.Http.H2,
        MasqueEdge("162.159.198.2", 443), null, "www.microsoft.com")
    suspend fun lookup(n: Int) = requireNotNull(store.lookup(account, requireNotNull(
        MasqueNetwork.capture("process-$phase-$id", "test", "net-$n", true, false, listOf("gateway"))),
        "test", listOf(MasqueCandidate(candidate, "TEST"))))
    if (phase == "verify") {
        for (i in 0..4) {
            val t = lookup(i)
            check(t.candidate == candidate && (if (i == 0) t.latency in 1..4 else t.latency == i))
        }
        check(lookup(5).candidate == null)
        println("reopen=5 isolated=1")
    } else {
        val ticket = lookup(if (phase == "race") 0 else id.toInt())
        check(ticket.candidate == null)
        println("ready")
        check(readln() == "start")
        val ok = store.remember(ticket, candidate, id.toInt(), System.currentTimeMillis())
        println("saved=$ok")
    }
    Unit
}
