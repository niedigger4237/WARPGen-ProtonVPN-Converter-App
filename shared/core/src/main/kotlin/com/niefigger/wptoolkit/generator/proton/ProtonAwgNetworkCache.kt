package com.niefigger.wptoolkit.generator.proton

/** Session-local hints only. The caller must still verify both hops.
 * Never retain credentials, generated JSON or network identity on disk. */
internal class ProtonAwgNetworkCache<K : Any>(
    now: () -> Long, ttlMs: Long = 30 * 60 * 1000L, capacity: Int = 8
) : StrategyCache<K, ProtonAwgSelection.Candidate>(now, ttlMs, capacity, { candidate ->
    ProtonAwgSelection.isSupportedCandidate(candidate) &&
        (candidate.nativeProfile == null || candidate.nativeProfile == ProtonNativeAwg.Profile.STUN ||
            candidate.nativeDomain != null)
})

internal open class StrategyCache<K : Any, V : Any>(
    private val now: () -> Long,
    private val ttlMs: Long = 30 * 60 * 1000L,
    private val capacity: Int = 8,
    private val admit: (V) -> Boolean = { true }
) {
    init { require(ttlMs > 0 && capacity in 1..32) }
    private data class Entry<V>(val candidate: V, val verifiedAt: Long)
    private val entries = LinkedHashMap<K, Entry<V>>(capacity, 0.75f, true)

    fun get(key: K?): V? {
        if (key == null) return null
        val entry = entries[key] ?: return null
        val age = now() - entry.verifiedAt
        if (age < 0 || age >= ttlMs || !admit(entry.candidate)) {
            entries.remove(key)
            return null
        }
        return entry.candidate
    }

    fun remember(key: K?, candidate: V) {
        if (key == null || !admit(candidate)) return
        entries[key] = Entry(candidate, now())
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun forget(key: K?) { if (key != null) entries.remove(key) }
    fun clear() = entries.clear()
}

internal class AwgScope(private val identity: Any, private val registration: String) {
    override fun equals(other: Any?) = other is AwgScope &&
        other.identity == identity && other.registration == registration
    override fun hashCode() = 31 * identity.hashCode() + registration.hashCode()
    override fun toString() = "AwgScope(redacted)"
}

internal suspend fun networkScope(provider: () -> Any?, registration: String): AwgScope? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        provider()?.let { AwgScope(it, registration) }
    }
