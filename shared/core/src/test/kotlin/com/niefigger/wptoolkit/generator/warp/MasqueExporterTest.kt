package com.niefigger.wptoolkit.generator.warp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MasqueExporterTest {
    private val keys = MasqueKeys.generate()
    private val peer = MasqueKeys.generate()
    private fun account() = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "secret-token")

    @Test fun singBoxUsesModernFieldsAndNoRegistrationSecrets() {
        val output = MasqueExporter.render(account(), MasqueExporter.Settings())
        val node = JSONObject(output.text)
        assertEquals("masque", node.getString("type"))
        assertEquals("auto", node.getString("vhttp"))
        assertEquals("172.16.0.2/32", node.getString("ip"))
        assertEquals("2001:db8::2/128", node.getString("ipv6"))
        assertFalse(node.has("network"))
        assertFalse(output.text.contains("secret-token"))
        assertFalse(output.text.contains("device-id"))
    }

    @Test fun mihomoUsesQuicAndH2() {
        for (http in listOf(MasqueExporter.Http.H3, MasqueExporter.Http.H2)) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.MIHOMO, http))
            assertTrue(output.text.contains("network: " + if (http == MasqueExporter.Http.H2) "h2" else "quic"))
            assertTrue(output.text.contains("ip: \"172.16.0.2/32\""))
            assertFalse(output.text.contains("secret-token"))
        }
    }

    @Test fun xrayUsesMasqueTransportAndAlpn() {
        for (http in listOf(MasqueExporter.Http.H3, MasqueExporter.Http.H2)) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.XRAY, http))
            val node = JSONObject(output.text)
            val stream = node.getJSONObject("streamSettings")
            assertEquals("masque", node.getString("protocol"))
            assertEquals("masque", stream.getString("method"))
            assertFalse(stream.has("network"))
            assertEquals("tls", stream.getString("security"))
            assertEquals(http.name.lowercase(), stream.getJSONObject("tlsSettings").getJSONArray("alpn").getString(0))
            val warp = stream.getJSONObject("masqueSettings").getJSONObject("warp")
            assertEquals(keys.privateKeyDer, warp.getString("privateKey"))
            assertEquals(peer.publicKeyDer, warp.getString("publicKey"))
            assertEquals(2, warp.getJSONArray("address").length())
            assertFalse(output.text.contains("secret-token"))
        }
    }

    @Test fun autoIsOnlyAvailableForSingBoxLx() {
        for (format in listOf(MasqueExporter.Format.XRAY, MasqueExporter.Format.MIHOMO)) {
            assertThrows(IllegalArgumentException::class.java) {
                MasqueExporter.render(account(), MasqueExporter.Settings(format, MasqueExporter.Http.AUTO))
            }
        }
    }
}
