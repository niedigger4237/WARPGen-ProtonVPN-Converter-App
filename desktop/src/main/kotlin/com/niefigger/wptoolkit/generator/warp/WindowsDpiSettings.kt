package com.niefigger.wptoolkit.generator.warp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import org.json.JSONArray
import org.json.JSONObject

internal class WindowsDpiSettings(private val directory: Path, readAsset: (String) -> String) {
    val imported by lazy { DpiStrategyCatalog.imported(readAsset("generator/byedpi-manager/strategies.tsv")) }
    private val file = directory.resolve("warp-dpi.json")
    private var revision = 0L
    @Synchronized fun revision(): Long = revision
    val diagnosticPath: Path get() = directory.resolve("warp-dpi.log")
    companion object {
        internal const val MAX_SETTINGS_BYTES = 4 * 1024 * 1024
    }

    // Missing files are normal on first launch. Malformed or unreadable files
    // are different: automatic history updates must not overwrite them.
    private fun readOrNull(): JSONObject? = try {
        if (Files.notExists(file)) JSONObject()
        else if (!Files.isRegularFile(file)) null
        else {
            val bytes = Files.newInputStream(file).use { it.readNBytes(MAX_SETTINGS_BYTES + 1) }
            if (bytes.size > MAX_SETTINGS_BYTES) null
            else JSONObject(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString())
        }
    } catch (_: Exception) { null }

    private fun read(): JSONObject = readOrNull() ?: JSONObject()

    private fun write(json: JSONObject) {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_SETTINGS_BYTES) { "Settings exceed the 4 MiB limit" }
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, "warp-dpi-", ".tmp")
        try {
            Files.write(temp, bytes)
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING) }
        } finally { Files.deleteIfExists(temp) }
    }
    private fun decode(p: JSONObject): DpiStrategyCatalog.Settings {
        val custom = DpiSettingsCodec.decodeCustom(p.optJSONArray("custom"))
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
    @Synchronized fun preferred(settings: DpiStrategyCatalog.Settings): String? {
        if (!settings.rememberSuccessful) return null
        val p = read().takeIf { hasCurrentBackend(it) } ?: return null
        return DpiStrategyCatalog.preferred(p.optString("strategy"), p.optString("strategy_fingerprint"), available(settings))
    }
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

    @Synchronized fun recordFailure(strategy: DpiStrategySelector.Strategy, settings: DpiStrategyCatalog.Settings, tlsMode: WindowsDpiTls.Mode, httpMode: WindowsDpiTls.HttpMode, backend: WindowsDpiBackend = backend(), expectedRevision: Long = revision): Boolean {
        if (revision != expectedRevision) return false
        val p = readOrNull() ?: return false
        if (!sameContext(p, settings, tlsMode, httpMode, backend) || !available(settings).contains(strategy)) return false
        val failures = activeFailures(p).toMutableMap()
        failures[strategy.id] = System.currentTimeMillis()
        if (!hasCurrentBackend(p) || p.optString("strategy") == strategy.id) {
            p.remove("strategy")
            p.remove("strategy_fingerprint")
        }
        p.put("backend", backend.name)
        p.put("recent_registration_failures", JSONObject(failures))
        return runCatching { write(p) }.isSuccess
    }

    @Synchronized fun save(updated: DpiStrategyCatalog.Settings, forget: Boolean = false, tlsMode: WindowsDpiTls.Mode = tlsMode(), httpMode: WindowsDpiTls.HttpMode = httpMode(), backend: WindowsDpiBackend = backend()) {
        require(updated.timeout in 1..120)
        val old = read()
        val previous = decode(old)
        val preferred = DpiStrategyCatalog.preferred(old.optString("strategy"), old.optString("strategy_fingerprint"), available(previous))
            ?.takeIf { hasCurrentBackend(old) }
        val array = DpiSettingsCodec.encodeCustom(updated.custom)
        val json = JSONObject().put("timeout", updated.timeout).put("custom", array)
            .put("tls_provider", tlsMode.name)
            .put("http_mode", httpMode.name)
            .put("backend", backend.name)
            .put("remember_successful", updated.rememberSuccessful).put("disabled", JSONArray(updated.disabled.toList()))
        if (!forget && tlsMode == WindowsDpiTls.Mode.parse(old.optString("tls_provider")) && httpMode == WindowsDpiTls.HttpMode.parse(old.optString("http_mode")) && backend == WindowsDpiBackend.parse(old.optString("backend")) && updated.rememberSuccessful && DpiStrategyCatalog.retainPreferred(preferred, previous, updated))
            json.put("strategy", preferred).put("strategy_fingerprint", old.optString("strategy_fingerprint"))
        if (!forget && sameContext(old, updated, tlsMode, httpMode, backend))
            json.put("recent_registration_failures", JSONObject(activeFailures(old)))
        write(json)
        if (forget || !sameContext(old, updated, tlsMode, httpMode, backend)) revision++
    }
    @Synchronized fun recordSuccess(match: DpiStrategySelector.Match, settings: DpiStrategyCatalog.Settings, tlsMode: WindowsDpiTls.Mode, httpMode: WindowsDpiTls.HttpMode, backend: WindowsDpiBackend = backend(), expectedRevision: Long = revision) {
        if (revision != expectedRevision) return
        val p = readOrNull() ?: return
        if (!sameContext(p, settings, tlsMode, httpMode, backend) || !available(settings).contains(match.strategy)) return
        val failures = activeFailures(p).filterKeys { it != match.strategy.id }
        if (!hasCurrentBackend(p)) {
            p.remove("strategy")
            p.remove("strategy_fingerprint")
        }
        p.put("backend", backend.name)
        p.put("recent_registration_failures", JSONObject(failures))
        if (settings.rememberSuccessful) p.put("strategy", match.strategy.id)
            .put("strategy_fingerprint", DpiStrategyCatalog.fingerprint(match.strategy))
        else {
            p.remove("strategy")
            p.remove("strategy_fingerprint")
        }
        runCatching { write(p) }
    }
}
