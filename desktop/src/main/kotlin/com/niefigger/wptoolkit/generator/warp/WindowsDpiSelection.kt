package com.niefigger.wptoolkit.generator.warp

/** Read-only preflight and short-lived ranking hints, not proof of POST success. */
internal object WindowsDpiSelection {
    const val FAILURE_TTL_MS = 30 * 60 * 1000L

    fun order(candidates: List<DpiStrategySelector.Strategy>, preferred: String?, recentFailures: Set<String>): List<DpiStrategySelector.Strategy> =
        candidates.distinctBy { it.id }.sortedWith(compareBy<DpiStrategySelector.Strategy> { it.id in recentFailures }
            .thenBy { it.id != preferred })
}
