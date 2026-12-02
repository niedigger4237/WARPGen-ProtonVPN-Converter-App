package io.nekohasekai.sagernet.generator.warp

import org.junit.Assert.*
import org.junit.Test

class WindowsCiadpiTest {
    @Test fun independentExeValidation() {
        assertNull(WindowsCiadpi.validate(listOf("--tlsrec", "1+s")))
        assertNotNull(WindowsCiadpi.validate(listOf("--ttl", "256")))
        assertNotNull(WindowsCiadpi.validate(listOf("--port", "1080")))
        assertNull(WindowsCiadpi.validate(listOf("-s1")))
    }

    @Test fun originalProcessStartsAndStopsRepeatedly() {
        for (i in 1..2) {
            val session = WindowsCiadpi.open(DpiStrategySelector.Strategy("none", emptyList())) {}
            try {
                assertTrue(session.port in 1..65535)
                assertEquals(java.net.Proxy.Type.SOCKS, session.proxy.type())
                assertEquals("ciadpi-running", session.status())
            } finally {
                session.close()
            }
            assertTrue(session.status().startsWith("ciadpi-exited"))
        }
    }
}
