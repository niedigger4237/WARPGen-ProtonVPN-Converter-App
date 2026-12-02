package com.niefigger.wptoolkit.generator.warp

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

    @Test fun transparentGzipIsReadToDecodedEof() {
        val plain = "test data ".repeat(145).toByteArray()
        val compressed = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.GZIPOutputStream(output).use { it.write(plain) }
        }.toByteArray()
        val listener = java.net.ServerSocket(0, 1, java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        listener.soTimeout = 5000
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val task = executor.submit {
            listener.accept().use { socket ->
                socket.soTimeout = 5000
                val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                var gzip = false
                while (true) {
                    val line = reader.readLine() ?: error("Request ended")
                    if (line.isEmpty()) break
                    if (line.equals("Accept-Encoding: gzip", ignoreCase = true)) gzip = true
                }
                assertTrue("OkHttp must offer gzip", gzip)
                socket.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: ${compressed.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    write(compressed)
                    flush()
                }
            }
        }
        val client = okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
        try {
            val request = okhttp3.Request.Builder().url("http://127.0.0.1:${listener.localPort}/").build()
            val logs = mutableListOf<String>()
            client.newCall(request).execute().use { response ->
                assertArrayEquals(plain, WindowsDpiResponse.read(response, logs::add))
            }
            task.get(6, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(logs.any { it.contains("wireEncoding=gzip") })
            assertTrue(logs.last().contains("Body complete"))
        } finally {
            listener.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            executor.shutdownNow()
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
