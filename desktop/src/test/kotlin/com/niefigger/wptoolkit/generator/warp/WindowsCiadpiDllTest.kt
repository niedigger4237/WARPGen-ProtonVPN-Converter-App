package com.niefigger.wptoolkit.generator.warp

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

class WindowsCiadpiDllTest {
    @Test fun nativeLibraryStartsAndStopsThroughJni() {
        val direct = DpiStrategySelector.Strategy("none", emptyList())
        val tlsrec = DpiStrategySelector.Strategy("tlsrec", listOf("--tlsrec", "1+s"))
        assertTrue(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("fake", listOf("--fake", "-1"))))
        assertTrue(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("fake-short", listOf("-f-1"))))
        assertFalse(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("restricted", listOf("--port", "1080"))))
        assertTrue(WindowsCiadpiDll.supports(DpiStrategySelector.Strategy("custom-test", listOf("--split", "1"))))
        val split = DpiStrategySelector.Strategy("s1", listOf("--split", "1+s"))
        val auto = DpiStrategySelector.Strategy("manager-43", listOf("-s1", "-d3+s", "-a1", "-At,r,s,c", "-r1+s", "-a1"))
        val fake = DpiStrategySelector.Strategy("f8", listOf("--fake", "-1", "--ttl", "8"))
        for (strategy in listOf(direct, tlsrec, split, auto, fake, direct)) {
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

    @Test fun customValidationUsesOriginalParserAndRestoresState() {
        val valid = listOf("--split", "1", "--tlsrec", "1+s")
        assertNull(WindowsCiadpiDll.validate(valid))
        for (invalid in listOf(
            listOf("--port", "1080"),
            listOf("--split", "1:999999"),
            listOf("--tlsrec", "1+invalid"),
            listOf("--ttl", "256"),
            listOf("--fake-sni", "not a hostname"),
            listOf("--md5sig")
        )) {
            assertNotNull(invalid.toString(), WindowsCiadpiDll.validate(invalid))
            assertNull(WindowsCiadpiDll.validate(valid))
        }
        WindowsCiadpiDll.open(DpiStrategySelector.Strategy("custom-test", valid)) {}.use {
            assertEquals("ciadpi-dll-running", it.status())
            assertNotNull(WindowsCiadpiDll.validate(valid))
        }
        assertNull(WindowsCiadpiDll.validate(valid))
    }

    @Test fun everyAdaptedCatalogStrategyStartsAndStops() {
        val imported = requireNotNull(javaClass.classLoader.getResourceAsStream("generator/byedpi-manager/strategies.tsv"))
            .bufferedReader().use { DpiStrategyCatalog.imported(it.readText()) }
        val catalog = DpiStrategyCatalog.strategies + imported
        assertEquals(78, catalog.size)
        for (original in catalog) {
            val strategy = WindowsDpiCompatibility.adapt(original)
            assertTrue("Unsupported catalog strategy: ${strategy.id}", WindowsCiadpiDll.supports(strategy))
            WindowsCiadpiDll.open(strategy) {}.use { session ->
                assertEquals(strategy.id, "ciadpi-dll-running", session.status())
            }
        }
    }

    @Test fun packagedLauncherIgnoresDevelopmentLibraryOverride() {
        val root = java.nio.file.Path.of("portable").toAbsolutePath().normalize()
        val working = java.nio.file.Path.of("other").toAbsolutePath()
        val override = working.resolve("unrelated.dll")
        assertEquals(root.resolve("app/ciadpi.dll"),
            WindowsCiadpiDll.libraryPath(root.resolve("WPToolkit.exe").toString(), override.toString(), working))
        assertEquals(override, WindowsCiadpiDll.libraryPath(null, override.toString(), working))
        assertEquals(working.resolve("build/ciadpi/ciadpi.dll"),
            WindowsCiadpiDll.libraryPath(null, null, working))
    }
}
