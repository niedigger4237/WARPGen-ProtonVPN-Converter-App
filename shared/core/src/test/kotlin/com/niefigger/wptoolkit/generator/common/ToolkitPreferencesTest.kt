package com.niefigger.wptoolkit.generator.common

import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection
import org.junit.Assert.*
import org.junit.Test

class ToolkitPreferencesTest {
    @Test fun roundTripAndSafeDefaults() {
        val custom = ToolkitPreferences(ToolkitPreferences.Theme.DARK, ToolkitPreferences.Registration.BYEDPI,
            ToolkitPreferences.Registration.LOCAL_PROXY, false, true, false,
            ProtonAwgSelection.Mode.LOWEST_LATENCY, false, false)
        assertEquals(custom, ToolkitPreferences.decode(custom.encode()))
        assertEquals(ToolkitPreferences(), ToolkitPreferences.decode("invalid"))
        assertEquals(ToolkitPreferences(), ToolkitPreferences.decode("{\"version\":99}"))
        assertEquals(ToolkitPreferences.Registration.AUTO, ToolkitPreferences.decode(
            "{\"version\":1,\"masque_registration\":\"BYEDPI\"}").masqueRegistration)
        assertTrue(ToolkitPreferences.decode("{\"version\":1,\"awg_mode\":\"unknown\"}").verifyChain)
    }
}
