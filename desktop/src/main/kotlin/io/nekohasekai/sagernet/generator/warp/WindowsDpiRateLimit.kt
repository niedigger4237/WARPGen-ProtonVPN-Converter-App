package io.nekohasekai.sagernet.generator.warp

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/** Not an IOException: selection must not retry another strategy on HTTP 429. */
internal class WindowsDpiRateLimited(val retryAtMillis: Long?) : IllegalStateException(
    if (retryAtMillis == null) "Cloudflare HTTP 429: too many requests. Try again later."
    else "Cloudflare HTTP 429: too many requests. Retry after ${java.time.Instant.ofEpochMilli(retryAtMillis)}."
)

internal object WindowsDpiRateLimit {
    private val until = AtomicLong(0)

    fun retryAt(value: String?, now: Long): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seconds = raw.toLongOrNull()
        if (seconds != null) {
            if (seconds < 0 || seconds > (Long.MAX_VALUE - now) / 1000) return null
            return now + seconds * 1000
        }
        return runCatching {
            ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()?.coerceAtLeast(now)
    }

    fun check(now: Long = System.currentTimeMillis()) {
        val deadline = until.get()
        if (deadline > now) throw WindowsDpiRateLimited(deadline)
    }

    fun rejectIfLimited(code: Int, retryAfter: String?, method: String, log: (String) -> Unit) {
        if (code != 429) return
        val deadline = retryAt(retryAfter, System.currentTimeMillis())
        if (deadline != null) until.accumulateAndGet(deadline) { previous, next -> maxOf(previous, next) }
        log("Cloudflare rate limit: HTTP 429 on $method; retry_at_ms=${deadline ?: "unknown"}; no automatic retry")
        throw WindowsDpiRateLimited(deadline)
    }
}
