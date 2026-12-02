package com.niefigger.wptoolkit.generator.warp

import okhttp3.Response
import java.io.InputStream

/** Desktop diagnostics use the same bounded body reader as Android. */
internal object WindowsDpiResponse {
    fun read(response: Response, log: (String) -> Unit): ByteArray =
        DpiResponse.read(response, log)

    internal fun readStream(input: InputStream, declared: Long, log: (String) -> Unit): ByteArray =
        DpiResponse.readStream(input, declared, log)
}
