package com.niefigger.wptoolkit.generator.warp

import org.json.JSONArray
import org.json.JSONObject

/** Exports node fragments, not a complete client configuration. */
internal object MasqueExporter {
    enum class Format { SING_BOX_LX, MIHOMO, XRAY }
    enum class Http { AUTO, H3, H2 }
    data class Settings(val format: Format = Format.SING_BOX_LX, val http: Http = Http.AUTO)

    fun allowedHttp(format: Format): List<Http> =
        if (format == Format.SING_BOX_LX) Http.entries else listOf(Http.H3, Http.H2)

    fun render(account: MasqueAccount, settings: Settings): WarpConfExporter.Output {
        require(settings.http in allowedHttp(settings.format)) { "Unsupported MASQUE transport for selected client" }
        val http = settings.http.name.lowercase(java.util.Locale.ROOT)
        val v4 = account.ipv4.takeIf { it.isNotEmpty() }?.let { cidr(it, 32) }
        val v6 = account.ipv6.takeIf { it.isNotEmpty() }?.let { cidr(it, 128) }
        val addresses = listOfNotNull(v4, v6)
        require(addresses.isNotEmpty())
        val label = "warp-masque-$http"
        return when (settings.format) {
            Format.SING_BOX_LX -> {
                val node = JSONObject().put("type", "masque").put("tag", label)
                    .put("server", account.server).put("server_port", account.port)
                    .put("profile", "cloudflare").put("vhttp", http)
                    .put("private_key", account.privateKeyDer).put("public_key", account.serverPublicKeyDer)
                    .put("mtu", 1280)
                    .put("tls", JSONObject().put("server_name", "consumer-masque.cloudflareclient.com"))
                v4?.let { node.put("ip", it) }
                v6?.let { node.put("ipv6", it) }
                WarpConfExporter.Output("$label-sing-box-lx.json", node.toString(2))
            }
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
                WarpConfExporter.Output("$label-mihomo.yaml", yaml)
            }
            Format.XRAY -> {
                val warp = JSONObject().put("privateKey", account.privateKeyDer)
                    .put("publicKey", account.serverPublicKeyDer)
                    .put("address", JSONArray(addresses))
                val stream = JSONObject().put("network", "masque").put("security", "tls")
                    .put("masqueSettings", JSONObject().put("warp", warp))
                    .put("tlsSettings", JSONObject()
                        .put("serverName", "consumer-masque.cloudflareclient.com")
                        .put("alpn", JSONArray(listOf(http))))
                val node = JSONObject().put("protocol", "masque").put("tag", label)
                    .put("settings", JSONObject().put("address", account.server).put("port", account.port))
                    .put("streamSettings", stream)
                WarpConfExporter.Output("$label-xray.json", node.toString(2))
            }
        }
    }

    private fun cidr(value: String, bits: Int): String =
        value.substringBefore('/') + "/$bits"
}
