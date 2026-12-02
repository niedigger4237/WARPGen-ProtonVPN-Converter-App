package io.nekohasekai.sagernet.generator.warp

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

class WindowsCiadpiDllTest {
    @Test fun nativeLibraryStartsAndStopsThroughJni() {
        val direct = DpiStrategySelector.Strategy("none", emptyList())
        val tlsrec = DpiStrategySelector.Strategy("tlsrec", listOf("--tlsrec", "1+s"))
        assertFalse(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("fake", listOf("--fake", "-1"))))
        assertFalse(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("fake-short", listOf("-f-1"))))
        assertFalse(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("restricted", listOf("--port", "1080"))))
        assertFalse(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("custom-test", listOf("--split", "1"))))
        val split = DpiStrategySelector.Strategy("s1", listOf("--split", "1+s"))
        val auto = DpiStrategySelector.Strategy("manager-43", listOf("-s1", "-d3+s", "-a1", "-At,r,s,c", "-r1+s", "-a1"))
        for (strategy in listOf(direct, tlsrec, split, auto, direct)) {
            val session = WindowsCiadpiDll.open(strategy) {}
            try {
                assertEquals("ciadpi-dll-running", session.status())
                Socket(Proxy.NO_PROXY).use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", session.port), 2000)
                    socket.soTimeout = 2000
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    assertEquals(5, socket.getInputStream().read())
                    assertEquals(0, socket.getInputStream().read())
                }
            } finally {
                session.close()
            }
            assertEquals("ciadpi-dll-stopped", session.status())
            session.close()
        }
    }
}
