package com.niefigger.wptoolkit.generator.warp

import org.json.JSONArray
import org.json.JSONObject

internal object DpiSettingsCodec {
    fun decodeCustom(array: JSONArray?): List<DpiStrategyCatalog.Custom> =
        (0 until (array?.length() ?: 0)).mapNotNull { index ->
            val item = array?.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            DpiStrategyCatalog.Custom(id, item.optString("name"), item.optString("args"), item.optBoolean("enabled", true))
        }

    fun encodeCustom(custom: List<DpiStrategyCatalog.Custom>): JSONArray =
        JSONArray().apply {
            custom.forEach {
                put(JSONObject().put("id", it.id).put("name", it.name)
                    .put("args", it.args).put("enabled", it.enabled))
            }
        }
}
