package com.niefigger.wptoolkit.generator.proton

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Only allowlisted events and typed errors; never include raw messages or JSON. */
internal object ProtonDiagnostics {
    enum class Code { INVALID_CONFIG, CORE_CREATE, CORE_START, INVALID_EXIT, DNS, TLS, TIMEOUT, HTTP_STATUS, NETWORK, CANCELLED, NATIVE_FAILURE, PROCESS_FAILURE, INVALID_INPUT, NETWORK_CHANGED, EXHAUSTED, UNKNOWN }
    class NetworkChanged : IllegalStateException()
    class NativeFailure(val code: Code) : IllegalStateException(code.name)
    enum class Event { ATTEMPT, VERIFIED, REJECTED, BEGIN, SOURCE_READY, WARP_REGISTER, WARP_REGISTERED, WARP_REUSED, WARP_REGISTER_FAILED, CANDIDATE, PREPARED, WARP_TEST, WARP_OK, WARP_FAILED, PROTON_TEST, PROTON_OK, PROTON_FAILED, SELECTED, SUCCESS, PARTIAL_SUCCESS, FAILURE, CANCELLED, TCP_LOOKUP }
    fun nativeCode(text: String?): Code = Code.entries.firstOrNull { it.name == text } ?: Code.NATIVE_FAILURE
    fun classify(error: Exception): Code = when (error) {
        is NetworkChanged -> Code.NETWORK_CHANGED
        is ProtonAwgSelection.StandaloneExhausted -> Code.EXHAUSTED
        is NativeFailure -> error.code
        is ProtonWarpProbe.Failure -> error.code
        is SocketTimeoutException -> Code.TIMEOUT
        is UnknownHostException -> Code.DNS
        is SSLException -> Code.TLS
        is IllegalArgumentException -> Code.INVALID_INPUT
        is java.io.IOException -> Code.NETWORK
        else -> Code.UNKNOWN
    }
    data class Entry(val event: Event, val code: Code? = null, val ms: Int? = null, val candidate: Int? = null,
                     val attempt: Int? = null, val total: Int? = null, val cached: Boolean? = null,
                     val elapsedMs: Long? = null, val tcpTrace: ProtonTcpEndpointLookup.Trace? = null) {
        fun line(): String = buildString {
            append(event.name)
            if (event == Event.TCP_LOOKUP) tcpTrace?.let { append(" ").append(it.line()) }
            if (attempt != null && total != null && attempt in 1..total && total <= ProtonStandalone.ATTEMPT_LIMIT)
                append(" attempt=").append(attempt).append("/").append(total)
            cached?.let { append(" cached=").append(it) }
            elapsedMs?.let { append(" elapsed_ms=").append(it.coerceAtLeast(0)) }
            code?.let { append(" code=").append(it.name) }
            ms?.takeIf { it in 1..30000 }?.let { append(" ms=").append(it) }
            candidate?.let { i -> ProtonAwgSelection.diagnosticCandidates.getOrNull(i)?.let {
                append(" preset=").append(i + 1).append(" ")
                if (attempt == null && it.nativeProfile == null) append(it.endpoint).append(" ")
                append(it.strategyLabel)
            } }
        }
    }
}
