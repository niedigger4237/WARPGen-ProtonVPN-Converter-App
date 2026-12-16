package com.niefigger.wptoolkit.generator.proton

/** Local builds may omit the optional native library, never fake a successful check. */
internal object AndroidNativeProbe {
    fun create(): (suspend (String) -> Int)? = null
}
