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

    @Test fun retiredBackendDoesNotCarryStrategyHistoryIntoDll() {
        val directory = java.nio.file.Files.createTempDirectory("warp-retired-engine-test")
        try {
            val file = directory.resolve("warp-dpi.json")
            val old = org.json.JSONObject().put("backend", "JNI")
                .put("strategy", "tlsrec")
                .put("recent_registration_failures", org.json.JSONObject().put("none", System.currentTimeMillis()))
            java.nio.file.Files.writeString(file, old.toString())
            val store = WindowsDpiSettings(directory) { "" }
            assertEquals(WindowsDpiBackend.DLL, store.backend())
            assertNull(store.preferred(store.settings()))
            assertTrue(store.recentFailures().isEmpty())
            store.save(store.settings())
            assertNull(store.preferred(store.settings()))
            assertTrue(store.recentFailures().isEmpty())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun firstDllFailureDoesNotReviveOldExePreference() {
        val directory = java.nio.file.Files.createTempDirectory("warp-exe-migration-test")
        try {
            val old = org.json.JSONObject().put("backend", "ORIGINAL")
                .put("strategy", "oob")
                .put("recent_registration_failures", org.json.JSONObject().put("none", System.currentTimeMillis()))
            java.nio.file.Files.writeString(directory.resolve("warp-dpi.json"), old.toString())
            val store = WindowsDpiSettings(directory) { "" }
            val settings = store.settings()
            val strategy = store.available(settings).first { it.id == "tlsrec" }
            assertTrue(store.recordFailure(strategy, settings, store.tlsMode(), store.httpMode()))
            assertNull(store.preferred(settings))
            assertEquals(setOf("tlsrec"), store.recentFailures())
        } finally {
            directory.toFile().deleteRecursively()
        }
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
