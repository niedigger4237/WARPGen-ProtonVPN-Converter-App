package com.niefigger.wptoolkit.desktop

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
import com.niefigger.wptoolkit.generator.warp.WindowsDpiSettingsDialog
import java.nio.file.Path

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
        val dpiSettings = remember { WindowsDpiSettings(PortableSettings.dataDirectory(System.getProperty("jpackage.app-path"), Path.of(System.getProperty("user.dir"))), ::asset) }
        val dpi = remember(dpiSettings) { WindowsDpiTransport(dpiSettings) }
        val model = remember(scope, dpi) { WarpViewModel(::asset, scope, dpi::register, accountStore = WindowsWarpAccountStore(), masqueStore = WindowsMasqueAccountStore()) }
        val warpState by model.state.collectAsState()
        DisposableEffect(model) {
            onDispose { model.dispose() }
        }
        val presets by remember { lazy { ProtonPresets(::asset) } }
        val proton by remember { lazy {
            ProtonScreenState(presets.defaults(),
                awgSession = com.niefigger.wptoolkit.generator.proton.ProtonAwgPreparation.Session(::asset),
                chainProbe = WindowsNativeProbe.locate()?.let { runner -> runner::probe })
        } }
        val stateHolder = rememberSaveableStateHolder()
        var tab by remember { mutableStateOf(0) }
        var message by remember { mutableStateOf("") }
        val dark = isSystemInDarkTheme()
        val files = remember(window, scope) { DesktopFiles(window, scope, proton, { message = it }) }
        val colors = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // A short window cannot reliably fit both navigation and edit actions.
                    val compact = maxWidth < 720.dp || maxHeight < 480.dp
                    Column(Modifier.fillMaxSize()) {
                        if (compact) {
                            TabRow(selectedTabIndex = tab) {
                                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("WARP Generator") })
                                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("ProtonVPN Converter") })
                            }
                        }
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            if (!compact) {
                                Column(Modifier.width(230.dp).fillMaxHeight().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    NavigationDrawerItem(label = { Text("WARP Generator") }, selected = tab == 0, onClick = { tab = 0 })
                                    NavigationDrawerItem(label = { Text("ProtonVPN Converter") }, selected = tab == 1, onClick = { tab = 1 })
                                    if (tab == 0 && warpState.canShowEditActions) {
                                        Spacer(Modifier.weight(1f))
                                        HorizontalDivider()
                                        Text("Configuration", style = MaterialTheme.typography.labelLarge,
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
                                                Text("Cancel")
                                            }
                                        } else {
                                            Button(onClick = model::generate, modifier = Modifier.fillMaxWidth()) {
                                                Text("Apply configuration")
                                            }
                                        }
                                        OutlinedButton(onClick = model::requestResetAccount, enabled = !warpState.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                            Text("Reset account")
                                        }
                                    } else if (tab == 1 && proton.isEditing) {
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
                                if (message.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(message, Modifier.weight(1f))
                                    TextButton(onClick = { message = "" }) { Text("Dismiss") }
                                }
                                // Keep the screen at the same composition location when
                                // resizing; only navigation changes at the breakpoint.
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                    Box(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
                                        stateHolder.SaveableStateProvider(tab) {
                                            if (tab == 0) WarpScreen(model, files::copy, { files.save(listOf(it.fileName to it.text)) }, files::copy, dpiSettings = { dismiss -> WindowsDpiSettingsDialog(dpiSettings, dismiss) }, externalEditActions = !compact)
                                            else ProtonScreen(presets, proton, { files.pick() }, files::copy,
                                                { outputs -> files.save(outputs.map { it.fileName to it.text }) }, files::copy,
                                                externalEditActions = !compact, onPickCatalog = { files.pick(true) })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
