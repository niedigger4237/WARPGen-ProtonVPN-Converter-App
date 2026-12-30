package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.warp.MasqueAccount
import com.niefigger.wptoolkit.generator.warp.MasqueMode
import com.niefigger.wptoolkit.generator.warp.MasqueOptions
import com.niefigger.wptoolkit.generator.warp.MasquePool
import com.niefigger.wptoolkit.generator.warp.MasqueSelection
import com.niefigger.wptoolkit.generator.warp.MasqueExporter
import com.niefigger.wptoolkit.generator.warp.MasqueKeys
import com.niefigger.wptoolkit.generator.warp.WarpAdaptivePreparation
import com.niefigger.wptoolkit.generator.warp.WarpGenerator
import com.niefigger.wptoolkit.generator.warp.WarpRegistration
import kotlinx.coroutines.runBlocking
import org.bouncycastle.util.encoders.Base64
import org.junit.Test
import java.io.File

class ProbeLiteFixturesTest {
    private fun key(n: Int) = Base64.toBase64String(ByteArray(32) { n.toByte() })
    private fun asset(name: String) =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    @Test fun emitActualProbeConfigurations() = runBlocking {
        val dir = System.getenv("WPTOOLKIT_LITE_FIXTURES")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: return@runBlocking
        check(dir.isDirectory || dir.mkdirs())
        val proton = ProtonNativeExporter.exportForWarpChain(
            ProtonParser.Config("synthetic", key(3), key(4), key(5),
                listOf("10.2.0.2/32"), listOf("10.2.0.1"), listOf("0.0.0.0/0","::/0"),
                "192.0.2.10", emptyMap(), port = 51820, mtu = 1408, keepalive = 25),
            emptyList())
        val single = ProtonParser.Config("synthetic", key(3), key(4), key(5),
            listOf("10.2.0.2/32"), listOf("10.2.0.1"), listOf("0.0.0.0/0"),
            "192.0.2.10", (2..5).associate { "i$it" to "<r $it>" }, port = 1224, mtu = 1340, keepalive = 17)
        for (profile in ProtonNativeAwg.Profile.entries) {
            val output = ProtonConfExporter.export(single, ProtonConfExporter.Options(
                format = ProtonConfExporter.Format.NF_AWG, nfProfile = profile, nfDomain = "example.org"))
            File(dir, "standalone-${profile.name}.json").writeText(ProtonAwgPreparation.standaloneProton(output))
        }
        fun emit(name: String, prepared: ProtonMasqueChain.Prepared) {
            File(dir, "$name-outer.json").writeText(ProtonWarpProbe.config(prepared.outerJson, ProtonWarpProbe.Stage.WARP))
            File(dir, "$name-chain.json").writeText(ProtonWarpProbe.config(prepared.chainJson, ProtonWarpProbe.Stage.PROTON))
        }
        val keys = MasqueKeys.generate()
        val peer = MasqueKeys.generate()
        val account = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
            "192.0.2.2", "2001:db8::2", "192.0.2.1", 443, "synthetic-device", "synthetic-token")
        for (mode in MasqueExporter.Http.entries) {
            val outer = MasqueExporter.render(account, MasqueExporter.Settings(MasqueExporter.Format.NF_CORE,
                mode, http2Address = "192.0.2.3", http2Port = "8443"))
            emit("masque-" + mode.name.lowercase(java.util.Locale.ROOT), ProtonMasqueChain.compose(proton, outer.text))
        }
        val pool = MasquePool(asset("generator/masque_endpoints.json"))
        val choices = pool.candidates(account, MasqueExporter.Settings(),
            MasqueOptions(mode = MasqueMode.EXHAUSTIVE)).take(15)
        check(choices.size == 15)
        val selector = MasqueSelection()
        choices.forEachIndexed { i, candidate ->
            val out = MasqueExporter.render(account, candidate.choice.settings())
            File(dir, "candidate-$i.json").writeText(selector.probeConfig(out.text))
        }
        val fixed = pool.candidates(account, MasqueExporter.Settings(http = MasqueExporter.Http.H2),
            MasqueOptions(mode = MasqueMode.ADAPTIVE, onlySelectedHttp = true)).take(6)
        check(fixed.size == 6)
        fixed.forEachIndexed { i, candidate ->
            val out = MasqueExporter.render(account, candidate.choice.settings())
            File(dir, "fixed-h2-$i.json").writeText(selector.probeConfig(out.text))
        }
        val generator = WarpGenerator(::asset)
        var emitted = 0
        WarpAdaptivePreparation.select(generator,
            WarpRegistration.Account(key(1), key(2), "172.16.0.2/32", "2001:db8::2/128"),
            generator.presets.newSeed(), WarpGenerator.Settings(), ProtonAwgSelection.Mode.LOWEST_LATENCY) {
            File(dir, "adaptive-awg-" + emitted++ + ".json").writeText(it)
            10
        }
        check(emitted == 16)
        val session = ProtonAwgPreparation.Session(::asset) {
            WarpRegistration.Account(key(1), key(2), "172.16.0.2/32", "2001:db8::2/128")
        }
        emit("awg", session.prepare(proton))
        for (candidate in session.candidates(null).distinctBy { it.nativeProfile }) {
            val profile = candidate.nativeProfile ?: continue
            emit("awg-" + profile.name, session.prepare(proton, candidate = candidate))
        }
    }
}
