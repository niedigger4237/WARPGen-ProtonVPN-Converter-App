package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.warp.WarpApi
import com.niefigger.wptoolkit.generator.warp.WarpGenerator
import com.niefigger.wptoolkit.generator.warp.WarpPresets
import com.niefigger.wptoolkit.generator.warp.WarpConfExporter
import com.niefigger.wptoolkit.generator.warp.WarpRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Use the existing WARP AWG generator, not MASQUE credentials.
 * A generated configuration is not proof of server/path compatibility. */
internal object ProtonAwgPreparation {
    class Session(readAsset: (String) -> String,
                  private val register: suspend (WarpApi.Connection) -> WarpRegistration.Account = { WarpApi.register(it) }) {
        private val generator = WarpGenerator(readAsset)
        private val mutex = Mutex()
        private var account: WarpRegistration.Account? = null

        fun standaloneDomains() = generator.presets.nativeAwgDomains()

        fun candidates(preferred: ProtonAwgSelection.Candidate?) =
            ProtonAwgSelection.pooledCandidates(generator.presets.nativeAwgDomains(), preferred)

        suspend fun prepare(proton: ProtonNativeExporter.Output,
                            connection: WarpApi.Connection = WarpApi.Connection.Direct,
                            candidate: ProtonAwgSelection.Candidate = ProtonAwgSelection.DEFAULT,
                            report: (ProtonDiagnostics.Entry) -> Unit = {}): ProtonMasqueChain.Prepared =
            mutex.withLock {
                validateInner(proton)
                val settings = WarpGenerator.Settings(endpointMode = WarpPresets.EndpointMode.CUSTOM,
                    customEndpoint = candidate.endpoint, variant = candidate.variant,
                    nativeProfile = candidate.nativeProfile, domain = candidate.nativeDomain.orEmpty())
                withContext(Dispatchers.Default) { generator.validate(settings) }
                currentCoroutineContext().ensureActive()
                val enrolled = account?.also { report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REUSED)) }
                    ?: run {
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTER))
                        val registered = try { register(connection) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTER_FAILED, ProtonDiagnostics.classify(e)))
                            throw e
                        }
                        registered.also {
                            account = it
                            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.WARP_REGISTERED))
                        }
                    }
                val prepared = withContext(Dispatchers.Default) {
                    val output = generator.render(enrolled, generator.presets.newSeed(), settings)
                    compose(proton, ProtonParser.parse(ProtonParser.Source(output.fileName, output.text)))
                }
                currentCoroutineContext().ensureActive()
                prepared
            }
    }

    private fun validateInner(proton: ProtonNativeExporter.Output): JSONObject =
        JSONObject(proton.endpointJson).also { peer ->
            require(peer.optString("type") == "wireguard" && !peer.has("detour") &&
                !peer.has("amnezia") && !peer.optBoolean("system") && peer.optInt("listen_port") == 0 &&
                peer.optJSONArray("peers")?.length() == 1 &&
                peer.optString("transport", "udp") in setOf("", "udp")) { "Invalid Proton UDP endpoint" }
        }

    fun compose(proton: ProtonNativeExporter.Output, warp: ProtonParser.Config): ProtonMasqueChain.Prepared {
        val inner = validateInner(proton)
        val outer = endpoint(warp)
        return chain(proton, inner, outer)
    }

    fun standalone(output: WarpConfExporter.Output): String {
        val warp = ProtonParser.parse(ProtonParser.Source(output.fileName, output.text))
        return singleHop(warp, proton = false)
    }

    fun standaloneProton(output: ProtonConfExporter.Output): String {
        val source = ProtonParser.Source(output.fileName, output.text)
        val config = ProtonParser.parse(source, nativeAwg = true)
        require(config.awg.containsKey("ip") && config.mtu != null)
        return singleHop(config, proton = true)
    }

    private fun singleHop(warp: ProtonParser.Config, proton: Boolean): String {
        val node = endpoint(warp, proton).put("tag", ProtonMasqueChain.EXIT)
        val servers = JSONArray()
        require(warp.dns.isNotEmpty())
        warp.dns.forEachIndexed { i, address ->
            servers.put(JSONObject().put("type", "udp").put("tag", "dns-$i")
                .put("server", address).put("detour", ProtonMasqueChain.EXIT))
        }
        val root = JSONObject().put("endpoints", JSONArray().put(node))
            .put("dns", JSONObject().put("servers", servers).put("final", "dns-0"))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        return ProtonWarpProbe.config(root.toString(), ProtonWarpProbe.Stage.WARP)
    }

    private fun endpoint(warp: ProtonParser.Config, proton: Boolean = false): JSONObject {
        require(proton || warp.presharedKey == null)
        ProtonNetwork.dns(warp.host)
        if (proton) {
            require(warp.addresses.any { ':' !in it } && "0.0.0.0/0" in warp.allowedIps ||
                warp.addresses.any { ':' in it } && "::/0" in warp.allowedIps) { "Full route required" }
        } else require(warp.allowedIps.contains("0.0.0.0/0") && warp.allowedIps.contains("::/0"))
        require(warp.awg.isNotEmpty()) { "WARP AWG configuration required" }
        // The default generator only emits the supported fields below. Refuse
        // unfamiliar fields rather than silently changing a generated profile.
        val numeric = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")
        val strings = setOf("h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5", "ip", "id", "ib")
        val ranges = if (proton) ProtonStandalone.rangeNames.mapKeys { it.key.lowercase(java.util.Locale.ROOT) } else emptyMap()
        require(warp.awg.keys.all { it in numeric || it in strings || it in ranges })
        val amnezia = JSONObject()
        warp.awg.forEach { (key, value) ->
            if (key in numeric) amnezia.put(key, value.toInt().also { require(it >= 0) })
            else amnezia.put(ranges[key] ?: key, value)
        }
        ProtonNativeAwg.validate(amnezia)
        return JSONObject().put("type", "wireguard").put("tag", ProtonMasqueChain.OUTER)
            .put("address", JSONArray(warp.addresses)).put("private_key", warp.privateKey)
            .put("mtu", warp.mtu ?: 1280).put("amnezia", amnezia)
            .put("peers", JSONArray().put(JSONObject().put("address", warp.host)
                .put("port", warp.port).put("public_key", warp.publicKey)
                .apply { warp.presharedKey?.let { put("pre_shared_key", it) } }
                .put("allowed_ips", JSONArray(warp.allowedIps))
                .put("persistent_keepalive_interval", warp.keepalive ?: 0)))
    }

    private fun chain(proton: ProtonNativeExporter.Output, inner: JSONObject, outer: JSONObject): ProtonMasqueChain.Prepared {
        inner.put("tag", ProtonMasqueChain.EXIT).put("detour", ProtonMasqueChain.OUTER)
        val chain = JSONObject(proton.configFragment())
            .put("endpoints", JSONArray().put(outer).put(inner))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        chain.optJSONObject("dns")?.optJSONArray("servers")?.let { servers ->
            for (i in 0 until servers.length()) servers.getJSONObject(i).put("detour", ProtonMasqueChain.EXIT)
        }
        val outerOnly = JSONObject().put("endpoints", JSONArray().put(JSONObject(outer.toString())
            .put("tag", ProtonMasqueChain.EXIT)))
            .put("route", JSONObject().put("final", ProtonMasqueChain.EXIT))
        return ProtonMasqueChain.Prepared(outerOnly.toString(2), chain.toString(2))
    }
}
