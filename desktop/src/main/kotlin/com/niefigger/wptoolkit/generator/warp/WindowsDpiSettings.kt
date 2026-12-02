package com.niefigger.wptoolkit.generator.warp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import org.json.JSONArray
import org.json.JSONObject

internal class WindowsDpiSettings(private val directory: Path, readAsset: (String) -> String) {
    val imported = DpiStrategyCatalog.imported(readAsset("generator/byedpi-manager/strategies.tsv"))
    private val file = directory.resolve("warp-dpi.json")
    val diagnosticPath: Path get() = directory.resolve("warp-dpi.log")
    private fun read(): JSONObject = runCatching {
        if (Files.isRegularFile(file)) JSONObject(Files.readString(file)) else JSONObject()
    }.getOrElse { JSONObject() }
    private fun write(json: JSONObject) {
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, "warp-dpi-", ".tmp")
        try {
            Files.writeString(temp, json.toString())
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }
    private fun decode(p: JSONObject): DpiStrategyCatalog.Settings {
        val array = p.optJSONArray("custom") ?: JSONArray()
        val custom = (0 until array.length()).mapNotNull {
            val item = array.optJSONObject(it) ?: return@mapNotNull null
            val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            DpiStrategyCatalog.Custom(id, item.optString("name"), item.optString("args"), item.optBoolean("enabled", true))
        }
        val disabled = p.optJSONArray("disabled") ?: JSONArray()
        return DpiStrategyCatalog.Settings(p.optInt("timeout", 6).coerceIn(1, 120), custom,
            p.optBoolean("remember_successful", true),
            (0 until disabled.length()).map { disabled.optString(it) }.toSet())
    }
    @Synchronized fun settings() = decode(read())
    @Synchronized fun tlsMode(): WindowsDpiTls.Mode = WindowsDpiTls.Mode.parse(read().optString("tls_provider"))
    @Synchronized fun backend(): WindowsDpiBackend = WindowsDpiBackend.parse(read().optString("backend"))
    @Synchronized fun httpMode(): WindowsDpiTls.HttpMode = WindowsDpiTls.HttpMode.parse(read().optString("http_mode"))
    fun available(settings: DpiStrategyCatalog.Settings) = DpiStrategyCatalog.available(imported, settings)
    @Synchronized fun preferred(settings: DpiStrategyCatalog.Settings): String? =
        if (settings.rememberSuccessful) read().takeIf { hasCurrentBackend(it) }?.optString("strategy")?.takeIf(String::isNotBlank) else null
    @Synchronized fun recentFailures(): Set<String> = activeFailures(read()).keys

    private fun hasCurrentBackend(p: JSONObject): Boolean = WindowsDpiBackend.entries.any { it.name == p.optString("backend") }

    private fun activeFailures(p: JSONObject): Map<String, Long> {
        if (!hasCurrentBackend(p)) return emptyMap()
        val entries = p.optJSONObject("recent_registration_failures") ?: return emptyMap()
        val now = System.currentTimeMillis()
        return entries.keys().asSequence().mapNotNull { id ->
            val at = entries.optLong(id, -1L)
            if (at in (now - WindowsDpiSelection.FAILURE_TTL_MS)..now) id to at else null
        }.toMap()
    }

    private fun sameContext(p: JSONObject, settings: DpiStrategyCatalog.Settings, tlsMode: WindowsDpiTls.Mode, httpMode: WindowsDpiTls.HttpMode, backend: WindowsDpiBackend): Boolean =
        decode(p) == settings && WindowsDpiTls.Mode.parse(p.optString("tls_provider")) == tlsMode &&
            WindowsDpiTls.HttpMode.parse(p.optString("http_mode")) == httpMode && WindowsDpiBackend.parse(p.optString("backend")) == backend

    @Synchronized fun recordFailure(strategy: DpiStrategySelector.Strategy, settings: DpiStrategyCatalog.Settings, tlsMode: WindowsDpiTls.Mode, httpMode: WindowsDpiTls.HttpMode, backend: WindowsDpiBackend = backend()): Boolean {
        val p = read()
        if (!sameContext(p, settings, tlsMode, httpMode, backend) || !available(settings).contains(strategy)) return false
        val failures = activeFailures(p).toMutableMap()
        failures[strategy.id] = System.currentTimeMillis()
        if (!hasCurrentBackend(p) || p.optString("strategy") == strategy.id) p.remove("strategy")
        p.put("backend", backend.name)
        p.put("recent_registration_failures", JSONObject(failures))
        return runCatching { write(p) }.isSuccess
    }

    @Synchronized fun save(updated: DpiStrategyCatalog.Settings, forget: Boolean = false, tlsMode: WindowsDpiTls.Mode = tlsMode(), httpMode: WindowsDpiTls.HttpMode = httpMode(), backend: WindowsDpiBackend = backend()) {
        require(updated.timeout in 1..120)
        val old = read()
        val previous = decode(old)
        val preferred = old.takeIf { hasCurrentBackend(it) }?.optString("strategy")?.takeIf(String::isNotBlank)
        val array = JSONArray()
        updated.custom.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name).put("args", it.args).put("enabled", it.enabled)) }
        val json = JSONObject().put("timeout", updated.timeout).put("custom", array)
            .put("tls_provider", tlsMode.name)
            .put("http_mode", httpMode.name)
            .put("backend", backend.name)
            .put("remember_successful", updated.rememberSuccessful).put("disabled", JSONArray(updated.disabled.toList()))
        if (!forget && tlsMode == WindowsDpiTls.Mode.parse(old.optString("tls_provider")) && httpMode == WindowsDpiTls.HttpMode.parse(old.optString("http_mode")) && backend == WindowsDpiBackend.parse(old.optString("backend")) && updated.rememberSuccessful && DpiStrategyCatalog.retainPreferred(preferred, previous, updated))
            json.put("strategy", preferred)
        if (!forget && sameContext(old, updated, tlsMode, httpMode, backend))
            json.put("recent_registration_failures", JSONObject(activeFailures(old)))
        write(json)
    }
    @Synchronized fun recordSuccess(match: DpiStrategySelector.Match, settings: DpiStrategyCatalog.Settings, tlsMode: WindowsDpiTls.Mode, httpMode: WindowsDpiTls.HttpMode, backend: WindowsDpiBackend = backend()) {
        val p = read()
        if (!sameContext(p, settings, tlsMode, httpMode, backend) || !available(settings).contains(match.strategy)) return
        val failures = activeFailures(p).filterKeys { it != match.strategy.id }
        if (!hasCurrentBackend(p)) p.remove("strategy")
        p.put("backend", backend.name)
        p.put("recent_registration_failures", JSONObject(failures))
        if (settings.rememberSuccessful) p.put("strategy", match.strategy.id)
        runCatching { write(p) }
    }
}
