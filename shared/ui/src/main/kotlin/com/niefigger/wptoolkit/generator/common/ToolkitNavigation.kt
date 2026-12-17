package com.niefigger.wptoolkit.generator.common

import com.niefigger.wptoolkit.generator.warp.awgText
import com.niefigger.wptoolkit.generator.warp.awgModeLabel
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.niefigger.wptoolkit.generator.warp.WarpViewModel
import com.niefigger.wptoolkit.generator.proton.ProtonScreenState
import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class ToolkitPage(val title: String) {
    WARP("WARP Generator"), PROTON("Proton Converter"), LOGS("Logs"), SETTINGS("Settings"), ABOUT("About")
}

/** Same destinations on mobile and desktop; layout is owned by platform shell. */
@Composable
internal fun ToolkitNavigation(page: ToolkitPage, navigate: (ToolkitPage) -> Unit,
                               warpBusy: Boolean, protonBusy: Boolean) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Security, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("WP Toolkit", style = MaterialTheme.typography.titleLarge)
                Text("Network utilities", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("Tools", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.labelMedium)
        ToolkitPage.entries.forEach { target ->
            if (target == ToolkitPage.SETTINGS) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Application", Modifier.padding(start = 16.dp), style = MaterialTheme.typography.labelMedium)
            }
            NavigationDrawerItem(label = { Text(target.title) }, selected = target == page,
                onClick = { navigate(target) },
                icon = { Icon(when (target) {
                    ToolkitPage.WARP -> Icons.Filled.Cloud
                    ToolkitPage.PROTON -> Icons.Filled.Security
                    ToolkitPage.LOGS -> Icons.Filled.List
                    ToolkitPage.SETTINGS -> Icons.Filled.Settings
                    ToolkitPage.ABOUT -> Icons.Filled.Info
                }, null) },
                badge = {
                    if ((target == ToolkitPage.WARP && warpBusy) || (target == ToolkitPage.PROTON && protonBusy))
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                })
        }
    }
}

@Composable
internal fun ToolkitTopBar(page: ToolkitPage, onMenu: () -> Unit,
                           section: SettingsSection = SettingsSection.HOME, onSettingsBack: () -> Unit = {}) {
    val nested = page == ToolkitPage.SETTINGS && section != SettingsSection.HOME
    Surface(tonalElevation = 2.dp) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (nested) IconButton(onClick = onSettingsBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to settings")
            } else IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Navigation menu") }
            Text(if (nested) section.title else page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        }
    }
}

internal enum class SettingsSection(val title: String) {
    HOME("Settings"), APPEARANCE("Appearance"), WARP("WARP Generator"), PROTON("Proton Converter"),
    NETWORK("Network"), DIAGNOSTICS("Diagnostics")
}

@Composable
internal fun ToolkitSettings(preferences: ToolkitPreferences, change: (ToolkitPreferences) -> Unit,
                             warp: WarpViewModel, proton: ProtonScreenState,
                             section: SettingsSection, onSectionChange: (SettingsSection) -> Unit,
                             openDpi: () -> Unit) {
    val warpState by warp.state.collectAsState()
    val warpEditable = !warpState.busy && !warpState.resetRequested
    val protonEditable = !proton.busy && !proton.resetRequested
    val scroll = key(section) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (section) {
            SettingsSection.HOME -> {
                listOf(
                    Triple(SettingsSection.APPEARANCE, "Application theme", Icons.Filled.Settings),
                    Triple(SettingsSection.WARP, "Account and registration", Icons.Filled.Cloud),
                    Triple(SettingsSection.PROTON, awgText("Connectivity and AWG selection", "Подключение и подбор AWG"), Icons.Filled.Security),
                    Triple(SettingsSection.NETWORK, "ByeDPI settings", Icons.Filled.Dns),
                    Triple(SettingsSection.DIAGNOSTICS, "Log display preferences", Icons.Filled.List)
                ).forEach { (target, subtitle, icon) ->
                    GeneratorTile(target.title, subtitle, icon, true) { onSectionChange(target) }
                }
            }
            SettingsSection.APPEARANCE -> GeneratorCard("Theme") {
                GeneratorChoice("Application theme", ToolkitPreferences.Theme.entries, preferences.theme, true,
                    { change(preferences.copy(theme = it)) }) { when (it) {
                        ToolkitPreferences.Theme.SYSTEM -> "System default"
                        ToolkitPreferences.Theme.LIGHT -> "Light"
                        ToolkitPreferences.Theme.DARK -> "Dark"
                    } }
            }
            SettingsSection.WARP -> {
                GeneratorCard("Registration") {
                    fun label(value: ToolkitPreferences.Registration) = when (value) {
                        ToolkitPreferences.Registration.AUTO -> "Automatic"
                        ToolkitPreferences.Registration.DIRECT -> "Direct / TLS"
                        ToolkitPreferences.Registration.LOCAL_PROXY -> "Local proxy"
                        ToolkitPreferences.Registration.BYEDPI -> "ByeDPI (automatic)"
                    }
                    val wgOptions = ToolkitPreferences.Registration.entries
                    val masqueOptions = wgOptions.filter { it != ToolkitPreferences.Registration.BYEDPI }
                    GeneratorChoice("WireGuard / AWG API connection", wgOptions, preferences.wireGuardRegistration,
                        warpEditable, { change(preferences.copy(wireGuardRegistration = it)) }) { label(it) }
                    GeneratorChoice("MASQUE API connection", masqueOptions, preferences.masqueRegistration,
                        warpEditable, { change(preferences.copy(masqueRegistration = it)) }) { label(it) }
                    Text("Applied to the next registration. Existing accounts and exports are unchanged.",
                        style = MaterialTheme.typography.bodySmall)
                }
                GeneratorCard("Account") {
                    Text(if (warpState.protocol == WarpViewModel.Protocol.MASQUE) "MASQUE account" else "WireGuard / AWG account",
                        style = MaterialTheme.typography.labelMedium)
                    GeneratorToggle("Remember WARP account", warpState.rememberAccount,
                        warpEditable && warp.canRememberAccount, warp::rememberAccount)
                    Text("Controls the protocol currently selected in WARP Generator. Encrypted account saved on Generate; turning off deletes the saved copy.",
                        style = MaterialTheme.typography.bodySmall)
                    warpState.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
            SettingsSection.PROTON -> {
                GeneratorCard("Connectivity") {
                    GeneratorToggle(awgText("Verify WARP and Proton connectivity", "Проверять подключение WARP и Proton"), preferences.verifyChain,
                        protonEditable && proton.canVerifyChain, { change(preferences.copy(verifyChain = it)) })
                    if (!proton.canVerifyChain) Text("Native probe unavailable in this build.", style = MaterialTheme.typography.bodySmall)
                    else if (!preferences.verifyChain) Text("Exports will not be connectivity verified.", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    GeneratorToggle("Register WARP using local proxy", preferences.localProxy, protonEditable,
                        { change(preferences.copy(localProxy = it)) })
                }
                GeneratorCard(awgText("AWG selection", "Подбор AWG")) {
                    val enabled = protonEditable && proton.canVerifyChain && proton.canUseAwg && preferences.verifyChain
                    GeneratorToggle(awgText("Automatically select WARP AWG preset", "Автоматический подбор WARP AWG"), preferences.autoAwg, enabled,
                        { change(preferences.copy(autoAwg = it)) })
                    GeneratorChoice(awgText("Selection mode", "Режим подбора"), ProtonAwgSelection.Mode.entries, preferences.awgMode,
                        enabled && preferences.autoAwg, { change(preferences.copy(awgMode = it)) }, display = ::awgModeLabel)
                    GeneratorToggle(awgText("Try last verified preset first", "Сначала повторно проверять последний успешный профиль"), preferences.reuseAwg, enabled && preferences.autoAwg,
                        { change(preferences.copy(reuseAwg = it)) })
                    Text(awgText("Preferences survive restart. The verified candidate itself is session-only.", "Настройки сохраняются. Проверенные профили хранятся только в текущем сеансе."), style = MaterialTheme.typography.bodySmall)
                }
            }
            SettingsSection.NETWORK -> GeneratorCard("Network tools") {
                OutlinedButton(onClick = openDpi, enabled = warpEditable && protonEditable,
                    modifier = Modifier.fillMaxWidth()) { Text("ByeDPI settings") }
            }
            SettingsSection.DIAGNOSTICS -> GeneratorCard("Diagnostics") {
                GeneratorToggle("Automatically follow new events", preferences.followLogs, true,
                    { change(preferences.copy(followLogs = it)) })
                Text("Up to 200 events per tool in memory. Export explicitly to keep a copy.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun ToolkitAbout(version: String) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(Icons.Filled.Security, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("WP Toolkit", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text("Version $version", style = MaterialTheme.typography.bodyMedium)
    }
}
