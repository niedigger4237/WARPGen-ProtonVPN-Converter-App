package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.warp.awgText
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import javax.imageio.ImageIO
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.niefigger.wptoolkit.generator.proton.ProtonScreenState
import com.niefigger.wptoolkit.generator.proton.ProtonPresets
import com.niefigger.wptoolkit.generator.proton.ProtonScreen
import com.niefigger.wptoolkit.generator.proton.ProtonEditActions
import com.niefigger.wptoolkit.generator.warp.WarpScreen
import com.niefigger.wptoolkit.generator.warp.WarpViewModel
import com.niefigger.wptoolkit.generator.warp.WindowsDpiSettings
import com.niefigger.wptoolkit.generator.warp.WindowsDpiTransport
import com.niefigger.wptoolkit.generator.warp.WindowsWarpAccountStore
import com.niefigger.wptoolkit.generator.warp.WindowsMasqueAccountStore
import com.niefigger.wptoolkit.generator.warp.windowsMasqueCache
import com.niefigger.wptoolkit.generator.warp.WindowsDpiSettingsDialog
import java.nio.file.Path
import kotlinx.coroutines.launch
import com.niefigger.wptoolkit.generator.common.ToolkitPreferences
import com.niefigger.wptoolkit.generator.common.ToolkitPage
import com.niefigger.wptoolkit.generator.common.SettingsSection
import com.niefigger.wptoolkit.generator.common.ToolkitNavigation
import com.niefigger.wptoolkit.generator.common.GeneratorLog
import com.niefigger.wptoolkit.generator.common.ToolkitLogs
import com.niefigger.wptoolkit.generator.common.ToolkitTopBar
import com.niefigger.wptoolkit.generator.common.ToolkitSettings
import com.niefigger.wptoolkit.generator.common.ToolkitAbout

private object Assets
private fun asset(name: String): String =
    requireNotNull(Assets::class.java.classLoader.getResourceAsStream(name)) { "Missing resource: $name" }
        .bufferedReader(Charsets.UTF_8).use { it.readText() }

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--package-self-test"))) {
        kotlin.system.exitProcess(PackageSelfTest.run(::asset))
    }
    launchApplication()
}

private fun launchApplication() = application {
    val icon = remember {
        requireNotNull(Assets::class.java.getResourceAsStream("/icon.png")) { "Missing window icon" }.use {
            BitmapPainter(ImageIO.read(it).toComposeImageBitmap())
        }
    }
    Window(onCloseRequest = ::exitApplication, title = "WP Toolkit",
        icon = icon,
        state = rememberWindowState(width = 1000.dp, height = 760.dp)) {
        val scope = rememberCoroutineScope()
        val dataDirectory = remember { PortableSettings.dataDirectory(System.getProperty("jpackage.app-path"), Path.of(System.getProperty("user.dir"))) }
        val preferenceStore = remember { DesktopToolkitPreferences(dataDirectory) }
        var preferences by remember { mutableStateOf(preferenceStore.read()) }
        val dpiSettings = remember { WindowsDpiSettings(dataDirectory, ::asset) }
        val dpi = remember(dpiSettings) { WindowsDpiTransport(dpiSettings) }
        val nativeProbe = remember { WindowsNativeProbe.locate()?.let { runner -> runner::probe } }
        val model = remember(scope, dpi) { WarpViewModel(::asset, scope, dpi::register, accountStore = WindowsWarpAccountStore(),
            masqueStore = WindowsMasqueAccountStore(), probe = nativeProbe, network = ::windowsPhysicalNetwork,
            strategyCache = windowsMasqueCache(), strategyNetwork = ::windowsMasqueNetwork, initialPreferences = preferences) }
        val warpState by model.state.collectAsState()
        DisposableEffect(model) {
            onDispose { model.dispose() }
        }
        val presets by remember { lazy { ProtonPresets(::asset) } }
        val proton by remember { lazy {
            ProtonScreenState(presets.defaults(),
                awgSession = com.niefigger.wptoolkit.generator.proton.ProtonAwgPreparation.Session(::asset),
                chainProbe = nativeProbe, network = ::windowsPhysicalNetwork, initialPreferences = preferences)
        } }
        val stateHolder = rememberSaveableStateHolder()
        var page by remember { mutableStateOf(ToolkitPage.WARP) }
        var section by remember { mutableStateOf(SettingsSection.HOME) }
        var expanded by remember { mutableStateOf(true) }
        var dpiOpen by remember { mutableStateOf(false) }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val warpLogs by model.logs.collectAsState()
        DisposableEffect(proton) { onDispose { proton.cancelWork() } }
        var message by remember { mutableStateOf("") }
        fun changePreferences(next: ToolkitPreferences) {
            val updated = next.normalized()
            val warpChanged = updated.wireGuardRegistration != preferences.wireGuardRegistration ||
                updated.masqueRegistration != preferences.masqueRegistration
            val protonChanged = updated.copy(theme = preferences.theme, followLogs = preferences.followLogs,
                wireGuardRegistration = preferences.wireGuardRegistration, masqueRegistration = preferences.masqueRegistration) != preferences
            if ((warpChanged && (model.state.value.busy || model.state.value.resetRequested)) ||
                (protonChanged && (proton.busy || proton.resetRequested))) return
            if (!preferenceStore.save(updated)) { message = "Cannot save settings"; return }
            preferences = updated
            if (warpChanged) model.applyRegistrationDefaults(updated)
            if (protonChanged) proton.applyPreferences(updated)
        }
        val systemDark = isSystemInDarkTheme()
        val dark = when (preferences.theme) {
            ToolkitPreferences.Theme.SYSTEM -> systemDark
            ToolkitPreferences.Theme.LIGHT -> false
            ToolkitPreferences.Theme.DARK -> true
        }
        val version = remember { runCatching { asset("wptoolkit-version.txt").trim() }.getOrDefault("Unknown") }
        val files = remember(window, scope) { DesktopFiles(window, scope, proton, { message = it }) }
        val colors = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val compact = maxWidth < 720.dp || maxHeight < 480.dp
                    val sidebar = !compact && expanded
                    fun navigate(target: ToolkitPage) {
                        section = SettingsSection.HOME
                        page = target
                        scope.launch { drawer.close() }
                    }
                    ModalNavigationDrawer(
                        drawerState = drawer, gesturesEnabled = compact,
                        drawerContent = {
                            ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
                                ToolkitNavigation(page, ::navigate, warpState.busy, proton.busy)
                            }
                        }
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            if (sidebar) {
                                Column(Modifier.width(244.dp).fillMaxHeight().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ToolkitNavigation(page, ::navigate, warpState.busy, proton.busy)
                                    if (page == ToolkitPage.WARP && warpState.canShowEditActions) {
                                        Spacer(Modifier.weight(1f))
                                        HorizontalDivider()
                                        Text(awgText("Configuration", "Конфигурация"), style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 8.dp))
                                        warpState.error?.let {
                                            Text(it, color = MaterialTheme.colorScheme.error,
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.fillMaxWidth().heightIn(max = 96.dp)
                                                    .verticalScroll(rememberScrollState()))
                                        }
                                        if (warpState.busy) {
                                            LinearProgressIndicator(Modifier.fillMaxWidth())
                                            OutlinedButton(onClick = model::cancel, modifier = Modifier.fillMaxWidth()) {
                                                Text(awgText("Cancel", "Отмена"))
                                            }
                                        } else {
                                            Button(onClick = model::generate, modifier = Modifier.fillMaxWidth()) {
                                                Text(awgText("Apply configuration", "Применить"))
                                            }
                                        }
                                        OutlinedButton(onClick = model::requestResetAccount, enabled = !warpState.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                            Text(awgText("Reset account", "Сбросить аккаунт"))
                                        }
                                    } else if (page == ToolkitPage.PROTON && proton.isEditing) {
                                        Spacer(Modifier.weight(1f))
                                        HorizontalDivider()
                                        Text("Configuration", style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 8.dp))
                                        ProtonEditActions(proton, horizontal = false, scope = scope)
                                    }
                                }
                                VerticalDivider()
                            }
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                ToolkitTopBar(page, {
                                    if (compact) scope.launch { drawer.open() } else expanded = !expanded
                                }, section = section, onSettingsBack = { section = SettingsSection.HOME })
                                if (message.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(message, Modifier.weight(1f))
                                    TextButton(onClick = { message = "" }) { Text("Dismiss") }
                                }
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                    Box(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
                                        stateHolder.SaveableStateProvider(page.name) {
                                            when (page) {
                                                ToolkitPage.WARP -> WarpScreen(model, files::copy,
                                                    { files.save(listOf(it.fileName to it.text)) }, files::copy,
                                                    externalEditActions = sidebar, onOpenLogs = { navigate(ToolkitPage.LOGS) })
                                                ToolkitPage.PROTON -> ProtonScreen(presets, proton, { files.pick() }, files::copy,
                                                    { outputs -> files.save(outputs.map { it.fileName to it.text }) }, files::copy,
                                                    externalEditActions = sidebar, onPickCatalog = { files.pick(true) },
                                                    scope = scope, onOpenLogs = { navigate(ToolkitPage.LOGS) })
                                                ToolkitPage.LOGS -> ToolkitLogs(warpLogs, proton.diagnosticLines, warpState.busy, proton.busy,
                                                    onCopy = files::copy, onSave = { files.save(listOf("wptoolkit-diagnostics.txt" to it)) },
                                                    onClear = { model.clearLogs(); proton.clearDiagnostics() }, follow = preferences.followLogs,
                                                build = remember { GeneratorLog.Build(version, runCatching { asset("wptoolkit-git.txt").trim() }.getOrDefault("unknown")) })
                                                ToolkitPage.SETTINGS -> ToolkitSettings(preferences, ::changePreferences, model, proton,
                                                    section, { section = it }) { dpiOpen = true }
                                                ToolkitPage.ABOUT -> ToolkitAbout(version)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (dpiOpen) WindowsDpiSettingsDialog(dpiSettings) { dpiOpen = false }
                }
            }
        }
    }
}
