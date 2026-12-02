package com.niefigger.wptoolkit.generator.warp

import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Bounded complete-body reads, without logging response content or credentials. */
internal object DpiResponse {
    private const val MAX_BODY = 2 * 1024 * 1024

    fun read(response: Response, log: (String) -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        consumeResponse(response, log, output)
        return output.toByteArray()
    }

    // Probe only needs a complete, bounded response, not a retained payload.
    fun drain(response: Response, log: (String) -> Unit): Int =
        consumeResponse(response, log, null)

    private fun consumeResponse(response: Response, log: (String) -> Unit,
                                output: ByteArrayOutputStream?): Int {
        val body = response.body
        val declared = body.contentLength()
        val transfer = response.header("Transfer-Encoding")?.take(80) ?: "none"
        val encoding = response.header("Content-Encoding")?.take(80) ?: "identity"
        val wireEncoding = response.networkResponse?.header("Content-Encoding")?.take(40) ?: "identity"
        val wireLength = response.networkResponse?.header("Content-Length")?.take(24) ?: "unknown"
        // OkHttp transparently decompresses gzip and removes the compressed
        // Content-Length. Check the decoded stream to EOF, never compare its
        // size against the compressed wire length.
        log("Body start: status=${response.code}, contentLength=$declared, transferEncoding=$transfer, contentEncoding=$encoding, wireEncoding=$wireEncoding, wireLength=$wireLength")
        if (!encoding.equals("identity", ignoreCase = true)) {
            throw IOException("Unexpected response content encoding")
        }
        return consumeStream(body.byteStream(), declared, log, output)
    }

    internal fun readStream(input: InputStream, declared: Long, log: (String) -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        consumeStream(input, declared, log, output)
        return output.toByteArray()
    }

    internal fun drainStream(input: InputStream, declared: Long, log: (String) -> Unit): Int =
        consumeStream(input, declared, log, null)

    private fun consumeStream(input: InputStream, declared: Long, log: (String) -> Unit,
                              output: ByteArrayOutputStream?): Int {
        if (declared > MAX_BODY) throw IOException("Response body exceeds limit")
        val buffer = ByteArray(8192)
        var complete = false
        var reads = 0
        var total = 0
        try {
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (count == 0) throw IOException("Response stream made no progress")
                if (total + count > MAX_BODY) throw IOException("Response body exceeds limit")
                output?.write(buffer, 0, count)
                total += count
                reads++
                if (reads <= 8 || reads % 64 == 0) log("Body read: chunk=$count, total=$total")
            }
            if (declared >= 0 && total.toLong() != declared) {
                throw IOException("Incomplete response body")
            }
            complete = true
            return total
        } finally {
            buffer.fill(0)
            log("Body ${if (complete) "complete" else "incomplete"}: bytes=$total, expected=$declared")
        }
    }
}
