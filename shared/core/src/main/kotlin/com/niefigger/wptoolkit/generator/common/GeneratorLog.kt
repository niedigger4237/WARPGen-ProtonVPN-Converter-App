package com.niefigger.wptoolkit.generator.common

/** Read-only projection of the two bounded, already allowlisted diagnostic streams.
 * No configuration, exception message, account information or extra persistence. */
internal object GeneratorLog {
    enum class Source { WARP, PROTON }
    enum class Level { INFO, SUCCESS, WARNING, ERROR }
    enum class Filter { ALL, WARP, MASQUE, PROTON, ERRORS }
    data class Entry(val epochMs: Long, val source: Source, val event: String, val detail: String) {
        val level: Level get() = when (event) {
            "FAILED", "FAILURE", "WARP_FAILED", "PROTON_FAILED", "WARP_REGISTER_FAILED", "INVALID_SETTINGS" -> Level.ERROR
            "MASQUE_TLS", "MASQUE_CONNECTION", "MASQUE_HTTPS", "MASQUE_DNS", "MASQUE_CONFIG",
            "MASQUE_CONNECT_IP", "MASQUE_EXHAUSTED", "MASQUE_TIMEOUT", "MASQUE_NETWORK_CHANGED",
            "CANCELLED", "PREFLIGHT_UNAVAILABLE", "PARTIAL_SUCCESS" -> Level.WARNING
            "MASQUE_SELECTED", "SUCCESS", "REGISTERED", "WARP_REGISTERED", "WARP_OK", "PROTON_OK", "SELECTED", "CACHE_HIT" -> Level.SUCCESS
            else -> Level.INFO
        }
        val title: String get() = event.lowercase(java.util.Locale.ROOT).replace('_', ' ').replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        fun line(): String = "$epochMs [${source.name}] $event" + if (detail.isEmpty()) "" else " $detail"
    }

    private fun parse(source: Source, line: String): Entry? {
        val parts = line.split(' ', limit = 3)
        val time = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val event = parts.getOrNull(1)?.takeIf { it.matches(Regex("[A-Z_]+")) } ?: return null
        return Entry(time, source, event, parts.getOrElse(2) { "" })
    }

    fun merge(warp: List<String>, proton: List<String>): List<Entry> =
        (warp.takeLast(200).mapNotNull { parse(Source.WARP, it) } +
            proton.takeLast(200).mapNotNull { parse(Source.PROTON, it) })
            .sortedBy { it.epochMs }

    fun filter(entries: List<Entry>, filter: Filter, query: String): List<Entry> =
        entries.filter { entry ->
            (when (filter) {
                Filter.ALL -> true
                Filter.WARP -> entry.source == Source.WARP
                Filter.MASQUE -> entry.source == Source.WARP && (entry.event.startsWith("MASQUE_") || "protocol=MASQUE" in entry.detail)
                Filter.PROTON -> entry.source == Source.PROTON
                Filter.ERRORS -> entry.level == Level.ERROR || entry.level == Level.WARNING
            }) && (query.isBlank() || entry.line().contains(query.trim(), ignoreCase = true) ||
                entry.title.contains(query.trim(), ignoreCase = true))
        }

    // No device, package paths, network identifiers, provider descriptions or free-form values.
    class Build(version: String, revision: String, code: Int? = null, api: Int? = null) {
        val header = buildString {
            append("version=").append(version.takeIf { it.matches(Regex("[0-9A-Za-z.+_-]{1,40}")) } ?: "unknown")
            code?.let { append(" versionCode=").append(it) }
            append(" git=").append(revision.takeIf { it.matches(Regex("[a-f0-9]{40}")) } ?: "unknown")
            api?.let { append(" android_api=").append(it) }
            append(" okhttp=").append(okhttp3.OkHttp.VERSION)
            val provider = runCatching { javax.net.ssl.SSLContext.getInstance("TLS").provider.name }.getOrNull()
            append(" default_tls_provider=").append(when (provider) {
                "AndroidOpenSSL", "Conscrypt", "SunJSSE", "GmsCore_OpenSSL", "BCJSSE" -> provider
                else -> "other"
            })
        }
    }

    fun export(entries: List<Entry>, build: Build? = null, filtered: Boolean = false): String =
        "WP Toolkit unified diagnostics v2 (epoch milliseconds)\n" +
            (build?.let { it.header + " filtered=" + filtered + "\n" } ?: "") +
            entries.joinToString("\n") { it.line() }
}
