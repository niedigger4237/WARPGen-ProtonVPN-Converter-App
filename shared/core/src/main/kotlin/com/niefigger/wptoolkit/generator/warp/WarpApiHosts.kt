package com.niefigger.wptoolkit.generator.warp

import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Choose a modern API host using only read-only requests. Never replay POST. */
internal object WarpApiHosts {
    val ordered = listOf("api.devices.cloudflare.com", "api.cloudflareclient.com")

    fun select(checkCancelled: () -> Unit, checkRateLimit: () -> Unit,
               probe: (String) -> Unit): String {
        var lastFailure: IOException? = null
        for (host in ordered) {
            checkCancelled()
            checkRateLimit()
            try {
                probe(host)
                checkCancelled()
                checkRateLimit()
                return host
            } catch (e: IOException) {
                checkCancelled()
                checkRateLimit()
                // Certificate and peer verification errors must remain terminal.
                if (e is SSLHandshakeException || e is SSLPeerUnverifiedException) throw e
                lastFailure = e
            }
        }
        throw IOException("No WARP API host is reachable", lastFailure)
    }
}
