package io.nekohasekai.sagernet.generator.warp

import org.junit.Assert.*
import org.junit.Test

class WindowsDpiSelectionTest {
    @Test fun recentRegistrationFailuresRankAfterFreshCandidates() {
        val candidates = listOf("none", "tlsrec", "oob", "f5").map { DpiStrategySelector.Strategy(it, emptyList()) }
        assertEquals(listOf("none", "oob", "f5", "tlsrec"),
            WindowsDpiSelection.order(candidates, "tlsrec", setOf("tlsrec")).map { it.id })
        assertEquals(listOf("f5", "none", "tlsrec", "oob"),
            WindowsDpiSelection.order(candidates, "f5", emptySet()).map { it.id })
    }

    @Test fun twoCompleteProbesAreRequired() {
        val attempts = mutableListOf<Int>()
        assertFalse(WindowsDpiSelection.repeatProbe({}) { attempts.add(it); it == 1 })
        assertEquals(listOf(1, 2), attempts)
        attempts.clear()
        assertFalse(WindowsDpiSelection.repeatProbe({}) { attempts.add(it); false })
        assertEquals(listOf(1), attempts)
        assertTrue(WindowsDpiSelection.repeatProbe({}) { true })
    }

    @Test fun rejectBlockAndRateLimitStatuses() {
        for (code in listOf(301, 403, 429, 451, 500)) assertFalse(WindowsDpiSelection.acceptableProbeStatus(code))
        for (code in listOf(200, 404, 405)) assertTrue(WindowsDpiSelection.acceptableProbeStatus(code))
    }

    @Test fun failedStrategyHistoryPersistsAndCanBeCleared() {
        val directory = java.nio.file.Files.createTempDirectory("warp-selection-test")
        try {
            val store = WindowsDpiSettings(directory) { "" }
            val settings = store.settings()
            val tls = store.tlsMode()
            val http = store.httpMode()
            val strategy = store.available(settings).first { it.id == "tlsrec" }
            assertTrue(store.recordFailure(strategy, settings, tls, http))
            val reopened = WindowsDpiSettings(directory) { "" }
            assertTrue("tlsrec" in reopened.recentFailures())
            reopened.save(settings, forget = true)
            assertTrue(reopened.recentFailures().isEmpty())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
