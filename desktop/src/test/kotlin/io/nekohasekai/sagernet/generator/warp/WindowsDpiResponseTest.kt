package io.nekohasekai.sagernet.generator.warp

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class WindowsDpiResponseTest {
    @Test fun completeKnownAndUnknownLengthBodies() {
        val data = "test body".toByteArray()
        for (length in listOf(data.size.toLong(), -1L)) {
            val logs = mutableListOf<String>()
            assertArrayEquals(data, WindowsDpiResponse.readStream(ByteArrayInputStream(data), length, logs::add))
            assertTrue(logs.last().contains("Body complete"))
        }
    }

    @Test fun truncatedResponseIsNotSuccessful() {
        val logs = mutableListOf<String>()
        val failure = runCatching {
            WindowsDpiResponse.readStream(ByteArrayInputStream(byteArrayOf(1, 2)), 5, logs::add)
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(logs.last().contains("Body incomplete: bytes=2, expected=5"))
    }

    @Test fun oversizedDeclaredBodyIsRejected() {
        val failure = runCatching {
            WindowsDpiResponse.readStream(ByteArrayInputStream(byteArrayOf()), 3_000_000L) {}
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun bundledLinuxFlagsAreRemovedButCustomArgsRemainUntouched() {
        val args = listOf("--split", "1", "-S", "--drop-sack", "-Z")
        val bundled = DpiStrategySelector.Strategy("manager-test", args)
        assertEquals(listOf("--split", "1"), WindowsDpiCompatibility.adapt(bundled).arguments)
        val custom = bundled.copy(id = "custom-test")
        assertEquals(args, WindowsDpiCompatibility.adapt(custom).arguments)
        val unsupportedOnly = bundled.copy(arguments = listOf("-S"))
        assertEquals(unsupportedOnly, WindowsDpiCompatibility.adapt(unsupportedOnly))
    }
}
