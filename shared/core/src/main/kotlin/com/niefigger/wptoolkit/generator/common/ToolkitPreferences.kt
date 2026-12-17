package com.niefigger.wptoolkit.generator.common

import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection
import org.json.JSONObject

/** Only non-secret preferences. Never stores accounts, endpoints, or configs. */
internal data class ToolkitPreferences(
    val theme: Theme = Theme.SYSTEM,
    val wireGuardRegistration: Registration = Registration.AUTO,
    val masqueRegistration: Registration = Registration.AUTO,
    val verifyChain: Boolean = true,
    val localProxy: Boolean = false,
    val autoAwg: Boolean = false,
    val awgMode: ProtonAwgSelection.Mode = ProtonAwgSelection.Mode.ADAPTIVE,
    val reuseAwg: Boolean = true,
    val followLogs: Boolean = true
) {
    enum class Theme { SYSTEM, LIGHT, DARK }
    enum class Registration { AUTO, DIRECT, LOCAL_PROXY, BYEDPI }

    fun normalized() = if (masqueRegistration == Registration.BYEDPI) copy(masqueRegistration = Registration.AUTO) else this

    fun encode(): String = JSONObject().put("version", 1)
        .put("theme", theme.name).put("wg_registration", wireGuardRegistration.name)
        .put("masque_registration", masqueRegistration.name).put("verify_chain", verifyChain)
        .put("local_proxy", localProxy).put("auto_awg", autoAwg).put("awg_mode", awgMode.name)
        .put("reuse_awg", reuseAwg).put("follow_logs", followLogs).toString()

    companion object {
        const val MAX_BYTES = 4096
        private inline fun <reified E : Enum<E>> choice(json: JSONObject, key: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == json.optString(key) } ?: fallback

        fun decode(raw: String?): ToolkitPreferences {
            if (raw.isNullOrBlank() || raw.length > MAX_BYTES) return ToolkitPreferences()
            return runCatching {
                val json = JSONObject(raw)
                if (json.optInt("version") != 1) return ToolkitPreferences()
                ToolkitPreferences(
                    theme = choice(json, "theme", Theme.SYSTEM),
                    wireGuardRegistration = choice(json, "wg_registration", Registration.AUTO),
                    masqueRegistration = choice(json, "masque_registration", Registration.AUTO),
                    verifyChain = json.optBoolean("verify_chain", true),
                    localProxy = json.optBoolean("local_proxy", false),
                    autoAwg = json.optBoolean("auto_awg", false),
                    awgMode = choice(json, "awg_mode", ProtonAwgSelection.Mode.ADAPTIVE),
                    reuseAwg = json.optBoolean("reuse_awg", true),
                    followLogs = json.optBoolean("follow_logs", true)
                ).normalized()
            }.getOrDefault(ToolkitPreferences())
        }
    }
}
