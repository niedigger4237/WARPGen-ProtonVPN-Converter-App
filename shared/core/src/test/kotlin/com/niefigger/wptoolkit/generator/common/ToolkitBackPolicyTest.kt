package com.niefigger.wptoolkit.generator.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolkitBackPolicyTest {
    @Test fun drawerTakesPriorityAndEveryNestedSettingsPageReturnsHome() {
        for (section in SettingsSection.entries) {
            assertEquals(ToolkitBackPolicy.Action.CLOSE_DRAWER,
                ToolkitBackPolicy.resolve(ToolkitPage.SETTINGS, section, true))
            assertEquals(if (section == SettingsSection.HOME) ToolkitBackPolicy.Action.RETURN_TO_TOOL
                else ToolkitBackPolicy.Action.SETTINGS_HOME,
                ToolkitBackPolicy.resolve(ToolkitPage.SETTINGS, section, false))
        }
    }

    @Test fun auxiliaryPagesReturnToLastToolAndOnlyWarpRootDelegatesToAndroid() {
        for (page in listOf(ToolkitPage.LOGS, ToolkitPage.ABOUT, ToolkitPage.SETTINGS)) {
            assertEquals(ToolkitBackPolicy.Action.RETURN_TO_TOOL,
                ToolkitBackPolicy.resolve(page, SettingsSection.HOME, false))
            assertEquals(ToolkitPage.PROTON, ToolkitBackPolicy.lastTool(ToolkitPage.PROTON, page))
        }
        assertEquals(ToolkitBackPolicy.Action.RETURN_TO_WARP,
            ToolkitBackPolicy.resolve(ToolkitPage.PROTON, SettingsSection.HOME, false))
        assertEquals(ToolkitBackPolicy.Action.SYSTEM,
            ToolkitBackPolicy.resolve(ToolkitPage.WARP, SettingsSection.HOME, false))
        assertEquals(ToolkitPage.WARP, ToolkitBackPolicy.lastTool(ToolkitPage.PROTON, ToolkitPage.WARP))
    }
}
