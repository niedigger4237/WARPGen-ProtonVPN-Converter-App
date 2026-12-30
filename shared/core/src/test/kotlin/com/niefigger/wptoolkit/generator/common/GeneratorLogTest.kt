package com.niefigger.wptoolkit.generator.common

import org.junit.Assert.*
import org.junit.Test

class GeneratorLogTest {
    @Test fun mergeFiltersAndExportsWithoutDroppingStageDetails() {
        val all = GeneratorLog.merge(listOf("100 BEGIN protocol=MASQUE transport=DIRECT", "400 SUCCESS"),
            listOf("200 PROTON_FAILED code=TIMEOUT", "300 PROTON_OK ms=524"))
        assertEquals(listOf(100L, 200L, 300L, 400L), all.map { it.epochMs })
        assertEquals(2, GeneratorLog.filter(all, GeneratorLog.Filter.WARP, "").size)
        assertEquals(2, GeneratorLog.filter(all, GeneratorLog.Filter.PROTON, "").size)
        assertEquals("PROTON_FAILED", GeneratorLog.filter(all, GeneratorLog.Filter.ERRORS, "timeout").single().event)
        assertEquals("PROTON_OK", GeneratorLog.filter(all, GeneratorLog.Filter.ALL, "proton ok").single().event)
        assertTrue(GeneratorLog.export(all).contains("300 [PROTON] PROTON_OK ms=524"))
    }

    @Test fun exportIncludesOnlyBoundedBuildMetadataEvenWithNoMatches() {
        val sha = "abcdef1234".repeat(4)
        val build = GeneratorLog.Build("1.2-preview", sha, 12, 35)
        val text = GeneratorLog.export(emptyList(), build, filtered = true)
        for (field in listOf("version=1.2-preview", "versionCode=12", "git=$sha", "android_api=35",
                "okhttp=" + okhttp3.OkHttp.VERSION, "default_tls_provider=", "filtered=true")) {
            assertTrue(text.contains(field))
        }
        val invalid = GeneratorLog.Build("ver\nAuthorization: hidden", "device-secret").header
        assertTrue("version=unknown" in invalid && "git=unknown" in invalid)
        assertFalse("hidden" in invalid || "secret" in invalid)
    }

    @Test fun boundedStreamsMalformedRowsAndWarningClassification() {
        val all = GeneratorLog.merge((1..210).map { "$it BEGIN" },
            listOf("bad", "10 CANCELLED", "11 PARTIAL_SUCCESS", "12 PREFLIGHT_UNAVAILABLE"))
        assertEquals(203, all.size)
        assertEquals(3, GeneratorLog.filter(all, GeneratorLog.Filter.ERRORS, "").size)
        assertEquals(11L, all.first { it.source == GeneratorLog.Source.WARP }.epochMs)
    }
}
