package com.niefigger.wptoolkit.generator.warp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DpiSettingsCodecTest {
    @Test fun preservesCustomStrategies() {
        val original = listOf(
            DpiStrategyCatalog.Custom("custom-1", "First", "--split 1+s"),
            DpiStrategyCatalog.Custom("custom-2", "Second", "--tlsrec 1+s", false)
        )
        assertEquals(original, DpiSettingsCodec.decodeCustom(JSONArray(DpiSettingsCodec.encodeCustom(original).toString())))
    }

    @Test fun skipsInvalidEntriesAndDefaultsEnabled() {
        val entries = JSONArray().put(JSONObject()).put("invalid")
            .put(JSONObject().put("id", " "))
            .put(JSONObject().put("id", "valid").put("args", "--split 1"))
        assertEquals(listOf(DpiStrategyCatalog.Custom("valid", "", "--split 1")), DpiSettingsCodec.decodeCustom(entries))
        assertTrue(DpiSettingsCodec.decodeCustom(null).isEmpty())
    }
}
