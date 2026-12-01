package io.nekohasekai.sagernet.generator.warp

import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Bounded complete-body reads, without logging response content or credentials. */
internal object WindowsDpiResponse {
    private const val MAX_BODY = 2 * 1024 * 1024

    fun read(response: Response, log: (String) -> Unit): ByteArray {
        val body = response.body
        val declared = body?.contentLength() ?: 0L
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
        if (body == null) {
            log("Body complete: bytes=0")
            return ByteArray(0)
        }
        return readStream(body.byteStream(), declared, log)
    }

    internal fun readStream(input: InputStream, declared: Long, log: (String) -> Unit): ByteArray {
        if (declared > MAX_BODY) throw IOException("Response body exceeds limit")
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var complete = false
        var reads = 0
        try {
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (count == 0) continue
                if (output.size() + count > MAX_BODY) throw IOException("Response body exceeds limit")
                output.write(buffer, 0, count)
                reads++
                if (reads <= 8 || reads % 64 == 0) log("Body read: chunk=$count, total=${output.size()}")
            }
            if (declared >= 0 && output.size().toLong() != declared) {
                throw IOException("Incomplete response body")
            }
            complete = true
            return output.toByteArray()
        } finally {
            log("Body ${if (complete) "complete" else "incomplete"}: bytes=${output.size()}, expected=$declared")
        }
    }
}
