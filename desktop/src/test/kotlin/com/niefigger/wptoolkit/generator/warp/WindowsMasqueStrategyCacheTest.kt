package com.niefigger.wptoolkit.generator.warp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WindowsMasqueStrategyCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun dpapiReopenTamperAndReplace() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val path = temp.root.toPath().resolve("test-cache.dpapi")
        val user = MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
            "172.16.0.2", "2001:db8::1", "162.159.198.1", 443, "synthetic-device", "synthetic-token")
        val choice = MasqueChoice(MasqueExporter.Format.NF_CORE, MasqueExporter.Http.AUTO,
            MasqueEdge(user.server, 443), MasqueEdge("162.159.198.2", 443), "www.microsoft.com")
        val link = MasqueNetwork.capture("adapter", "windows", "test-network", true, true, listOf("fake-route"))!!
        suspend fun lookup() = windowsMasqueCache(path).lookup(user, link, "test", listOf(MasqueCandidate(choice, "AUTO")))!!
        val file = path.toFile()
        repeat(2) {
            assertNull(lookup().candidate)
            assertTrue(windowsMasqueCache(path).remember(lookup(), choice, 18, System.currentTimeMillis()))
            assertEquals(choice, lookup().candidate)
            val bytes = file.readBytes()
            assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(choice.sni))
            bytes[bytes.lastIndex]++
            file.writeBytes(bytes)
        }
        windowsMasqueCache(path).clear()
        assertNull(lookup().candidate)
    }
}
