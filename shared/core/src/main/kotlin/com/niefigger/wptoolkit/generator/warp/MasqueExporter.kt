package com.niefigger.wptoolkit.generator.warp

import org.json.JSONArray
import org.json.JSONObject

/** Exports node fragments, not a complete client configuration. */
internal object MasqueExporter {
    enum class Format { NF_CORE, MIHOMO, XRAY }
    enum class Http { H3, H2 }
    data class Settings(val format: Format = Format.MIHOMO, val http: Http = Http.H3)

    // NF Core's current MASQUE build flag is disabled and its profile path
    // re-enrolls a fresh key. Do not advertise an incompatible static export.
    val availableFormats = listOf(Format.MIHOMO, Format.XRAY)

    fun allowedHttp(format: Format): List<Http> =
        if (format in availableFormats) Http.entries else emptyList()

    fun render(account: MasqueAccount, settings: Settings): WarpConfExporter.Output {
        require(settings.format in availableFormats) { "NF Core MASQUE import is not enabled yet" }
        require(settings.http in allowedHttp(settings.format)) { "Unsupported MASQUE transport for selected client" }
        val http = settings.http.name.lowercase(java.util.Locale.ROOT)
        val v4 = account.ipv4.takeIf { it.isNotEmpty() }?.let { cidr(it, 32) }
        val v6 = account.ipv6.takeIf { it.isNotEmpty() }?.let { cidr(it, 128) }
        val addresses = listOfNotNull(v4, v6)
        require(addresses.isNotEmpty())
        val label = "warp-masque-$http"
        return when (settings.format) {
            Format.NF_CORE -> error("NF Core MASQUE import is not enabled yet")
            Format.MIHOMO -> {
                // All scalar strings are JSON-quoted (valid YAML double-quoted scalars).
                fun q(s: String) = JSONObject.quote(s)
                val yaml = buildString {
                    appendLine("proxies:")
                    appendLine("  - name: ${q(label)}")
                    appendLine("    type: masque")
                    appendLine("    server: ${q(account.server)}")
                    appendLine("    port: ${account.port}")
                    appendLine("    private-key: ${q(account.privateKeyDer)}")
                    appendLine("    public-key: ${q(account.serverPublicKeyDer)}")
                    v4?.let { appendLine("    ip: ${q(it)}") }
                    v6?.let { appendLine("    ipv6: ${q(it)}") }
                    appendLine("    mtu: 1280")
                    appendLine("    udp: true")
                    appendLine("    sni: consumer-masque.cloudflareclient.com")
                    appendLine("    network: ${if (settings.http == Http.H2) "h2" else "quic"}")
                }
                WarpConfExporter.Output("$label-mihomo.yaml", yaml, account.privateKeyDer)
            }
            Format.XRAY -> {
                val warp = JSONObject().put("privateKey", account.privateKeyDer)
                    .put("publicKey", account.serverPublicKeyDer)
                    .put("address", JSONArray(addresses))
                val stream = JSONObject().put("method", "masque").put("security", "tls")
                    .put("masqueSettings", JSONObject().put("warp", warp))
                    .put("tlsSettings", JSONObject()
                        .put("serverName", "consumer-masque.cloudflareclient.com")
                        .put("alpn", JSONArray(listOf(http))))
                val node = JSONObject().put("protocol", "masque").put("tag", label)
                    .put("settings", JSONObject().put("address", account.server).put("port", account.port))
                    .put("streamSettings", stream)
                WarpConfExporter.Output("$label-xray.json", node.toString(2), account.privateKeyDer)
            }
        }
    }

    private fun cidr(value: String, bits: Int): String =
        value.substringBefore('/') + "/$bits"
}
