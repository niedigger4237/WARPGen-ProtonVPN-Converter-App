package com.niefigger.wptoolkit.generator.warp

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Fake registration and deterministic probe. Counts logical attempts only.
 * Run each size and mode in a fresh JVM for measurements. */
class MasqueResourceTest {
    @Test fun lifecycle() = runBlocking {
        val n = System.getenv("WG_CYCLES")?.toInt() ?: 20
        require(n in 1..1000)
        val register = AtomicInteger()
        val mode = MasqueMode.valueOf(System.getenv("WG_MODE") ?: "ADAPTIVE")
        val user = MasqueAccount.validated(MasqueKeys.generate().privateKeyDer, MasqueKeys.generate().publicKeyDer,
            "172.16.0.2", "2001:db8::1", "162.159.198.1", 443, "device-id", "secret-token")
        var live = 0
        var calls = 0
        val model = WarpViewModel({ name -> javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().use { it.readText() } },
            this, registerMasqueNetwork = { register.incrementAndGet(); user }, network = { 1 }, probe = {
                check(++live == 1)
                try { ++calls; 22 } finally { live-- }
            })
        model.protocol(WarpViewModel.Protocol.MASQUE)
        model.options(MasqueOptions(mode = mode, budget = 6))
        suspend fun cycle() {
            model.generate()
            val result = model.state.first { !it.busy }
            assertNotNull(result.output)
            model.editConfiguration()
        }
        fun memory(): Long {
            System.gc()
            return Runtime.getRuntime().run { totalMemory() - freeMemory() }
        }
        fun fds() = File("/proc/self/fd").list()?.size ?: -1
        withTimeout(120000) {
            repeat(10) { cycle() }
            calls = 0
            val before = memory()
            val fd = fds()
            val start = System.nanoTime()
            repeat(n) { cycle() }
            val elapsed = (System.nanoTime() - start) / 1000
            assertEquals(1, register.get())
            assertEquals(0, live)
            assertEquals(n * when (mode) {
                MasqueMode.ADAPTIVE -> 1
                MasqueMode.EXHAUSTIVE -> 6
                else -> 0
            }, calls)
            assertTrue(model.logs.value.size <= 200)
            model.dispose()
            assertNull(model.state.value.output)
            assertTrue(model.logs.value.isEmpty())
            val after = memory()
            println("WG,$mode,$n,$elapsed,$before,$after,$fd,${fds()},$register,$calls,$live")
        }
    }
}
