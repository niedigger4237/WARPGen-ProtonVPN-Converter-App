package io.nekohasekai.sagernet.generator.warp

/** Read-only preflight and short-lived ranking hints, not proof of POST success. */
internal object WindowsDpiSelection {
    const val FAILURE_TTL_MS = 30 * 60 * 1000L

    fun order(candidates: List<DpiStrategySelector.Strategy>, preferred: String?, recentFailures: Set<String>): List<DpiStrategySelector.Strategy> =
        candidates.distinctBy { it.id }.sortedWith(compareBy<DpiStrategySelector.Strategy> { it.id in recentFailures }
            .thenBy { it.id != preferred })

    // Known API GET returns 404. Reject redirects, authentication/permission
    // errors, rate limits, and unrelated 4xx; no registration is performed.
    fun acceptableProbeStatus(code: Int): Boolean = code in 200..299 || code == 404 || code == 405

    fun repeatProbe(checkCancelled: () -> Unit, probe: (Int) -> Boolean): Boolean {
        for (attempt in 1..2) {
            checkCancelled()
            if (!probe(attempt)) return false
        }
        checkCancelled()
        return true
    }
}
