package com.niefigger.wptoolkit.generator

import com.niefigger.wptoolkit.generator.proton.ProtonPresets
import com.niefigger.wptoolkit.generator.warp.WarpPresets
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PresetLoadingTest {
    private fun asset(name: String): String =
        requireNotNull(javaClass.classLoader.getResourceAsStream(name)).bufferedReader().use { it.readText() }

    @Test fun warpBasicSettingsDoNotReadAssets() {
        val reads = mutableListOf<String>()
        val presets = WarpPresets { reads += it; asset(it) }
        assertTrue(presets.dns.isNotEmpty())
        assertEquals(listOf("0.0.0.0/0", "::/0"), presets.allowedIps(true, false, emptySet()))
        assertTrue(reads.isEmpty())
        val first = presets.newSeed(Random(42))
        assertEquals(first, presets.newSeed(Random(42)))
        assertTrue(presets.siteNames.isNotEmpty())
        assertTrue(presets.clash.isNotEmpty())
        assertEquals(listOf("generator/warp_data.json"), reads)
    }

    @Test fun protonOnlyLoadsDomainsWhenNeeded() {
        val reads = mutableListOf<String>()
        val presets = ProtonPresets { reads += it; asset(it) }
        assertTrue(reads.isEmpty())
        val defaults = presets.defaults()
        presets.randomI1(defaults, Random(42))
        assertEquals(listOf("generator/proton_i1.json"), reads)
        val first = presets.randomWireSock(defaults, Random(42))
        assertEquals(first, presets.randomWireSock(defaults, Random(42)))
        assertEquals(listOf("generator/proton_i1.json", "generator/warp_data.json"), reads)
    }
}
