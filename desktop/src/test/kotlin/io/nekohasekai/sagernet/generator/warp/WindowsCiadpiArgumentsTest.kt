package io.nekohasekai.sagernet.generator.warp

import org.junit.Assert.*
import org.junit.Test

class WindowsCiadpiArgumentsTest {
    @Test fun catalogNormalizesWithoutNativeLibrary() {
        val imported = requireNotNull(javaClass.classLoader.getResourceAsStream("generator/byedpi-manager/strategies.tsv"))
            .bufferedReader().use { DpiStrategyCatalog.imported(it.readText()) }
        val catalog = DpiStrategyCatalog.strategies + imported
        assertEquals(78, catalog.size)
        for (strategy in catalog) {
            assertNull(strategy.id, WindowsCiadpiArguments.error(WindowsDpiCompatibility.adapt(strategy).arguments))
        }
    }

    @Test fun restrictProcessAndListenerOptions() {
        for (args in listOf(listOf("--port", "1080"), listOf("-i0.0.0.0"),
            listOf("--fake-data", "file"), listOf("--split", "--help"),
            listOf("--split="), listOf("--fake-sni", "bad host"), listOf("--md5sig"))) {
            assertNotNull(args.toString(), WindowsCiadpiArguments.error(args))
        }
        assertEquals(listOf("--split=1", "--fake=-1", "--fake-sni=google.com"),
            WindowsCiadpiArguments.normalize(listOf("-s1", "--fake", "-1", "-n", "{sni}")))
    }
}
