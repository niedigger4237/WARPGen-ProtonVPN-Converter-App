package com.niefigger.wptoolkit

import android.content.Context
import com.niefigger.wptoolkit.generator.common.ToolkitPreferences

internal class AndroidToolkitPreferences(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("toolkit_preferences", Context.MODE_PRIVATE)
    fun read(): ToolkitPreferences = ToolkitPreferences.decode(runCatching { store.getString("v1", null) }.getOrNull())
    fun save(value: ToolkitPreferences): Boolean = runCatching {
        store.edit().putString("v1", value.normalized().encode()).commit()
    }.getOrDefault(false)
}
