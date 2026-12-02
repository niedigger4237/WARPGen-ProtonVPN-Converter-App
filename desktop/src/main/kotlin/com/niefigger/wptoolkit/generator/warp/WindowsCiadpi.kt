package com.niefigger.wptoolkit.generator.warp

import java.io.Closeable
import java.net.Proxy

internal enum class WindowsDpiBackend {
    DLL;
    companion object {
        fun parse(value: String) = DLL
    }
}

internal interface WindowsDpiSession : Closeable {
    val proxy: Proxy
    fun status(): String
}
