package com.niefigger.wptoolkit.generator.warp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun WindowsDpiSettingsDialog(store: WindowsDpiSettings, dismiss: () -> Unit) {
    val imported = remember(store) { store.imported }
    val settingsState = remember(store) { mutableStateOf(store.settings()) }
    var settings by settingsState
    var tlsMode by remember(store) { mutableStateOf(store.tlsMode()) }
    var httpMode by remember(store) { mutableStateOf(store.httpMode()) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var timeout by remember { mutableStateOf(settings.timeout.toString()) }
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<DpiStrategyCatalog.Custom?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var forgetOnSave by remember { mutableStateOf(false) }
    val seconds = timeout.toIntOrNull()?.takeIf { it in 1..120 }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("ByeDPI settings") },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("General", style = MaterialTheme.typography.titleMedium)
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("Bundled strategies are adapted for Windows by removing unsupported Linux-only flags (md5sig, drop-sack, wait-send). Custom strategies must be Windows-compatible. The {sni} placeholder in Fake SNI resolves to google.com; explicit fake hostnames are preserved.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    timeout, { timeout = it }, label = { Text("Probe timeout (seconds)") },
                    singleLine = true, isError = seconds == null,
                    supportingText = { Text("1–120 seconds. Default: 6.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Integrated ciadpi DLL · compatible catalog and custom strategies", style = MaterialTheme.typography.bodySmall)
                Text("TLS provider", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    DpiRadioOption("Conscrypt (BoringSSL)", tlsMode == WindowsDpiTls.Mode.CONSCRYPT) { tlsMode = WindowsDpiTls.Mode.CONSCRYPT }
                    DpiRadioOption("Java JSSE", tlsMode == WindowsDpiTls.Mode.JSSE) { tlsMode = WindowsDpiTls.Mode.JSSE }
                }
                Text("Conscrypt is preferred. If initialization fails, Java JSSE is used. TLS certificate and hostname verification remain enabled.", style = MaterialTheme.typography.bodySmall)
                Text("HTTP protocol", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    DpiRadioOption("HTTP/1.1", httpMode == WindowsDpiTls.HttpMode.HTTP_1_1) { httpMode = WindowsDpiTls.HttpMode.HTTP_1_1 }
                    DpiRadioOption("HTTP/2 preferred (auto)", httpMode == WindowsDpiTls.HttpMode.HTTP_2_AUTO) { httpMode = WindowsDpiTls.HttpMode.HTTP_2_AUTO }
                }
                StrategyToggle("Remember successful strategy", settings.rememberSuccessful) {
                    settings = settings.copy(rememberSuccessful = it)
                }
                Text("Each candidate must pass two complete GET probes. Strategies with a failed registration are moved to the end for 30 minutes. A new registration requires a manual Generate action.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { forgetOnSave = true }, enabled = !forgetOnSave) {
                    Text(if (forgetOnSave) "History will be cleared on save" else "Clear strategy history on save")
                }
                DpiStrategyEditor(settingsState, imported, search, { search = it }, { editing = it })
                TextButton(onClick = { confirmReset = true }) { Text("Reset to defaults") }
            }
        },
        confirmButton = {
            TextButton(enabled = seconds != null, onClick = {
                try {
                    store.save(settings.copy(timeout = requireNotNull(seconds)), forgetOnSave, tlsMode, httpMode)
                    dismiss()
                } catch (e: Exception) { saveError = e.message ?: "Unable to save settings" }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } }
    )
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset ByeDPI settings?") },
            text = { Text("This removes custom strategies and restores all defaults when you save.") },
            confirmButton = {
                TextButton(onClick = {
                    settings = DpiStrategyCatalog.Settings()
                    tlsMode = WindowsDpiTls.Mode.CONSCRYPT
                    httpMode = WindowsDpiTls.HttpMode.HTTP_1_1
                    timeout = settings.timeout.toString()
                    forgetOnSave = true
                    search = ""
                    editing = null
                    saveError = null
                    confirmReset = false
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }
    editing?.let { item ->
        key(item.id) {
            CustomStrategyDialog(item, { editing = null }, WindowsCiadpiDll::validate) { updated ->
                val existing = settings.custom.any { it.id == updated.id }
                settings = settings.copy(custom = if (existing) {
                    settings.custom.map { if (it.id == updated.id) updated else it }
                } else settings.custom + updated)
                editing = null
            }
        }
    }
}

@Composable
private fun DpiRadioOption(label: String, selected: Boolean, select: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = select),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label, Modifier.weight(1f))
    }
}
