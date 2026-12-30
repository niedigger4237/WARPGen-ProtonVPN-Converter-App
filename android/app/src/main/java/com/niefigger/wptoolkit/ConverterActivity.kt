package com.niefigger.wptoolkit

import com.niefigger.wptoolkit.generator.warp.awgText
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.niefigger.wptoolkit.generator.common.ToolkitPreferences
import com.niefigger.wptoolkit.generator.common.ToolkitPage
import com.niefigger.wptoolkit.generator.common.SettingsSection
import com.niefigger.wptoolkit.generator.common.ToolkitBackPolicy
import com.niefigger.wptoolkit.generator.common.ToolkitNavigation
import com.niefigger.wptoolkit.generator.common.GeneratorLog
import com.niefigger.wptoolkit.generator.common.ToolkitLogs
import com.niefigger.wptoolkit.generator.common.ToolkitTopBar
import com.niefigger.wptoolkit.generator.common.ToolkitSettings
import com.niefigger.wptoolkit.generator.common.ToolkitAbout
import com.niefigger.wptoolkit.generator.proton.ProtonImport
import com.niefigger.wptoolkit.generator.proton.ProtonParser
import com.niefigger.wptoolkit.generator.proton.ProtonPresets
import com.niefigger.wptoolkit.generator.proton.ProtonScreen
import com.niefigger.wptoolkit.generator.proton.ProtonEditActions
import com.niefigger.wptoolkit.generator.proton.ProtonScreenState
import com.niefigger.wptoolkit.generator.warp.WarpScreen
import com.niefigger.wptoolkit.generator.warp.WarpViewModel
import com.niefigger.wptoolkit.generator.warp.AndroidWarpViewModel
import com.niefigger.wptoolkit.generator.warp.WarpDpiSettingsDialog
import com.niefigger.wptoolkit.ktx.CreateExportDocument
import com.niefigger.wptoolkit.ktx.ensureExportExtension
import com.niefigger.wptoolkit.ktx.exportMimeType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConverterActivity : ComponentActivity() {
    class FileState : ViewModel() {
        internal var proton: ProtonScreenState? = null
        internal var pending: List<Pair<String, String>> = emptyList()
        internal var importing = false
        internal var pendingImportRevision: Long? = null
        internal var saving = false

        override fun onCleared() {
            proton?.reset()
            proton = null
            pending = emptyList()
            importing = false
            pendingImportRevision = null
            saving = false
            super.onCleared()
        }
    }
    private val preferenceStore by lazy { AndroidToolkitPreferences(applicationContext) }
    private val files by lazy { ViewModelProvider(this)[FileState::class.java] }
    private val warp by lazy { ViewModelProvider(this)[AndroidWarpViewModel::class.java].model }
    private val presets by lazy { ProtonPresets { name -> applicationContext.assets.open(name).bufferedReader().use { it.readText() } } }
    private val proton by lazy {
        val app = applicationContext
        files.proton ?: ProtonScreenState(presets.defaults(), awgSession = com.niefigger.wptoolkit.generator.proton.ProtonAwgPreparation.Session(
            { name -> app.assets.open(name).bufferedReader().use { it.readText() } }
        ), chainProbe = com.niefigger.wptoolkit.generator.proton.AndroidNativeProbe.create(),
            network = { physicalNetwork(app) },
            initialPreferences = preferenceStore.read()).also { files.proton = it }
    }
    private fun notify(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun copy(text: String) {
        val clip = ClipData.newPlainText("config", text)
        // Android 13+ hides the sensitive clipboard preview. Older supported
        // versions accept the extras key without changing clipboard behavior.
        if (Build.VERSION.SDK_INT >= 24) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    }
    private fun share(text: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share configuration"))
    }
    private fun pickSources(catalogMode: Boolean = false) {
        if (files.importing || files.pendingImportRevision != null) {
            notify("Previous file operation is still finishing")
            return
        }
        val token = proton.beginImport(catalogMode) ?: return
        files.pendingImportRevision = token
        try {
            pick.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            files.pendingImportRevision = null
            proton.finishImport(token)
            notify("Unable to open file picker")
        }
    }

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val revision = files.pendingImportRevision
        files.pendingImportRevision = null
        if (revision != null && (uris.isEmpty() || !proton.isImportCurrent(revision) || files.importing)) {
            proton.finishImport(revision)
        } else if (revision != null) {
            files.importing = true
            lifecycleScope.launch {
                try {
                    if (proton.isCatalogImport(revision)) {
                        try {
                            require(uris.size == 1)
                            val records = proton.readImport(revision) {
                                withContext(Dispatchers.IO) {
                                    val text = requireNotNull(contentResolver.openInputStream(uris.single())).use { ProtonImport.readCatalog(it) }
                                    com.niefigger.wptoolkit.generator.proton.ProtonEndpointCatalog.parse(text).also { require(it.isNotEmpty()) }
                                }
                            } ?: return@launch
                            if (proton.publishCatalog(revision, records)) { notify("Catalog records: ${records.size}") }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { if (proton.isCatalogImport(revision)) { notify("Invalid Proton catalog JSON") } }
                        return@launch
                    }
                    val loaded = proton.readImport(revision) {
                        withContext(Dispatchers.IO) {
                            var remaining = ProtonImport.MAX_BATCH_BYTES
                            uris.take(ProtonImport.MAX_FILES).mapNotNull { uri ->
                                currentCoroutineContext().ensureActive()
                                try {
                                    val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                        if (it.moveToFirst()) it.getString(0) else null
                                    } ?: "proton.conf"
                                    val text = requireNotNull(contentResolver.openInputStream(uri)).use {
                                        ProtonImport.read(it, remaining)
                                    }
                                    currentCoroutineContext().ensureActive()
                                    remaining -= ProtonImport.size(text)
                                    ProtonParser.Source(name, text)
                                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                            }
                        }
                    } ?: return@launch
                    if (proton.publishImport(revision, loaded)) {
                        notify("Loaded ${loaded.size} configuration(s), skipped/failed: ${uris.size - loaded.size}")
                    }
                } finally {
                    files.importing = false
                    proton.finishImport(revision)
                }
            }
        }
    }
    private fun write(uri: Uri, name: String, text: String) {
        val destination = contentResolver.ensureExportExtension(uri, name)
        val bytes = text.toByteArray(Charsets.UTF_8)
        try {
            requireNotNull(contentResolver.openOutputStream(destination, "wt")).use { it.write(bytes) }
        } finally {
            bytes.fill(0)
        }
    }
    private val save = registerForActivityResult(CreateExportDocument()) { uri ->
        val output = files.pending.singleOrNull()
        files.pending = emptyList()
        if (uri != null && output != null) {
            files.saving = true
            lifecycleScope.launch {
                try {
                    val ok = withContext(Dispatchers.IO) { runCatching { write(uri, output.first, output.second) }.isSuccess }
                    notify(if (ok) "Configuration saved" else "Unable to save configuration")
                } finally {
                    files.saving = false
                }
            }
        }
    }
    private val folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val outputs = files.pending
        files.pending = emptyList()
        if (uri != null && outputs.isNotEmpty()) {
            files.saving = true
            lifecycleScope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                val dir = DocumentFile.fromTreeUri(this@ConverterActivity, uri)
                val existing = dir?.listFiles()?.mapNotNull { it.name?.lowercase(java.util.Locale.ROOT) }?.toMutableSet()
                    ?: return@withContext 0
                outputs.count { (name, text) ->
                    if (name.lowercase(java.util.Locale.ROOT) in existing) return@count false
                    runCatching {
                        val file = requireNotNull(dir.createFile(exportMimeType(name), name))
                        try {
                            write(file.uri, name, text)
                            existing += name.lowercase(java.util.Locale.ROOT)
                        } catch (e: Exception) { runCatching { file.delete() }; throw e }
                    }.isSuccess
                }
            }
                    notify("Saved $count of ${outputs.size} configuration(s); existing files skipped")
                } finally {
                    files.saving = false
                }
            }
        }
    }
    private fun saveOutputs(outputs: List<Pair<String, String>>) {
        if (outputs.isEmpty() || files.saving || files.pending.isNotEmpty()) return
        files.pending = outputs
        try {
            if (outputs.size == 1) save.launch(outputs.first().first) else folder.launch(null)
        } catch (_: Exception) {
            files.pending = emptyList()
            notify("Unable to open save dialog")
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The root surface paints behind system bars; existing inset padding
        // keeps controls clear of the status/navigation bars and keyboard.
        enableEdgeToEdge()
        setContent {
            var tab by rememberSaveable { mutableStateOf(0) }
            val page = ToolkitPage.entries.getOrElse(tab) { ToolkitPage.WARP }
            var sectionName by rememberSaveable { mutableStateOf(SettingsSection.HOME.name) }
            val section = SettingsSection.entries.firstOrNull { it.name == sectionName } ?: SettingsSection.HOME
            var lastToolName by rememberSaveable { mutableStateOf(ToolkitPage.WARP.name) }
            val lastTool = if (lastToolName == ToolkitPage.PROTON.name) ToolkitPage.PROTON else ToolkitPage.WARP
            val drawer = rememberDrawerState(DrawerValue.Closed)
            val navigationScope = rememberCoroutineScope()
            val protonScope = files.viewModelScope
            val warpState by warp.state.collectAsState()
            val warpLogs by warp.logs.collectAsState()
            val stateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            var dpiOpen by remember { mutableStateOf(false) }
            fun navigate(target: ToolkitPage) {
                lastToolName = ToolkitBackPolicy.lastTool(lastTool, target).name
                sectionName = SettingsSection.HOME.name
                tab = target.ordinal
                navigationScope.launch { drawer.close() }
            }
            val drawerOpen = drawer.currentValue == DrawerValue.Open || drawer.targetValue == DrawerValue.Open
            val backAction = ToolkitBackPolicy.resolve(page, section, drawerOpen)
            // The system dispatches both edge gestures and three-button Back here.
            // Native dialogs, popup menus and the IME retain their own Back handling.
            BackHandler(enabled = !dpiOpen && backAction != ToolkitBackPolicy.Action.SYSTEM) {
                when (backAction) {
                    ToolkitBackPolicy.Action.CLOSE_DRAWER -> navigationScope.launch { drawer.close() }
                    ToolkitBackPolicy.Action.SETTINGS_HOME -> sectionName = SettingsSection.HOME.name
                    ToolkitBackPolicy.Action.RETURN_TO_TOOL -> navigate(lastTool)
                    ToolkitBackPolicy.Action.RETURN_TO_WARP -> navigate(ToolkitPage.WARP)
                    ToolkitBackPolicy.Action.SYSTEM -> Unit
                }
            }
            var preferences by remember { mutableStateOf(preferenceStore.read()) }
            fun changePreferences(next: ToolkitPreferences) {
                val updated = next.normalized()
                val warpChanged = updated.wireGuardRegistration != preferences.wireGuardRegistration ||
                    updated.masqueRegistration != preferences.masqueRegistration
                val protonChanged = updated.copy(theme = preferences.theme, followLogs = preferences.followLogs,
                    wireGuardRegistration = preferences.wireGuardRegistration, masqueRegistration = preferences.masqueRegistration) != preferences
                if ((warpChanged && (warp.state.value.busy || warp.state.value.resetRequested)) ||
                    (protonChanged && (proton.busy || proton.resetRequested))) return
                if (!preferenceStore.save(updated)) { notify("Cannot save settings"); return }
                preferences = updated
                if (warpChanged) warp.applyRegistrationDefaults(updated)
                if (protonChanged) proton.applyPreferences(updated)
            }
            val systemDark = isSystemInDarkTheme()
            val dark = when (preferences.theme) {
                ToolkitPreferences.Theme.SYSTEM -> systemDark
                ToolkitPreferences.Theme.LIGHT -> false
                ToolkitPreferences.Theme.DARK -> true
            }
            val version = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "Unknown" }
            val context = LocalContext.current
            val configuration = LocalConfiguration.current
            val colors = remember(context, dark, configuration) {
                if (Build.VERSION.SDK_INT >= 31) {
                    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                } else if (dark) darkColorScheme() else lightColorScheme()
            }
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    ModalNavigationDrawer(
                        drawerState = drawer,
                        // Reserve closed-drawer edge swipes for Android system Back.
                        gesturesEnabled = drawerOpen,
                        drawerContent = {
                            ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
                                ToolkitNavigation(page, ::navigate, warpState.busy, proton.busy)
                            }
                        }
                    ) {
                        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                            ToolkitTopBar(page, { navigationScope.launch { drawer.open() } },
                                section = section, onSettingsBack = { sectionName = SettingsSection.HOME.name })
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                Box(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
                                    stateHolder.SaveableStateProvider(page.name) {
                                        when (page) {
                                            ToolkitPage.WARP -> Column(Modifier.fillMaxSize()) {
                                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                                    WarpScreen(warp, ::copy, { saveOutputs(listOf(it.fileName to it.text)) }, ::share,
                                                        externalEditActions = true, onOpenLogs = { navigate(ToolkitPage.LOGS) })
                                                }
                                                if (!keyboardVisible && warpState.canShowEditActions) WarpEditActionBar(warp, warpState)
                                            }
                                            ToolkitPage.PROTON -> Column(Modifier.fillMaxSize()) {
                                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                                    ProtonScreen(presets, proton,
                                                        onPick = { pickSources() }, onPickCatalog = { pickSources(true) }, onCopy = ::copy,
                                                        onSave = { outputs -> saveOutputs(outputs.map { it.fileName to it.text }) },
                                                        onImport = ::share, externalEditActions = true,
                                                        scope = protonScope, onOpenLogs = { navigate(ToolkitPage.LOGS) })
                                                }
                                                if (!keyboardVisible && proton.isEditing) {
                                                    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
                                                        Column {
                                                            HorizontalDivider()
                                                            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                                                ProtonEditActions(proton, horizontal = true, scope = protonScope)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            ToolkitPage.LOGS -> ToolkitLogs(warpLogs, proton.diagnosticLines, warpState.busy, proton.busy,
                                                onCopy = ::copy, onSave = { saveOutputs(listOf("wptoolkit-diagnostics.txt" to it)) },
                                                onClear = { warp.clearLogs(); proton.clearDiagnostics() }, follow = preferences.followLogs,
                                                build = remember { GeneratorLog.Build(BuildConfig.VERSION_NAME, BuildConfig.GIT_SHA, BuildConfig.VERSION_CODE, android.os.Build.VERSION.SDK_INT) })
                                            ToolkitPage.SETTINGS -> ToolkitSettings(preferences, ::changePreferences, warp, proton,
                                                section, { sectionName = it.name }) { dpiOpen = true }
                                            ToolkitPage.ABOUT -> ToolkitAbout(version)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (dpiOpen) WarpDpiSettingsDialog { dpiOpen = false }
                }
            }
        }
    }
}

/** Android-only actions for an existing WARP account, outside the editor scroll. */
@Composable
private fun WarpEditActionBar(model: WarpViewModel, state: WarpViewModel.State) {
    val focusManager = LocalFocusManager.current
    Surface(Modifier.fillMaxWidth(), tonalElevation = 3.dp) {
        Column {
            HorizontalDivider()
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .heightIn(max = 80.dp).verticalScroll(rememberScrollState()))
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedIconButton(
                    onClick = {
                        focusManager.clearFocus()
                        model.requestResetAccount()
                    },
                    enabled = !state.busy,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = awgText("Reset account", "Сбросить аккаунт"),
                        tint = if (state.busy) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        else MaterialTheme.colorScheme.error)
                }
                if (state.busy) {
                    OutlinedButton(onClick = model::cancel,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(awgText("Cancel", "Отмена"))
                    }
                } else {
                    Button(onClick = {
                        focusManager.clearFocus()
                        model.generate()
                    }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(awgText("Apply configuration", "Применить"))
                    }
                }
            }
        }
    }
}
