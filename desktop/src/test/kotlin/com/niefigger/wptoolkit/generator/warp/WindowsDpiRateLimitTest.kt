package com.niefigger.wptoolkit.generator.warp

import org.junit.Assert.*
import org.junit.Test

class WindowsDpiRateLimitTest {
    @Test fun retryAfterSupportsSecondsAndHttpDate() {
        assertEquals(61000L, WindowsDpiRateLimit.retryAt("60", 1000L))
        assertEquals(1445412480000L, WindowsDpiRateLimit.retryAt("Wed, 21 Oct 2015 07:28:00 GMT", 1000L))
        assertNull(WindowsDpiRateLimit.retryAt("-1", 1000L))
        assertNull(WindowsDpiRateLimit.retryAt("unknown", 1000L))
        assertNull(WindowsDpiRateLimit.retryAt(null, 1000L))
    }

    @Test fun rateLimitEscapesStrategySelection() {
        val candidate = DpiStrategySelector.Strategy("test", emptyList())
        var opened = 0
        var closed = 0
        try {
            DpiStrategySelector.withWorkingStrategy(
                listOf(candidate, candidate.copy(id = "next")), null,
                { opened++; AutoCloseable { closed++ } }, {}, { _, _, _ -> },
                { WindowsDpiRateLimit.rejectIfLimited(429, null, "GET") {}; true },
                { _, _ -> fail("Registration must not start") }
            )
            fail("Expected HTTP 429")
        } catch (e: WindowsDpiRateLimited) {
            assertEquals(1, opened)
            assertEquals(1, closed)
            assertNull(e.retryAtMillis)
        }
    }
}
