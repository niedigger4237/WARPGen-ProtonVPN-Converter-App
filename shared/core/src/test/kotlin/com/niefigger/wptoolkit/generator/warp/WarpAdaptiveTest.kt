package com.niefigger.wptoolkit.generator.warp

import com.niefigger.wptoolkit.generator.proton.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WarpAdaptiveTest {
    private fun asset(name: String) = requireNotNull(javaClass.classLoader?.getResourceAsStream(name))
        .bufferedReader().use { it.readText() }
    private fun key(n: Int) = Base64.toBase64String(ByteArray(32) { n.toByte() })
    private val account = WarpRegistration.Account(key(1), key(2), "172.16.0.2/32", "2001:db8::2/128")
    private val generator = WarpGenerator(::asset)

    @Test fun exhaustiveProbesActualExportAndKeepsWinner() = runBlocking {
        val events = mutableListOf<ProtonDiagnostics.Entry>()
        val configs = mutableListOf<String>()
        val selected = WarpAdaptivePreparation.select(generator, account, generator.presets.newSeed(),
            WarpGenerator.Settings(dnsId = "google"), ProtonAwgSelection.Mode.LOWEST_LATENCY, report = { events += it }) {
            configs += it
            assertEquals("8.8.8.8", JSONObject(it).getJSONObject("dns").getJSONArray("servers")
                .getJSONObject(0).getString("server"))
            if (configs.size == 3) 1 else 20
        }
        assertEquals(16, configs.size)
        val instructions = configs.map {
            JSONObject(it).getJSONArray("endpoints").getJSONObject(0).getJSONObject("amnezia")
        }
        assertTrue(instructions.none { it.optString("i1").contains("I2 =") })
        val sip = instructions.filter { it.optString("i1").startsWith("<b 0x494e56495445") }
        assertEquals(3, sip.size)
        assertTrue(sip.all { it.optString("i2").startsWith("<b 0x5349502f") })
        assertEquals(32, events.size)
        events.chunked(2).forEachIndexed { i, pair ->
            assertEquals(ProtonDiagnostics.Event.ATTEMPT, pair.first().event)
            assertEquals(ProtonDiagnostics.Event.VERIFIED, pair.last().event)
            val line = pair.last().line()
            assertTrue(line.contains("attempt=${i+1}/16") && line.contains("elapsed_ms=") && line.contains("preset="))
            assertFalse(line.contains(key(1)) || line.contains("8.8.8.8"))
        }
        assertEquals(configs[2], ProtonAwgPreparation.standalone(selected.prepared.output))
        assertEquals(1, selected.latencyMs)
    }

    @Test fun candidateFailureReportsOnlyPhaseAndCategory() = runBlocking {
        val events = mutableListOf<String>()
        var probes = 0
        WarpAdaptivePreparation.select(generator, account, generator.presets.newSeed(),
            WarpGenerator.Settings(), ProtonAwgSelection.Mode.FIRST_VERIFIED, report = { events += it.line() }) {
            if (++probes == 1) throw java.io.IOException("private-token")
            21
        }
        val rejection = events.single { it.startsWith("REJECTED") }
        assertTrue(rejection.contains("stage=PROBE") && rejection.contains("code=NETWORK"))
        assertFalse(events.any { it.contains("private-token") || it.contains(key(1)) })
    }

    @Test fun cacheRequiresReverificationAndNetworkChangeAbortsPublication() = runBlocking {
        var network = 1
        var calls = 0
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { registrations++; account },
            network = { network }, probe = { if (++calls == 3) network++; 25 })
        assertEquals(ProtonAwgSelection.Mode.ADAPTIVE, model.state.value.mode)
        model.mode(null)
        model.protocol(WarpViewModel.Protocol.MASQUE)
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        assertNull(model.state.value.mode)
        val manual = model.state.value.settings
        model.mode(ProtonAwgSelection.Mode.FIRST_VERIFIED)
        suspend fun run() = withTimeout(10000) { model.generate(); model.state.first { !it.busy } }
        val first = run()
        assertNotNull(first.output)
        model.editConfiguration()
        assertEquals(ProtonAwgSelection.Mode.FIRST_VERIFIED, model.state.value.mode)
        assertEquals(first.output!!.text, run().output!!.text)
        assertNull(run().output)
        assertEquals(3, calls)
        assertEquals(1, registrations)
        assertEquals(manual, model.state.value.settings)
        assertFalse(model.logsText().contains(key(1)))
        model.dispose()
    }

    @Test fun legacyOnAndNativeTrueArePreservedButExcludedFromVerification() {
        for (profile in listOf(null, ProtonNativeAwg.Profile.DNS)) {
            val settings = WarpGenerator.Settings(nativeProfile = profile, awg31Enabled = true,
                randomTrailers = true, disableCookies = true)
            val output = generator.render(account, generator.presets.newSeed(), settings)
            val parsed = ProtonParser.parse(ProtonParser.Source(output.fileName, output.text))
            for (key in listOf("randomtrailers", "disablecookies"))
                assertEquals(if (profile == null) "on" else "true", parsed.awg[key])
            assertThrows(IllegalArgumentException::class.java) { WarpAdaptivePreparation.validate(settings) }
            assertThrows(IllegalArgumentException::class.java) { ProtonAwgPreparation.standalone(output) }
            assertThrows(IllegalArgumentException::class.java) {
                ProtonConfExporter.awg(parsed.copy(awg = mapOf("disablecookies" to "on")), ProtonConfExporter.Options())
            }
        }
    }

    @Test fun cancellationCannotPublishPartialWinnerOrOverwriteManualSettings() = runBlocking {
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        var probes = 0
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { registrations++; account },
            probe = {
                if (++probes == 1) 12 else {
                    second.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
            })
        val manual = WarpGenerator.Settings(i = listOf("<r 4>", "", "", "", ""))
        model.settings(manual)
        model.mode(ProtonAwgSelection.Mode.LOWEST_LATENCY)
        model.generate()
        assertEquals(0, registrations)
        assertEquals(manual, model.state.value.settings)
        model.settings(WarpGenerator.Settings())
        model.generate()
        withTimeout(10000) { second.await() }
        model.cancel()
        val after = withTimeout(10000) { model.state.first { !it.busy } }
        assertNull(after.output)
        assertNull(after.verification)
        assertEquals(2, probes)
        model.dispose()
    }
}
