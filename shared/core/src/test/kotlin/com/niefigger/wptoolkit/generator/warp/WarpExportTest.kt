package com.niefigger.wptoolkit.generator.warp

import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter
import com.niefigger.wptoolkit.generator.proton.ProtonNativeAwg
import com.niefigger.wptoolkit.generator.proton.ProtonParser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WarpExportTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    private val generator = WarpGenerator(::asset)
    private val seed = generator.presets.newSeed(Random(42))
    private val account = WarpRegistration.Account("test-private", "test-public", "192.0.2.2", "2001:db8::2")
    private val settings = WarpGenerator.Settings(
        endpointMode = WarpPresets.EndpointMode.CUSTOM,
        customEndpoint = "[2001:db8::1]:443",
        dnsId = "google",
        mtu = 1400,
        keepalive = 25,
        noJunk = true,
        awg3Enabled = true,
        awg31Enabled = true,
        randomTrailers = true,
        disableCookies = true
    )

    @Test fun nativeStrategiesRoundTripAndPreserveManualSecondarySignatures() {
        val realAccount = WarpRegistration.Account("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
            "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=", "192.0.2.2", "2001:db8::2")
        for (profile in ProtonNativeAwg.Profile.entries) {
            val selected = settings.copy(nativeProfile = profile, domain = "example.com",
                i = listOf("", "<b 0xaabb>", "", "", "<r 10>"))
            val result = generator.renderForEdit(realAccount, seed, selected)
            val out = result.output
            assertTrue(out.fileName.startsWith("WARP-NF-"))
            assertFalse(out.text.contains("I1 ="))
            assertTrue(out.text.contains("I2 = <b 0xaabb>"))
            assertTrue(out.text.contains("I5 = <r 10>"))
            assertTrue(out.text.contains("RandomTrailers = true"))
            assertTrue(out.text.contains("DisableCookies = true"))
            assertFalse(out.previewText().contains(realAccount.privateKey))
            val parsed = ProtonParser.parse(ProtonParser.Source(out.fileName, out.text))
            assertEquals(profile.protocol, parsed.awg["ip"])
            assertEquals(profile.browser.takeIf { it.isNotEmpty() }, parsed.awg["ib"])
            assertEquals(if (profile == ProtonNativeAwg.Profile.STUN) null else "example.com", parsed.awg["id"])
            assertEquals("<b 0xaabb>", parsed.awg["i2"])
            assertEquals("<r 10>", parsed.awg["i5"])
            assertThrows(IllegalArgumentException::class.java) {
                ProtonConfExporter.awg(parsed, ProtonConfExporter.Options(defaultI1 = "<b 0xaabb>"))
            }
            assertEquals(out.text, generator.render(realAccount, seed, result.editorSettings).text)
        }
    }

    @Test fun nativeStrategiesRejectManualI1AndIncompatibleFormats() {
        val selected = settings.copy(nativeProfile = ProtonNativeAwg.Profile.CHROME, domain = "example.com")
        assertThrows(IllegalArgumentException::class.java) {
            generator.validate(selected.copy(i = listOf("<b 0xaabb>", "", "", "", "")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            generator.validate(selected.copy(format = WarpGenerator.Format.XRAY))
        }
        assertThrows(IllegalArgumentException::class.java) {
            generator.validate(selected.copy(domain = "192.0.2.1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            generator.validate(selected.copy(domain = "bad_domain"))
        }
        val stun = generator.render(account, seed, selected.copy(nativeProfile = ProtonNativeAwg.Profile.STUN,
            variant = WarpConfExporter.Variant.DOMAIN, domain = "ignored invalid domain")).text
        assertTrue(stun.contains("Ip = stun"))
        assertFalse(stun.contains("Id ="))
    }

    @Test fun awgPreservesSelectedNetworkAndObfuscationOptions() {
        for (variant in WarpConfExporter.Variant.entries) {
            val output = generator.render(account, seed, settings.copy(variant = variant, domain = "example.com"))
            assertTrue(output.fileName.endsWith(".conf"))
            for (line in listOf("Address = 192.0.2.2/32, 2001:db8::2/128",
                "Endpoint = [2001:db8::1]:443", "PrivateKey = test-private", "PublicKey = test-public",
                "MTU = 1400", "PersistentKeepalive = 25", "I1 = ",
                "ContentPaddingAddition = 27-97", "RandomTrailers = on", "DisableCookies = on")) {
                assertTrue("Missing: $line", output.text.contains(line))
            }
        }
    }

    @Test fun wiresockDoesNotInheritHiddenAwg3Settings() {
        val out = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.WIRESOCK,
            domain = "example.com", wireSockIp = "DNS", wireSockIb = "Firefox"))
        assertTrue(out.fileName.endsWith(".conf"))
        for (line in listOf("Address = 192.0.2.2/32, 2001:db8::2/128",
            "Endpoint = [2001:db8::1]:443", "Id = example.com", "Ip = DNS", "Ib = Firefox",
            "PersistentKeepalive = 25")) {
            assertTrue("Missing: $line", out.text.contains(line))
        }
        for (line in listOf("RandomTrailers", "DisableCookies", "ContentPaddingAddition", "I1 =")) {
            assertFalse("Unexpected: $line", out.text.contains(line))
        }
    }

    @Test fun clashUsesSelectedEndpointAndBothIpFamilies() {
        val output = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.CLASH))
        val yaml = output.text
        assertTrue(output.fileName.endsWith(".yaml"))
        assertEquals(3, yaml.lineSequence().count { it.trim() == "server: \"2001:db8::1\"" })
        assertEquals(3, yaml.lineSequence().count { it.trim() == "port: 443" })
        assertTrue(yaml.contains("ip: \"192.0.2.2\""))
        assertTrue(yaml.contains("ipv6: \"2001:db8::2\""))
        assertTrue(yaml.contains("allowed-ips: [\"0.0.0.0/0\", \"::/0\"]"))
        assertTrue(yaml.contains("persistent-keepalive: 25"))
        assertTrue(yaml.contains("content-padding-addition: 27-97"))
        assertTrue(yaml.contains("random-trailers: true"))
        assertTrue(yaml.contains("disable-cookies: true"))
        assertTrue(yaml.contains("8.8.8.8"))
        val singleStack = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.CLASH,
            ipv6 = false, endpointMode = WarpPresets.EndpointMode.ENGAGE)).text
        assertFalse(singleStack.contains("ipv6:"))
        assertFalse(singleStack.contains("::/0"))
        assertFalse(singleStack.contains("2001:4860:4860::8888"))
        assertTrue(singleStack.contains("server: \"engage.cloudflareclient.com\""))
        assertTrue(singleStack.contains("port: 2408"))
    }

    @Test fun xrayUsesSelectedDnsAndRoutesDnsThroughWarp() {
        val out = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.XRAY,
            ipv6 = false, customEndpoint = "192.0.2.1:2408", domain = "example.com"))
        val json = JSONObject(out.text)
        val outbound = json.getJSONArray("outbounds").getJSONObject(0)
        val wg = outbound.getJSONObject("settings")
        val peer = wg.getJSONArray("peers").getJSONObject(0)
        assertEquals("test-private", wg.getString("secretKey"))
        assertEquals("test-public", peer.getString("publicKey"))
        assertEquals("192.0.2.1:2408", peer.getString("endpoint"))
        assertEquals(1400, wg.getInt("mtu"))
        assertEquals(25, peer.getInt("keepAlive"))
        assertEquals("192.0.2.2/32", wg.getJSONArray("address").getString(0))
        assertEquals(1, wg.getJSONArray("address").length())
        assertEquals(1, peer.getJSONArray("allowedIPs").length())
        assertEquals("0.0.0.0/0", peer.getJSONArray("allowedIPs").getString(0))
        assertEquals(listOf("8.8.8.8", "8.8.4.4"), wg.getJSONArray("remoteDNS").let { a ->
            List(a.length()) { a.getString(it) }
        })
        assertEquals(wg.getJSONArray("remoteDNS").toString(),
            json.getJSONObject("dns").getJSONArray("servers").toString())
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals(1, rules.length())
        assertEquals("warp", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("noise-out", outbound.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        val noises = json.getJSONArray("outbounds").getJSONObject(1).getJSONObject("settings").getJSONArray("noises")
        assertEquals(1, noises.length())
        assertEquals("hex", noises.getJSONObject(0).getString("type"))
        assertFalse(out.text.contains("RandomTrailers"))
    }

    @Test fun disabledAdvancedSettingsDoNotLeakIntoAwgOrClash() {
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.CLASH)) {
            val output = generator.render(account, seed, settings.copy(format = format,
                awg3Enabled = false, awg31Enabled = false)).text
            for (field in listOf("ContentPaddingAddition", "content-padding-addition", "RandomTrailers",
                "random-trailers", "DisableCookies", "disable-cookies")) assertFalse(output.contains(field))
        }
    }
    @Test fun noJunkOmitsAllJunkFieldsAndKeepsSignatures() {
        val keys = setOf("jc", "jmin", "jmax")
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.WIRESOCK, WarpGenerator.Format.CLASH)) {
            val disabled = generator.render(account, seed, settings.copy(format = format, noJunk = true)).text
            val enabled = generator.render(account, seed, settings.copy(format = format, noJunk = false)).text
            fun fields(text: String) = text.lineSequence().map {
                it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            }.filter { it in keys }.toSet()
            assertTrue(fields(disabled).isEmpty())
            assertEquals(keys, fields(enabled))
            assertTrue(disabled.contains(when (format) {
                WarpGenerator.Format.AWG -> "I1 = "
                WarpGenerator.Format.WIRESOCK -> "Id = "
                else -> "i1:"
            }))
        }
    }
    @Test fun junkFieldsPrecedePaddingAndHeadersInConfFormats() {
        val expected = listOf("Jc = 4", "Jmin = 40", "Jmax = 70",
            "S1 = 0", "S2 = 0", "S3 = 0", "S4 = 0",
            "H1 = 1", "H2 = 2", "H3 = 3", "H4 = 4")
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.WIRESOCK)) {
            val output = generator.render(account, seed, settings.copy(format = format, noJunk = false)).text
            val fields = output.lineSequence().filter { it in expected }.toList()
            assertEquals(expected, fields)
        }
    }

    @Test fun customObfuscationReachesConfAndClash() {
        val custom = settings.copy(noJunk = false,
            junkOverrides = mapOf("jc" to "9", "jmin" to "30", "jmax" to "80"),
            paddingHeaders = mapOf("s1" to "12", "s4" to "15", "h1" to "100-199", "h4" to "400"),
            i = listOf("<b 0xaabb>", "<r 10>", "<t>", "<rd 4>", "<rc 2>"))
        val conf = generator.render(account, seed, custom).text
        for (line in listOf("Jc = 9", "Jmin = 30", "Jmax = 80", "S1 = 12", "S4 = 15",
            "H1 = 100-199", "H4 = 400", "I1 = <b 0xaabb>", "I2 = <r 10>", "I3 = <t>",
            "I4 = <rd 4>", "I5 = <rc 2>")) assertTrue(line, conf.lineSequence().any { it == line })
        val yaml = generator.render(account, seed, custom.copy(format = WarpGenerator.Format.CLASH)).text
        for (line in listOf("jc: 9", "s1: 12", "h1: \"100-199\"", "i5: \"<rc 2>\"")) {
            assertEquals(line, 3, yaml.lineSequence().count { it.trim() == line })
        }
        val wireSock = generator.render(account, seed, custom.copy(format = WarpGenerator.Format.WIRESOCK)).text
        assertTrue(wireSock.contains("H1 = 100-199"))
        assertFalse(wireSock.contains("I1 ="))
    }

    @Test fun customXrayJunkAndStaticI1AreExported() {
        val output = generator.render(account, seed, settings.copy(format = WarpGenerator.Format.XRAY,
            noJunk = false, junkOverrides = mapOf("jc" to "2", "jmin" to "11", "jmax" to "22"),
            i = listOf("<b 0xaabb><b 0xccdd>", "", "", "", "")))
        val noises = JSONObject(output.text).getJSONArray("outbounds").getJSONObject(1)
            .getJSONObject("settings").getJSONArray("noises")
        assertEquals(3, noises.length())
        assertEquals("aabbccdd", noises.getJSONObject(0).getString("packet"))
        assertEquals("11-22", noises.getJSONObject(1).getString("packet"))
    }

    @Test fun invalidCustomOptionsFailBeforeRegistration() {
        val invalid = listOf(settings.copy(noJunk = false, junkOverrides = mapOf("jc" to "129")),
            settings.copy(noJunk = false, junkOverrides = mapOf("jmin" to "90", "jmax" to "80")),
            settings.copy(noJunk = false, paddingHeaders = mapOf("h1" to "1-2")),
            settings.copy(i = listOf("<b 0xa>", "", "", "", "")),
            settings.copy(format = WarpGenerator.Format.XRAY, i = listOf("<r 5>", "", "", "", "")))
        for (s in invalid) {
            try { generator.validate(s); fail("Invalid custom settings accepted") }
            catch (_: IllegalArgumentException) { }
        }
        val ignored = settings.copy(noJunk = true, junkOverrides = mapOf("jc" to "invalid"),
            paddingHeaders = mapOf("h1" to "invalid"))
        generator.validate(ignored)
        assertFalse(generator.render(account, seed, ignored).text.contains("Jc ="))
    }

    @Test fun awg1ModeOmitsJunkPaddingAndHeadersWithoutLosingSignatures() {
        val selected = settings.copy(junkOverrides = mapOf("jc" to "9"),
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199"),
            i = listOf("<b 0xaabb>", "", "", "", "<t>"))
        val keys = setOf("jc", "jmin", "jmax") + (1..4).map { "s$it" } + (1..4).map { "h$it" }
        for (format in listOf(WarpGenerator.Format.AWG, WarpGenerator.Format.CLASH, WarpGenerator.Format.WIRESOCK)) {
            fun render(awg1: Boolean) = generator.render(account, seed, selected.copy(format = format, noJunk = awg1)).text
            fun fields(text: String) = text.lineSequence().map {
                it.trim().substringBefore('=').substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            }.filter { it in keys }.toSet()
            val legacy = render(true)
            assertTrue(fields(legacy).isEmpty())
            assertEquals(keys, fields(render(false)))
            if (format != WarpGenerator.Format.WIRESOCK) assertTrue(legacy.contains("<b 0xaabb>"))
        }
    }
}
