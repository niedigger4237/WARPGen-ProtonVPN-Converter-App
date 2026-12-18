package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection.Mode
import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter as Conf
import com.niefigger.wptoolkit.generator.proton.ProtonNativeAwg.Profile
import kotlinx.coroutines.*
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProtonStandaloneTest {
    private fun key(n: Int) = Base64.toBase64String(ByteArray(32) { n.toByte() })
    private val input = ProtonParser.Source("synthetic.conf", """
        [Interface]
        PrivateKey = ${key(1)}
        Address = 10.2.0.2/32
        DNS = 10.2.0.1
        MTU = 1340
        S1 = 15
        H1 = 99
        I2 = <r 4>
        I3 = <b 0x0102>
        I4 = <t>
        I5 = <rc 5>
        [Peer]
        PublicKey = ${key(2)}
        PresharedKey = ${key(3)}
        Endpoint = 192.0.2.10:1224
        AllowedIPs = 0.0.0.0/0
        PersistentKeepalive = 17
    """.trimIndent())
    private val source = ProtonParser.parse(input, nativeAwg = true)
    private val manual = Conf.Options(format = Conf.Format.NF_AWG)
    private val auto = manual.copy(nfMode = Mode.FIRST_VERIFIED)

    @Test fun nativeRoundTripKeepsPeerAndAllExtraSignatures() {
        for (profile in Profile.entries) {
            val output = Conf.export(source, manual.copy(nfProfile = profile, nfDomain = "example.org"))
            val imported = ProtonParser.parse(input.copy(text = output.text), nativeAwg = true)
            assertEquals(source.copy(awg = imported.awg), imported)
            source.awg.forEach { (k, v) -> assertEquals(v, imported.awg[k]) }
            assertEquals(profile.protocol, imported.awg["ip"])
            assertEquals(profile.browser, imported.awg["ib"].orEmpty())
            assertEquals(if (profile == Profile.STUN) null else "example.org", imported.awg["id"])
            assertEquals(output, Conf.export(imported, manual))
            assertThrows(IllegalArgumentException::class.java) { Conf.export(imported, Conf.Options()) }
            val preview = ProtonStandalone.redact(output.text)
            assertFalse(preview.contains(key(1)) || preview.contains(key(3)))
        }
    }

    @Test fun nativeJunkAndRangesReachTheActualProbe() = runBlocking {
        val options = auto.copy(nfJunkOverride = true, junk = Conf.Junk.CUSTOM,
            jc = 4, jmin = 10, jmax = 20, awg3 = true,
            ranges = mapOf("RekeyTimeout" to "6-9", "MaxHandshakeAttempts" to "18"))
        val selected = ProtonStandalone.select(source, options, null, { _, _ -> }, {}) { raw ->
            val a = JSONObject(raw).getJSONArray("endpoints").getJSONObject(0).getJSONObject("amnezia")
            assertEquals(4, a.getInt("jc"))
            assertEquals(10, a.getInt("jmin"))
            assertEquals(20, a.getInt("jmax"))
            assertEquals("6-9", a.getString("rekey_timeout"))
            assertEquals("18", a.getString("max_handshake_attempts"))
            assertEquals(15, a.getInt("s1"))
            20
        }
        val parsed = ProtonParser.parse(input.copy(text = selected.prepared.text), nativeAwg = true)
        assertEquals("6-9", parsed.awg["rekeytimeout"])
        assertEquals("4", parsed.awg["jc"])
        assertEquals(selected.prepared, Conf.export(parsed, manual))
        assertNotEquals(ProtonStandalone.scope(source, auto), ProtonStandalone.scope(source, options))
        val disabled = Conf.export(parsed, manual.copy(nfJunkOverride = true, noJunk = true))
        assertFalse(disabled.text.contains("Jc ="))
        assertTrue(disabled.text.contains("S1 = 15"))
    }

    @Test fun generatedCpsIsOptInAndBounded() {
        assertEquals(source.awg["i2"], ProtonStandalone.fields(source, manual)["i2"])
        val override = manual.copy(nfCpsOverride = true, nfCpsSizes = listOf(32, 64))
        val fields = ProtonStandalone.fields(source, override)
        assertEquals("<r 32>", fields["i2"])
        assertEquals("<r 64>", fields["i3"])
        assertFalse(fields.containsKey("i4"))
        assertFalse(fields.containsKey("i5"))
        assertFalse(fields.containsKey("i1"))
        assertNotEquals(ProtonStandalone.scope(source, manual), ProtonStandalone.scope(source, override))
        for (invalid in listOf(emptyList(), listOf(0), listOf(513), List(5) { 32 })) {
            assertThrows(IllegalArgumentException::class.java) {
                ProtonStandalone.fields(source, override.copy(nfCpsSizes = invalid))
            }
        }
    }

    @Test fun generatedCpsProbeAndExportAgreeInEveryAutomaticMode() = runBlocking {
        for (mode in Mode.entries) {
            val options = auto.copy(nfMode = mode, nfCpsOverride = true,
                nfCpsSizes = listOf(32, 64, 96, 128), awg3 = true, ranges = mapOf("RekeyTimeout" to "6-9"))
            val seen = mutableListOf<String>()
            val winner = ProtonStandalone.select(source, options, null, { _, _ -> }, {}) { raw ->
                seen += raw
                val a = JSONObject(raw).getJSONArray("endpoints").getJSONObject(0).getJSONObject("amnezia")
                for ((index, size) in options.nfCpsSizes.withIndex()) assertEquals("<r $size>", a.getString("i${index + 2}"))
                assertFalse(a.has("i1"))
                assertEquals("6-9", a.getString("rekey_timeout"))
                20
            }
            assertTrue(ProtonAwgPreparation.standaloneProton(winner.prepared) in seen)
        }
    }

    @Test fun refusesLossyImportAndUnverifiedAutomaticExport() {
        for (line in listOf("IP=dns\nIB=chrome\nID=example.org", "IP=quic\nID=invalid name",
            "I1=<r 2>", "DisableCookies=on", "UnknownField=true", "IP=dns\nIP=stun")) {
            val batch = ProtonStructuredExporter.convert(listOf(input.copy(text = input.text.replace("[Peer]", "$line\n[Peer]"))), manual)
            assertTrue(batch.outputs.isEmpty())
            assertEquals(1, batch.errors.size)
        }
        assertThrows(IllegalArgumentException::class.java) { ProtonStructuredExporter.convert(listOf(input), auto) }
    }

    @Test fun ranksOnlyActualSingleHopExports() = runBlocking {
        for (mode in Mode.entries) {
            val seen = mutableListOf<String>()
            val selected = ProtonStandalone.select(source, auto.copy(nfMode = mode), null, { _, _ -> }, {}) {
                seen += it
                val nodes = JSONObject(it).getJSONArray("endpoints")
                assertEquals(1, nodes.length())
                assertFalse(nodes.getJSONObject(0).has("detour"))
                val peer = nodes.getJSONObject(0).getJSONArray("peers").getJSONObject(0)
                assertEquals(key(3), peer.getString("pre_shared_key"))
                assertEquals(1224, peer.getInt("port"))
                50 - seen.size
            }
            assertEquals(when (mode) {
                Mode.FIRST_VERIFIED -> 1
                Mode.ADAPTIVE -> 3
                Mode.LOWEST_LATENCY -> 20
            }, seen.size)
            assertEquals(seen.last(), ProtonAwgPreparation.standaloneProton(selected.prepared))
        }
    }

    @Test fun candidateBudgetAndDomainLock() {
        val domains = listOf("one.example", "two.example", "three.example")
        val diverse = ProtonStandalone.attempts(source, auto, domains)
        assertEquals(20, diverse.size)
        assertEquals(20, diverse.map { it.candidate }.distinct().size)
        assertEquals(Profile.entries.toSet(), diverse.take(6).map { it.candidate.profile }.toSet())
        val fixed = ProtonStandalone.attempts(source, auto.copy(nfDomain = "fixed.example"), domains)
        assertEquals(20, fixed.size)
        assertEquals(20, fixed.distinct().size)
        assertEquals(setOf("fixed.example"), fixed.mapNotNull { it.candidate.domain }.toSet())
        val imported = source.copy(awg = source.awg + mapOf("ip" to "dns", "id" to "saved.example"))
        assertEquals(setOf("saved.example"), ProtonStandalone.attempts(imported, auto, domains)
            .mapNotNull { it.candidate.domain }.toSet())
    }

    @Test fun firstVerifiedCanReachTwentiethAttemptAndReuseExactCandidate() = runBlocking {
        val domains = listOf("one.example", "two.example", "three.example")
        val progress = mutableListOf<Pair<Int, Int>>()
        var calls = 0
        val selected = ProtonStandalone.select(source, auto, null, { i, n -> progress += i to n }, {}, domains) {
            if (++calls < 20) throw java.net.SocketTimeoutException()
            12
        }
        assertEquals(20, calls)
        assertEquals(20 to 20, progress.last())
        var again = 0
        val reused = ProtonStandalone.select(source, auto, selected.candidate.candidate, { _, _ -> }, {}, domains) {
            again++
            10
        }
        assertEquals(1, again)
        assertTrue(reused.reused)
        assertEquals(selected.prepared, reused.prepared)
    }

    @Test fun adaptiveFallsThroughFailedFirstRound() = runBlocking {
        val progress = mutableListOf<Int>()
        var calls = 0
        val selected = ProtonStandalone.select(source, auto.copy(nfMode = Mode.ADAPTIVE), null,
            { i, _ -> progress += i }, {}, listOf("one.example", "two.example", "three.example")) {
            if (++calls <= 6) throw java.net.SocketTimeoutException()
            50 - calls
        }
        assertEquals(9, calls)
        assertEquals((1..9).toList(), progress)
        assertEquals(1, selected.candidate.round)
        assertEquals("one.example", selected.candidate.candidate.domain)
    }

    private suspend fun CoroutineScope.runOnce(state: ProtonScreenState) {
        state.editConfiguration()
        assertTrue(state.canConvert)
        state.convert(this)
        withTimeout(10000) { while (state.busy) delay(5) }
    }

    @Test fun cacheRechecksAndIsScopedToPeerAndKnownNetwork() = runBlocking {
        var network: Int? = 1
        val profiles = mutableListOf<String>()
        val state = ProtonScreenState(auto, network = { network }, chainProbe = {
            profiles += JSONObject(it).getJSONArray("endpoints").getJSONObject(0).getJSONObject("amnezia").getString("ib")
            if (profiles.size == 1) throw java.net.SocketTimeoutException(key(1))
            if (profiles.size == 6) network = 2
            20
        })
        state.updateSources(listOf(input))
        runOnce(state)
        assertNotNull(state.standaloneVerification)
        runOnce(state)
        assertTrue(state.diagnosticsText().contains("cached=true"))
        network = null
        runOnce(state)
        network = 1
        state.updateSources(listOf(input.copy(text = input.text.replace(":1224", ":443"))))
        runOnce(state)
        runOnce(state)
        assertNull(state.result)
        assertNull(state.standaloneVerification)
        assertEquals(listOf("chrome","firefox","firefox","chrome","chrome","chrome"), profiles)
        val log = state.diagnosticsText()
        assertTrue(log.contains("code=NETWORK_CHANGED"))
        assertTrue(log.contains("REJECTED attempt=1/20") && log.contains("code=TIMEOUT"))
        for (v in listOf(key(1), key(2), key(3), source.host, input.name, "apteka.ru")) assertFalse(log.contains(v))
    }

    @Test fun manualDoesNotProbeOrApplyHiddenLegacyControls() = runBlocking {
        val settings = manual.copy(port = 443, mtu = 1200, keepalive = 0, excludeLan = true,
            awg31 = true, i = List(5) { "<r 8>" })
        val state = ProtonScreenState(settings, chainProbe = { throw AssertionError() })
        state.updateSources(listOf(input))
        runOnce(state)
        assertEquals(Conf.export(source, manual), state.result!!.outputs.single())
        assertNull(state.standaloneVerification)
        state.editConfiguration()
        assertEquals(settings, state.options)
    }

    @Test fun expiredConnectivityCannotPublishOrKeepFailedHint() = runBlocking {
        var calls = 0
        val state = ProtonScreenState(auto, network = { 1 }, chainProbe = {
            if (++calls == 1) 12 else throw java.io.IOException("sensitive-message")
        })
        state.updateSources(listOf(input))
        runOnce(state)
        runOnce(state)
        assertNull(state.result)
        assertTrue(state.diagnosticsText().contains("code=EXHAUSTED"))
        assertTrue(state.diagnosticsText().contains("cached=true"))
        state.clearDiagnostics()
        runOnce(state)
        assertEquals(41, calls)
        assertFalse(state.diagnosticsText().contains("cached=true"))
        assertFalse(state.diagnosticsText().contains("sensitive-message"))
        assertNull(state.result)
    }

    @Test fun cancellationDropsPartialWinner() = runBlocking {
        val second = CompletableDeferred<Unit>()
        var count = 0
        val state = ProtonScreenState(auto.copy(nfMode = Mode.LOWEST_LATENCY), chainProbe = {
            if (++count == 1) 15 else { second.complete(Unit); awaitCancellation() }
        })
        state.updateSources(listOf(input))
        state.convert(this)
        withTimeout(10000) { second.await() }
        state.cancelWork()
        withTimeout(10000) { while (state.busy) delay(5) }
        assertNull(state.result)
        assertNull(state.standaloneVerification)
        assertEquals(2, count)
    }
}
