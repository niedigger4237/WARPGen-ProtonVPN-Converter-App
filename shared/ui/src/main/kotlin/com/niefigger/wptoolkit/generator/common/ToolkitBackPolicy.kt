package com.niefigger.wptoolkit.generator.common

/** Back only changes navigation, never tool state, configuration or operation scope. */
internal object ToolkitBackPolicy {
    enum class Action { CLOSE_DRAWER, SETTINGS_HOME, RETURN_TO_TOOL, RETURN_TO_WARP, SYSTEM }

    fun resolve(page: ToolkitPage, section: SettingsSection, drawerOpen: Boolean): Action = when {
        drawerOpen -> Action.CLOSE_DRAWER
        page == ToolkitPage.SETTINGS && section != SettingsSection.HOME -> Action.SETTINGS_HOME
        page == ToolkitPage.SETTINGS || page == ToolkitPage.LOGS || page == ToolkitPage.ABOUT -> Action.RETURN_TO_TOOL
        page == ToolkitPage.PROTON -> Action.RETURN_TO_WARP
        else -> Action.SYSTEM
    }

    fun lastTool(current: ToolkitPage, target: ToolkitPage): ToolkitPage = when {
        target == ToolkitPage.WARP || target == ToolkitPage.PROTON -> target
        current == ToolkitPage.PROTON -> current
        else -> ToolkitPage.WARP
    }
}
