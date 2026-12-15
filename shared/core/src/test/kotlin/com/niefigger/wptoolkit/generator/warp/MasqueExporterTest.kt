package com.niefigger.wptoolkit.generator.warp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MasqueExporterTest {
    private val keys = MasqueKeys.generate()
    private val peer = MasqueKeys.generate()
    private fun account() = MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
        "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "secret-token")

    @Test fun defaultExportUsesMihomoAndNoRegistrationSecrets() {
        val output = MasqueExporter.render(account(), MasqueExporter.Settings())
        assertTrue(output.fileName.endsWith("-mihomo.yaml"))
        assertTrue(output.text.contains("network: quic"))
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

    @Test fun previewHidesPrivateKeyButRetainsOriginalExport() {
        for (format in MasqueExporter.availableFormats) {
            val output = MasqueExporter.render(account(), MasqueExporter.Settings(format, MasqueExporter.Http.H2))
            assertFalse(output.previewText().contains(keys.privateKeyDer))
            assertTrue(output.previewText().contains("<hidden>"))
            assertTrue(output.previewText().contains(peer.publicKeyDer))
            assertTrue(output.text.contains(keys.privateKeyDer))
            assertEquals(output.text, output.previewText(true))
        }
    }

    @Test fun nfCoreExportIsUnavailableUntilNativeImportExists() {
        assertFalse(MasqueExporter.Format.NF_CORE in MasqueExporter.availableFormats)
        assertTrue(MasqueExporter.allowedHttp(MasqueExporter.Format.NF_CORE).isEmpty())
        for (http in MasqueExporter.Http.entries) {
            assertThrows(IllegalArgumentException::class.java) {
                MasqueExporter.render(account(), MasqueExporter.Settings(MasqueExporter.Format.NF_CORE, http))
            }
        }
    }
}
