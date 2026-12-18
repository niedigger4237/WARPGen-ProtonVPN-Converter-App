package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.common.AwgJunkValidation
import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter as Conf
import com.niefigger.wptoolkit.generator.proton.ProtonNativeAwg.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.niefigger.wptoolkit.generator.warp.WarpConfigValidation
import java.util.Locale

/** Standalone Proton never registers WARP or substitutes a WARP endpoint. */
internal object ProtonStandalone {
    fun redact(text: String) = text.lineSequence().joinToString("\n") { line ->
        val key = line.substringBefore('=').trim()
        if (key.equals("PrivateKey", true) || key.equals("PresharedKey", true)) "$key = <hidden>" else line
    }

    private val nativeKeys = setOf("ip", "id", "ib")
    private val junk = listOf("jc", "jmin", "jmax")

    val rangeNames = linkedMapOf(
        "ContentPaddingAddition" to "content_padding_addition",
        "RekeyAfterTime" to "rekey_after_time", "RekeyTimeout" to "rekey_timeout",
        "RejectAfterTime" to "reject_after_time", "KeepaliveTimeout" to "keepalive_timeout",
        "MaxHandshakeAttempts" to "max_handshake_attempts")

    // Conservative application bound for generated extra CPS; imported signatures
    // retain their existing validation and are never rewritten by default.
    const val CPS_SIZE_LIMIT = 512

    fun generatedCps(sizes: List<Int>): Map<String, String> {
        require(sizes.size in 1..4 && sizes.all { it in 1..CPS_SIZE_LIMIT }) { "Invalid extra CPS sizes" }
        return sizes.mapIndexed { index, size -> "i${index + 2}" to "<r $size>" }.toMap()
    }

    fun fields(source: ProtonParser.Config, o: Conf.Options): Map<String, String> {
        val a = source.awg
        require("i1" !in a) { "Native AWG conflicts with explicit I1" }
        require(a.keys.none { it in setOf("headerprotectionkey", "randomtrailers", "disablecookies") }) {
            "Unsupported AWG extension"
        }
        val imported = a.filterKeys { it in nativeKeys }
        ProtonNativeAwg.validate(JSONObject(imported))
        val profile = o.nfProfile ?: Profile.entries.firstOrNull {
            it.protocol == a["ip"] && it.browser == a["ib"].orEmpty()
        } ?: Profile.QUIC
        val values = ProtonAwgValidation.paddingHeaders(emptyMap(), a).toMutableMap()
        if (o.nfJunkOverride) {
            if (!o.noJunk) {
                val (jc, min, max) = Conf.junkValues(o)
                junk.zip(listOf(jc, min, max)).forEach { (key, value) -> values[key] = value.toString() }
            }
        } else if (junk.any { it in a }) {
            val numbers = junk.map { requireNotNull(a[it]?.toIntOrNull()) { "Incomplete AWG junk settings" } }
            AwgJunkValidation.validate(numbers[0], numbers[1], numbers[2])
            junk.forEachIndexed { i, key -> values[key] = numbers[i].toString() }
        }
        val ranges = if (o.awg3) o.ranges else rangeNames.keys.mapNotNull { label ->
            a[label.lowercase(Locale.ROOT)]?.let { label to it }
        }.toMap()
        WarpConfigValidation.ranges(ranges).forEach { (label, value) ->
            values[label.lowercase(Locale.ROOT)] = value
        }
        if (o.nfCpsOverride) values.putAll(generatedCps(o.nfCpsSizes))
        else for (n in 2..5) {
            val key = "i$n"
            val value = a[key].orEmpty()
            if (value.isNotEmpty()) values[key] = ProtonAwgValidation.signature(value, key)
        }
        values["ip"] = profile.protocol
        if (profile.browser.isNotEmpty()) values["ib"] = profile.browser
        if (profile != Profile.STUN) {
            values["id"] = o.nfDomain.trim().ifEmpty { a["id"] ?: "apteka.ru" }
        } else if (o.nfProfile == null && a["ip"] == "stun") {
            a["id"]?.let { values["id"] = it }
        }
        ProtonNativeAwg.validate(JSONObject(values))
        return values
    }

    fun scope(source: ProtonParser.Config, o: Conf.Options): String {
        // Only retain an opaque digest of the public peer and masking context.
        val context = listOf(source.host, source.port, source.publicKey, fields(source, o).toSortedMap())
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(context.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }
    }

    const val ATTEMPT_LIMIT = 20
    data class Candidate(val profile: Profile, val domain: String?) {
        override fun toString() = profile.name
    }
    data class Attempt(val candidate: Candidate, val round: Int) {
        val tier: Int get() = round * 2 + if (candidate.profile.protocol == "quic") 0 else 1
    }

    private val profiles = listOf(Profile.CHROME, Profile.FIREFOX, Profile.QUIC, Profile.DNS, Profile.STUN, Profile.SIP)

    /** Keep the original six as the first round. Further rounds use the existing
     * catalog only when the user/source did not select a domain; otherwise
     * retry the same declarative profiles on fresh probe instances. */
    fun attempts(source: ProtonParser.Config, options: Conf.Options, domains: List<String>): List<Attempt> {
        val locked = options.nfDomain.trim().ifEmpty { source.awg["id"].orEmpty() }
        val base = locked.ifEmpty { "apteka.ru" }
        val alternatives = if (locked.isNotEmpty()) emptyList() else domains.asSequence()
            .map { it.removeSuffix(".").lowercase(Locale.ROOT) }
            .filter(ProtonNativeAwg::validDomain).filter { !it.equals(base, ignoreCase = true) }
            .distinct().take(3).toList()
        fun round(domain: String, index: Int, includeStun: Boolean) =
            profiles.filter { includeStun || it != Profile.STUN }.map { profile ->
                Attempt(Candidate(profile, domain.takeUnless { profile == Profile.STUN }), index)
            }
        val result = round(base, 0, true).toMutableList()
        for ((index, domain) in alternatives.withIndex()) {
            result += round(domain, index + 1, false)
        }
        var index = alternatives.size + 1
        while (result.size < ATTEMPT_LIMIT) result += round(base, index++, true)
        return result.take(ATTEMPT_LIMIT)
    }

    suspend fun select(source: ProtonParser.Config, options: Conf.Options, preferred: Candidate?,
                       onAttempt: (Int, Int) -> Unit, report: (ProtonDiagnostics.Entry) -> Unit,
                       domains: List<String> = emptyList(), probe: suspend (String) -> Int):
        ProtonAwgSelection.StandaloneSelected<Attempt, Conf.Output> {
        require(options.format == Conf.Format.NF_AWG)
        val candidates = attempts(source, options, domains)
        val cached = candidates.firstOrNull { it.candidate == preferred }
        val ordered = listOfNotNull(cached) + candidates.filter { it != cached }
        return ProtonAwgSelection.rankStandalone(ordered, requireNotNull(options.nfMode), cached,
            stage = ProtonWarpProbe.Stage.PROTON,
            tier = { it.tier },
            diagnostic = { attempt -> ProtonAwgSelection.diagnosticCandidates.indexOfFirst { it.nativeProfile == attempt.candidate.profile } },
            onAttempt = onAttempt, report = report,
            prepare = { attempt -> withContext(Dispatchers.Default) {
                val candidate = attempt.candidate
                Conf.export(source, options.copy(nfProfile = candidate.profile,
                    nfDomain = candidate.domain.orEmpty(), nfMode = null))
            } },
            verify = { output ->
                val config = withContext(Dispatchers.Default) { ProtonAwgPreparation.standaloneProton(output) }
                try {
                    probe(config)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw ProtonWarpProbe.Failure(ProtonWarpProbe.Stage.PROTON, ProtonDiagnostics.classify(e))
                }
            })
    }
}
