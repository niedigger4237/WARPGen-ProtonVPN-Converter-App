package com.niefigger.wptoolkit.generator.warp

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class RegistrationCallsTest {
    @Test fun cancellationPreventsRequestExecution() {
        val calls = RegistrationCalls()
        val call = OkHttpClient().newCall(Request.Builder().url("https://example.invalid/").build())
        calls.cancel()
        try {
            calls.execute(call) { fail("Cancelled call must not execute") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertFalse(call.isExecuted())
        }
    }
}
