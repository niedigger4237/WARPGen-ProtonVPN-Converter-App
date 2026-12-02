package com.niefigger.wptoolkit.generator.warp

/** Only adapt trusted bundled presets, never silently rewrite user-defined arguments. */
internal object WindowsDpiCompatibility {
    private val unsupportedFlags = setOf("-S", "--md5sig", "-Y", "--drop-sack", "-Z", "--wait-send")

    fun adapt(strategy: DpiStrategySelector.Strategy): DpiStrategySelector.Strategy {
        if (strategy.id.startsWith("custom-")) return strategy
        val args = strategy.arguments.filterNot { it in unsupportedFlags }
        // Do not transform a strategy containing only unsupported options into Direct.
        if (args.isEmpty() && strategy.arguments.isNotEmpty()) return strategy
        return strategy.copy(arguments = args)
    }
}
