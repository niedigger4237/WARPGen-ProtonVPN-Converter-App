package com.niefigger.wptoolkit.generator.warp

import com.niefigger.wptoolkit.generator.proton.ProtonNativeAwg
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class WarpViewModelTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    private fun account(index: Int) = WarpRegistration.Account(
        "test-private-$index", "test-public-$index", "192.0.2.$index/32", "2001:db8::$index/128"
    )

    private suspend fun idle(model: WarpViewModel): WarpViewModel.State =
        withTimeout(10_000L) { model.state.first { !it.busy } }

    private class MemoryStore : WarpAccountStore {
        var cached: WarpRegistration.Account? = null
        var broken = false
        override fun exists() = cached != null || broken
        override fun load(): WarpRegistration.Account? {
            check(!broken) { "Cannot read saved WARP account" }
            return cached
        }
        override fun save(account: WarpRegistration.Account) { cached = account }
        override fun clear() { cached = null; broken = false }
    }

    @Test fun failuresBeforeFirstCandidateDoNotBlameAdaptiveVerification() = runBlocking {
        for (readFailure in listOf(false, true)) {
            val model = WarpViewModel(::asset, this,
                registerNetwork = {
                    // A failure outside of a call, after GET has already finished.
                    val trace = kotlinx.coroutines.currentCoroutineContext()[WarpRegistrationTrace]!!
                    trace.begin(WarpRegistrationTrace.Step.GET, WarpApiHosts.ordered.first(), false)
                    trace.finish()
                    throw java.net.SocketTimeoutException("hidden-device-token")
                },
                accountStore = MemoryStore().apply { broken = readFailure },
                probe = { throw AssertionError("No candidate can be started") })
            try {
                assertNotNull(model.state.value.mode)
                model.generate()
                val message = requireNotNull(idle(model).error)
                val text = model.logsText()
                assertFalse("AWG_ATTEMPT" in text || "hidden-device-token" in text + message)
                assertFalse("verification failed" in message || "Проверка WARP" in message)
                if (!readFailure) {
                    assertTrue("code=TIMEOUT" in text && "stage=INIT" in text)
                    assertTrue("WIREGUARD_TIMING" in text && "start_us=" in text)
                } else assertFalse(" REGISTER " in text)
            } finally { model.dispose() }
        }
    }

    @Test fun persistentReuseIsOptInAndRestoresAcrossSessions() = runBlocking {
        val store = MemoryStore()
        var calls = 0
        fun model() = WarpViewModel(::asset, this, registerNetwork = { account(++calls) }, accountStore = store)
        val first = model()
        assertFalse(first.state.value.rememberAccount)
        first.rememberAccount(true)
        first.generate()
        assertNotNull(idle(first).output)
        assertNotNull(store.cached)
        first.dispose()
        val second = model()
        assertTrue(second.state.value.rememberAccount)
        second.generate()
        assertTrue(requireNotNull(idle(second).output).text.contains("test-private-1"))
        assertEquals(1, calls)
        second.requestResetAccount()
        second.confirmResetAccount()
        assertNull(store.cached)
        second.generate()
        assertTrue(requireNotNull(idle(second).output).text.contains("test-private-2"))
        assertEquals(2, calls)
        second.rememberAccount(false)
        assertNull(store.cached)
        second.dispose()
    }

    @Test fun corruptedCacheDoesNotSilentlyRegister() = runBlocking {
        val store = MemoryStore().apply { broken = true }
        var calls = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++calls) }, accountStore = store)
        model.generate()
        assertNotNull(idle(model).error)
        assertEquals(0, calls)
        model.rememberAccount(false)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, calls)
        assertNull(store.cached)
    }

    @Test fun masqueAndWireGuardAccountsRemainIndependent() = runBlocking {
        var wgCalls = 0
        var masqueCalls = 0
        val keys = MasqueKeys.generate()
        val peer = MasqueKeys.generate()
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++wgCalls) },
            registerMasqueNetwork = {
                masqueCalls++
                MasqueAccount.validated(keys.privateKeyDer, peer.publicKeyDer,
                    "172.16.0.2", "2001:db8::2", "162.159.198.2", 443, "device-id", "token")
            })
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        model.protocol(WarpViewModel.Protocol.MASQUE)
        assertNull(model.state.value.output)
        assertEquals(MasqueExporter.Format.NF_CORE, model.state.value.masqueSettings.format)
        assertEquals(MasqueExporter.Http.H2, model.state.value.masqueSettings.http)
        model.generate()
        val defaultOutput = requireNotNull(idle(model).output)
        assertEquals("warp-masque-h2-nf-core.json", defaultOutput.fileName)
        assertTrue(defaultOutput.text.contains(keys.privateKeyDer))
        model.masqueSettings(MasqueExporter.Settings(MasqueExporter.Format.XRAY, MasqueExporter.Http.H2))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains(keys.privateKeyDer))
        assertEquals(1, masqueCalls)
        for (http in MasqueExporter.Http.entries) {
            model.masqueSettings(MasqueExporter.Settings(MasqueExporter.Format.NF_CORE, http, sni = "example.com"))
            model.generate()
            val output = requireNotNull(idle(model).output)
            assertTrue(output.text.contains(keys.privateKeyDer))
            assertFalse(output.text.contains("device-id"))
            assertTrue(output.text.contains("example.com"))
        }
        assertEquals(1, masqueCalls)
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, wgCalls)
        model.protocol(WarpViewModel.Protocol.MASQUE)
        model.requestResetAccount()
        model.confirmResetAccount()
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, wgCalls)
    }

    @Test fun editAndRegenerateReuseAccountWithoutNetwork() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            assertEquals(WarpApi.Connection.Direct, it)
            account(++registrations)
        })
        model.generate()
        val initial = requireNotNull(idle(model).output)
        assertEquals(1, registrations)
        assertFalse(initial.previewText().contains("test-private-1"))
        assertTrue(initial.previewText().contains("<hidden>"))
        assertEquals(initial.text, initial.previewText(true))

        model.editConfiguration()
        assertNull(model.state.value.output)
        assertFalse(model.state.value.busy)
        val resolved = model.state.value.settings
        assertEquals(WarpPresets.EndpointMode.CUSTOM, resolved.endpointMode)
        assertTrue(initial.text.contains("Endpoint = ${resolved.customEndpoint}"))
        assertTrue(resolved.i.first().isNotBlank())
        assertTrue(initial.text.contains("I1 = ${resolved.i.first()}"))
        assertTrue(resolved.junkOverrides.isNotEmpty())
        model.generate()
        assertEquals(initial.text, requireNotNull(idle(model).output).text)
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(mtu = 1400))
        assertFalse(model.state.value.busy)
        assertNull(model.state.value.output)
        model.generate()
        val edited = requireNotNull(idle(model).output)
        assertEquals(initial.fileName, edited.fileName)
        assertTrue(edited.text.contains("MTU = 1400"))
        assertTrue(edited.text.contains("PrivateKey = test-private-1"))

        model.regenerate()
        assertTrue(requireNotNull(idle(model).output).text.contains("PrivateKey = test-private-1"))
        assertEquals(1, registrations)

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(format = WarpGenerator.Format.XRAY))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(1, registrations)
    }

    @Test fun regenerateKeepsExplicitEndpointAndReusesAccountAfterEditing() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.generate()
        idle(model)
        model.editConfiguration()
        val explicit = "192.0.2.10:443"
        model.settings(model.state.value.settings.copy(customEndpoint = explicit))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("Endpoint = $explicit"))
        model.editConfiguration()
        model.generate()
        idle(model)
        model.regenerate()
        assertTrue(requireNotNull(idle(model).output).text.contains("Endpoint = $explicit"))
        assertEquals(1, registrations)
    }

    @Test fun resetAllowsNewAccountAndTransportSelection() = runBlocking {
        val connections = mutableListOf<WarpApi.Connection>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            connections += it
            account(connections.size)
        })
        model.generate()
        idle(model)
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        assertEquals(WarpViewModel.Transport.AUTO, model.state.value.transport)
        model.requestResetAccount()
        model.confirmResetAccount()
        assertNull(model.state.value.accountAddress)
        assertNull(model.state.value.output)
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("PrivateKey = test-private-2"))
        assertEquals(listOf(WarpApi.Connection.Direct, WarpApi.Connection.LocalProxy), connections)
    }

    @Test fun invalidSettingsNeverRegisterAnAccount() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.settings(model.state.value.settings.copy(mtu = 0))
        model.generate()
        val failed = idle(model)
        assertNotNull(failed.error)
        assertNull(failed.accountAddress)
        assertNull(failed.output)
        assertEquals(0, registrations)
        model.settings(failed.settings.copy(mtu = 1280))
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(mtu = 0))
        model.generate()
        val invalidEdit = idle(model)
        assertNotNull(invalidEdit.error)
        assertNotNull(invalidEdit.accountAddress)
        assertNull(invalidEdit.output)
        assertEquals(1, registrations)
        model.settings(invalidEdit.settings.copy(mtu = 1400))
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
    }

    @Test fun automaticUsesDirectFirstAndFallsBackOnlyOnExhaustedPreflight() = runBlocking {
        val events = mutableListOf<String>()
        val model = WarpViewModel(::asset, this, registerDpi = {
            events += "dpi"
            account(1)
        }, registerNetwork = {
            assertEquals(WarpApi.Connection.Direct, it)
            events += "direct"
            throw WarpApiHosts.PreflightUnavailable(java.net.SocketTimeoutException())
        })
        assertEquals(WarpViewModel.Transport.AUTO, model.state.value.transport)
        model.generate()
        assertNotNull(idle(model).output)
        model.regenerate()
        assertNotNull(idle(model).output)
        assertEquals(listOf("direct", "dpi"), events)
    }

    @Test fun automaticDirectSuccessNeverStartsDpi() = runBlocking {
        var dpi = 0
        val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(2) },
            registerNetwork = { account(1) })
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("test-private-1"))
        assertEquals(0, dpi)
    }

    @Test fun automaticDoesNotFallbackAfterHttpCertificateOrRegistrationFailure() = runBlocking {
        for (failure in listOf(java.io.IOException("POST response lost"),
            WarpRateLimited(60000), IllegalStateException("HTTP 403"),
            javax.net.ssl.SSLHandshakeException("Certificate invalid"))) {
            var dpi = 0
            val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
                registerNetwork = { throw failure })
            model.generate()
            val result = idle(model)
            assertNotNull(result.error)
            assertNull(result.output)
            assertEquals(0, dpi)
        }
    }

    @Test fun manualDirectAndAutomaticWithoutDpiDoNotStartFallback() = runBlocking {
        var dpi = 0
        val direct = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
            registerNetwork = { throw WarpApiHosts.PreflightUnavailable(null) })
        direct.transport(WarpViewModel.Transport.DIRECT)
        direct.generate()
        assertNotNull(idle(direct).error)
        assertEquals(0, dpi)
        val noDpi = WarpViewModel(::asset, this,
            registerNetwork = { throw WarpApiHosts.PreflightUnavailable(null) })
        assertFalse(WarpViewModel.Transport.BYEDPI in noDpi.availableTransports)
        noDpi.generate()
        assertNotNull(idle(noDpi).error)
    }

    @Test fun cancelledAutomaticDoesNotStartDpi() = runBlocking {
        var dpi = 0
        val model = WarpViewModel(::asset, this, registerDpi = { dpi++; account(1) },
            registerNetwork = { awaitCancellation() })
        model.generate()
        assertTrue(model.state.value.busy)
        model.cancel()
        assertNull(idle(model).output)
        assertEquals(0, dpi)
    }

    @Test fun dpiRegistrationIsReused() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerDpi = { account(++registrations) },
            registerNetwork = { error("Unexpected direct registration") })
        model.transport(WarpViewModel.Transport.BYEDPI)
        model.generate()
        assertNotNull(idle(model).output)
        model.regenerate()
        assertNotNull(idle(model).output)
        assertEquals(1, registrations)
    }

    @Test fun cancelledRegistrationCanBeStartedAgain() = runBlocking {
        var attempts = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            if (++attempts == 1) awaitCancellation()
            account(1)
        })
        model.generate()
        assertTrue(model.state.value.busy)
        model.generate()
        assertEquals(1, attempts)
        model.cancel()
        val cancelled = idle(model)
        assertNull(cancelled.accountAddress)
        assertNull(cancelled.output)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, attempts)
    }
    @Test fun nativeProfileSwitchDiscardsOnlyAutomaticSignatures() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.settings(model.state.value.settings.copy(i = listOf("", "", "", "", "<r 10>")))
        model.generate()
        val legacy = requireNotNull(idle(model).output)
        assertTrue(legacy.text.contains("I1 ="))
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(nativeProfile = ProtonNativeAwg.Profile.FIREFOX,
            domain = "example.com"))
        assertTrue(model.state.value.settings.i.first().isEmpty())
        assertEquals("<r 10>", model.state.value.settings.i[4])
        model.generate()
        val native = requireNotNull(idle(model).output)
        assertFalse(native.text.contains("I1 ="))
        assertTrue(native.text.contains("Ib = firefox"))
        assertTrue(native.text.contains("I5 = <r 10>"))
        model.editConfiguration()
        model.settings(model.state.value.settings.copy(nativeProfile = null))
        model.generate()
        assertTrue(requireNotNull(idle(model).output).text.contains("I1 ="))
        assertEquals(1, registrations)
        model.dispose()
    }

    @Test fun editingAwg1BothWaysKeepsAccountAndEndpoint() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.settings(model.state.value.settings.copy(
            noJunk = false, junkOverrides = mapOf("jc" to "9", "jmin" to "20", "jmax" to "80"),
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199"),
            i = listOf("<b 0xaabb>", "", "", "", "<t>")))
        model.generate()
        val first = requireNotNull(idle(model).output)
        val keys = setOf("Jc", "Jmin", "Jmax") +
            (1..4).map { "S$it" } + (1..4).map { "H$it" }
        fun junk(text: String) = text.lineSequence().map { it.substringBefore('=').trim() }
            .filter { it in keys }.toSet()
        fun unchanged(text: String) = text.lineSequence().filter {
            it.substringBefore('=').trim() !in keys
        }.toList()
        assertEquals(keys, junk(first.text))

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(noJunk = true))
        model.generate()
        val disabled = requireNotNull(idle(model).output)
        assertEquals(first.fileName, disabled.fileName)
        assertTrue(junk(disabled.text).isEmpty())
        assertEquals(unchanged(first.text), unchanged(disabled.text))

        model.editConfiguration()
        model.settings(model.state.value.settings.copy(noJunk = false))
        model.generate()
        val restored = requireNotNull(idle(model).output)
        assertEquals(first.fileName, restored.fileName)
        assertEquals(first.text, restored.text)
        assertEquals(1, registrations)
    }

    @Test fun disposeClearsAccountAndRejectsNewOperations() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.generate()
        assertNotNull(idle(model).output)
        model.dispose()
        assertEquals(WarpViewModel.State(), model.state.value)
        model.generate()
        model.regenerate()
        model.settings(model.state.value.settings.copy(mtu = 1400))
        model.transport(WarpViewModel.Transport.LOCAL_PROXY)
        assertEquals(WarpViewModel.State(), model.state.value)
        assertEquals(1, registrations)
    }

    @Test fun disposeDuringRegistrationRejectsLateAccount() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val model = WarpViewModel(::asset, this, registerNetwork = {
            // Simulate a provider that completes after cancellation.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            account(1)
        })
        model.generate()
        assertTrue(model.state.value.busy)
        model.dispose()
        gate.complete(Unit)
        kotlinx.coroutines.yield()
        assertEquals(WarpViewModel.State(), model.state.value)
    }

    @Test fun initialAwg1EnabledAndExternalEditActionsFollowAccountLifecycle() = runBlocking {
        val model = WarpViewModel(::asset, this, registerNetwork = { account(1) })
        assertFalse(model.state.value.settings.noJunk)
        assertFalse(model.state.value.canShowEditActions)
        model.generate()
        val generated = idle(model)
        val output = requireNotNull(generated.output)
        val expected = setOf("Jc", "Jmin", "Jmax") + (1..4).map { "S$it" } + (1..4).map { "H$it" }
        val present = output.text.lineSequence().map { it.substringBefore('=').trim() }
            .filter { it in expected }.toSet()
        assertEquals(expected, present)
        assertFalse(generated.canShowEditActions)
        model.editConfiguration()
        assertTrue(model.state.value.canShowEditActions)
        model.generate()
        assertEquals(output.text, requireNotNull(idle(model).output).text)
        model.editConfiguration()
        model.requestResetAccount()
        model.confirmResetAccount()
        assertFalse(model.state.value.canShowEditActions)
    }

    @Test fun resetConfirmationPreservesAccountUntilConfirmed() = runBlocking {
        var registrations = 0
        val model = WarpViewModel(::asset, this, registerNetwork = { account(++registrations) })
        model.requestResetAccount()
        assertFalse(model.state.value.resetRequested)
        model.settings(model.state.value.settings.copy(mtu = 1400))
        model.generate()
        val initial = idle(model)
        assertNotNull(initial.output)
        model.confirmResetAccount()
        assertEquals(initial, model.state.value)
        model.requestResetAccount()
        assertTrue(model.state.value.resetRequested)
        assertSame(initial.output, model.state.value.output)
        model.generate()
        model.regenerate()
        assertFalse(model.state.value.busy)
        assertEquals(1, registrations)
        model.dismissResetAccount()
        assertEquals(initial, model.state.value)
        model.editConfiguration()
        val editorSettings = model.state.value.settings
        assertEquals(WarpPresets.EndpointMode.CUSTOM, editorSettings.endpointMode)
        assertTrue(requireNotNull(initial.output).text.contains("Endpoint = ${editorSettings.customEndpoint}"))
        model.requestResetAccount()
        assertTrue(model.state.value.resetRequested)
        model.confirmResetAccount()
        val reset = model.state.value
        assertFalse(reset.resetRequested)
        assertNull(reset.accountAddress)
        assertNull(reset.output)
        assertNull(reset.error)
        // Reset removes account credentials, not the now-materialized editor values.
        assertEquals(editorSettings, reset.settings)
        model.generate()
        assertNotNull(idle(model).output)
        assertEquals(2, registrations)
    }

    @Test fun explicitTransportSurvivesEndpointRetryAndSharesEnrollment() = runBlocking {
        val api = MasqueApiFixture()
        val seen = mutableListOf<MasqueExporter.Http>()
        val h2 = MasqueExporter.Http.H2
        val h3 = MasqueExporter.Http.H3
        val auto = MasqueExporter.Http.AUTO
        val model = WarpViewModel(::asset, this, registerMasqueNetwork = api::register, strategyNetwork = { null },
            probe = { raw ->
                val node = org.json.JSONObject(raw).getJSONArray("outbounds").getJSONObject(0)
                assertEquals(api.peer, node.getJSONObject("credentials").getString("public_key"))
                seen += when {
                    node.getBoolean("use_http2") -> h2
                    node.optBoolean("auto_http2") -> auto
                    else -> h3
                }
                if (seen.size == 1) throw MasqueFailure(MasqueStage.CONNECTION)
                val major = if (seen.last() == h2) 2 else 3
                kotlinx.coroutines.currentCoroutineContext()[MasqueTrace]!!.accept("2,$major" + ",0".repeat(13))
                31
            })
        model.protocol(WarpViewModel.Protocol.MASQUE)
        for (http in listOf(h2, h3, auto, h2)) {
            model.masqueSettings(MasqueExporter.Settings(http = http), selectHttp = true)
            model.generate()
            val state = idle(model)
            assertNull(state.error)
            assertEquals(http, state.result?.candidate?.choice?.http)
            assertEquals(if (http == h2) "MASQUE H2" else "MASQUE H3", state.result?.observed)
            model.editConfiguration()
        }
        assertEquals(listOf(h2, h2, h3, auto, h2), seen)
        assertEquals(listOf("GET", "POST", "PATCH"), api.methods)
        model.dispose()
    }

    @Test fun wireGuardReportsStatusAndNeverFallsBackOnPostOrHttpErrors() = runBlocking {
        for (stage in listOf("GET", "POST")) {
            val api = MasqueApiFixture()
            api.reply = { if (it.method == stage) api.response(it, 403) else api.success(it) }
            val model = WarpViewModel(::asset, this, registerDpi = { throw AssertionError("unexpected fallback") },
                registerNetwork = { WarpApi.register(it, baseClient = api.client, limits = api.limit) })
            model.generate()
            val message = requireNotNull(idle(model).error)
            val logs = model.logsText()
            val failure = logs.lineSequence().single { it.contains(" FAILED ") }
            for (expected in listOf("protocol=WIREGUARD", "transport=AUTO", "via=DIRECT", "stage=$stage",
                "api=" + WarpApiHosts.ordered.first(), "status=403", "phase=HTTP", "code=HTTP", "elapsed_ms=")) {
                assertTrue(failure.contains(expected))
            }
            assertTrue(message.contains(stage) && message.contains("HTTP 403"))
            assertFalse((message + logs).contains("secret"))
            assertEquals(if (stage == "POST") listOf("GET", "POST") else listOf("GET"), api.methods)
            model.dispose()
        }
    }

    @Test fun diagnosticLogRetainsFailureAndSuccessWithoutSecrets() = runBlocking {
        var calls = 0
        val model = WarpViewModel(::asset, this, registerNetwork = {
            if (++calls == 1) throw java.net.SocketTimeoutException("secret-token")
            account(calls)
        })
        model.generate()
        assertNotNull(idle(model).error)
        model.generate()
        assertNotNull(idle(model).output)
        model.generate()
        assertNotNull(idle(model).output)
        val log = model.logsText()
        assertTrue(log.contains("FAILED"))
        assertTrue(log.contains("code=TIMEOUT"))
        assertTrue(log.contains("REGISTERED"))
        assertTrue(log.contains("SUCCESS"))
        assertTrue(log.contains("SESSION_REUSE"))
        assertFalse(log.contains("secret-token"))
        assertFalse(log.contains("test-private"))
        assertFalse(log.contains("192.0.2."))
        model.clearLogs()
        assertTrue(model.logs.value.isEmpty())
    }

    @Test fun registrationPreferencesRemainSeparateAndPreserveExistingOutput() = runBlocking {
        val model = WarpViewModel(::asset, this, registerNetwork = { account(1) },
            initialPreferences = com.niefigger.wptoolkit.generator.common.ToolkitPreferences(
                wireGuardRegistration = com.niefigger.wptoolkit.generator.common.ToolkitPreferences.Registration.DIRECT,
                masqueRegistration = com.niefigger.wptoolkit.generator.common.ToolkitPreferences.Registration.LOCAL_PROXY))
        assertEquals(WarpViewModel.Transport.DIRECT, model.state.value.transport)
        model.generate()
        val completed = idle(model)
        assertNotNull(completed.output)
        model.applyRegistrationDefaults(com.niefigger.wptoolkit.generator.common.ToolkitPreferences(
            wireGuardRegistration = com.niefigger.wptoolkit.generator.common.ToolkitPreferences.Registration.LOCAL_PROXY,
            masqueRegistration = com.niefigger.wptoolkit.generator.common.ToolkitPreferences.Registration.BYEDPI))
        assertEquals(completed.output, model.state.value.output)
        assertEquals(completed.accountAddress, model.state.value.accountAddress)
        assertEquals(WarpViewModel.Transport.LOCAL_PROXY, model.state.value.transport)
        model.protocol(WarpViewModel.Protocol.MASQUE)
        assertEquals(WarpViewModel.Transport.AUTO, model.state.value.transport)
        model.protocol(WarpViewModel.Protocol.WIREGUARD)
        assertEquals(WarpViewModel.Transport.LOCAL_PROXY, model.state.value.transport)
        model.dispose()
    }

}
