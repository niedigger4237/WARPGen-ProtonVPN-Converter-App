package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.warp.MasqueExporter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.niefigger.wptoolkit.generator.common.ConfigurationPreview
import com.niefigger.wptoolkit.generator.common.GeneratorActions
import com.niefigger.wptoolkit.generator.common.PaddingHeaderEditor
import com.niefigger.wptoolkit.generator.common.NetworkEditor
import com.niefigger.wptoolkit.generator.common.GeneratorNumberField
import com.niefigger.wptoolkit.generator.common.AwgAdvancedEditor
import com.niefigger.wptoolkit.generator.common.WireSockMaskingEditor
import com.niefigger.wptoolkit.generator.common.SignatureEditor
import com.niefigger.wptoolkit.generator.common.JunkPacketEditor
import com.niefigger.wptoolkit.generator.common.GeneratorCard
import com.niefigger.wptoolkit.generator.common.GeneratorChoice
import com.niefigger.wptoolkit.generator.common.GeneratorExpandable
import com.niefigger.wptoolkit.generator.common.GeneratorHeader
import com.niefigger.wptoolkit.generator.common.GeneratorSectionTile
import com.niefigger.wptoolkit.generator.common.GeneratorToggle
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter as Conf

@Composable
internal fun ProtonScreen(
    presets: ProtonPresets,
    state: ProtonScreenState,
    onPick: () -> Unit,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    externalEditActions: Boolean = false,
    onPickCatalog: () -> Unit = {}
) {
    var diagnostics by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf(false) }
    var domainDialog by remember { mutableStateOf(false) }
    // Shared operation state drives both editor and platform action panel.
    val busy = state.busy
    val scope = rememberCoroutineScope()
    DisposableEffect(state) {
        onDispose { state.cancelOperation(); state.dismissReset() }
    }
    val s = state.options
    val sources = state.sources
    val advanced = state.advanced
    fun change(next: Conf.Options) = state.change(next)
    val batch = state.result
    val reset = state::requestReset
    if (batch != null && batch.outputs.isNotEmpty()) {
        ProtonResults(batch, s.format, state.nativeTransport != null, state.overMasque, state.probeResult, state.selectedAwg, onCopy, onSave, onImport, state::editConfiguration, reset, { diagnostics = true }, state.diagnosticLines.isNotEmpty())
    } else {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader("ProtonVPN Converter", "Convert Proton WireGuard configurations", Icons.Filled.Security)
        if (state.diagnosticLines.isNotEmpty()) OutlinedButton(onClick = { diagnostics = true }) { Text("Diagnostics") }
        GeneratorCard("Source configuration", Icons.Filled.FolderOpen) {
            GeneratorActions {
                FilledTonalButton(onClick = onPick, enabled = !busy) { Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Select files") }
                OutlinedButton(onClick = { paste = true }, enabled = !busy) { Icon(Icons.Filled.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Paste text") }
            }
            if (sources.isEmpty()) Text("No configuration files selected", style = MaterialTheme.typography.bodySmall)
            sources.forEachIndexed { index, source ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(source.name, Modifier.weight(1f))
                    TextButton(onClick = { state.updateSources(sources.filterIndexed { i, _ -> i != index }) }, enabled = !busy) { Text("Remove") }
                }
            }
        }
        GeneratorCard("Native NF Core", Icons.Filled.Dns) {
            GeneratorToggle("Native Proton export", state.nativeTransport != null, !busy) {
                state.selectNativeTransport(if (it) ProtonEndpointCatalog.Transport.UDP else null)
            }
            if (state.nativeTransport != null) {
                FilledTonalButton(onClick = onPickCatalog, enabled = !busy) {
                    Text("Select catalog JSON")
                }
                Text("Catalog records: ${state.catalog.size}", style = MaterialTheme.typography.bodySmall)
                if (state.catalog.isNotEmpty()) TextButton(onClick = state::clearCatalog, enabled = !busy) {
                    Text("Remove")
                }
                GeneratorChoice("Transport", ProtonEndpointCatalog.Transport.values().toList(),
                    state.nativeTransport ?: ProtonEndpointCatalog.Transport.UDP, !busy, state::selectNativeTransport, Icons.Filled.Dns) {
                    when (it) {
                        ProtonEndpointCatalog.Transport.UDP -> "WireGuard UDP"
                        ProtonEndpointCatalog.Transport.TCP -> "Proton TCP"
                        ProtonEndpointCatalog.Transport.STEALTH -> "Proton Stealth"
                    }
                }
                if (state.nativeTransport == ProtonEndpointCatalog.Transport.UDP) {
                    GeneratorToggle("Proton over WARP", state.overMasque, !busy, state::selectOverMasque)
                    if (state.overMasque) {
                        Text("One Proton configuration. WARP is registered on conversion and reused during this session.", style = MaterialTheme.typography.bodySmall)
                        if (state.canVerifyChain) GeneratorToggle("Verify WARP and Proton connectivity", state.verifyChain, !busy, state::selectVerifyChain)
                        else Text("Native probe unavailable in this build. Export is unverified.", style = MaterialTheme.typography.bodySmall)
                        GeneratorToggle("Register WARP using local proxy", state.masqueLocalProxy, !busy, state::changeMasqueProxy)
                        if (state.canUseAwg) GeneratorToggle("Use WARP AmneziaWG (UDP)", state.warpAwg, !busy, state::selectWarpAwg)
                        if (state.warpAwg) {
                            Text("Requires UDP and a compatible WARP endpoint.", style = MaterialTheme.typography.bodySmall)
                            if (state.verifyChain) {
                                GeneratorToggle("Automatically select WARP AWG preset", state.autoSelectAwg, !busy, state::selectAutoAwg)
                                if (state.autoSelectAwg) {
                                    GeneratorChoice("AWG selection", ProtonAwgSelection.Mode.entries, state.awgSelectionMode,
                                        !busy, state::selectAwgSelectionMode, Icons.Filled.Dns) { mode -> when (mode) {
                                            ProtonAwgSelection.Mode.ADAPTIVE -> "Adaptive (recommended)"
                                            ProtonAwgSelection.Mode.FIRST_VERIFIED -> "First verified"
                                            ProtonAwgSelection.Mode.LOWEST_LATENCY -> "Full latency comparison"
                                        } }
                                    Text(when (state.awgSelectionMode) {
                                        ProtonAwgSelection.Mode.ADAPTIVE -> "Compare QUIC presets first. Try SIP only if none passes both checks."
                                        ProtonAwgSelection.Mode.FIRST_VERIFIED -> "Stop at the first preset passing both checks."
                                        ProtonAwgSelection.Mode.LOWEST_LATENCY -> "Test every preset, even if a cached preset works."
                                    }, style = MaterialTheme.typography.bodySmall)
                                    GeneratorToggle("Try last verified preset first during this session", state.reuseAwg, !busy, state::selectReuseAwg)
                                }
                            }
                            state.awgAttempt?.let { (index, total) -> Text("Testing preset $index of up to $total") }
                        }
                        if (!state.warpAwg) GeneratorChoice("HTTP transport", MasqueExporter.Http.entries, state.masqueHttp,
                            !busy, state::changeMasqueHttp, Icons.Filled.Dns) { http -> when (http) {
                                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                                MasqueExporter.Http.AUTO -> "Auto (HTTP/3 → HTTP/2)"
                            } }
                    }
                }
                OutlinedTextField(state.nativePort, state::changeNativePort, Modifier.fillMaxWidth(),
                    enabled = !busy, singleLine = true, label = { Text(if (state.overMasque && state.catalog.isEmpty()) "Proton port (blank = original port)" else "Port (optional if catalog has one)") })
                Text(if (state.overMasque) "Catalog is optional for Proton over WARP. Without it the original WireGuard endpoint and port are used. A supplied catalog must match the profile." else "Select .conf files and a decoded catalog JSON. Choose a port if the catalog does not specify a single port. DNS is exported in a config fragment.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.nativeTransport == null) {
        GeneratorChoice("Config Format", Conf.Format.entries, s.format, !busy, { change(presets.selectFormat(s, it)) }, Icons.Filled.Description) {
                when (it) {
                    Conf.Format.AWG -> "AmneziaWG (.conf)"
                    Conf.Format.WIRESOCK -> "WireSock (.conf)"
                    Conf.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    Conf.Format.XRAY -> "Xray (.json)"
                }
            }
        GeneratorChoice("Endpoint", (listOf<Int?>(null) + Conf.ports + listOfNotNull(s.port)).distinct(), s.port, !busy, { change(s.copy(port = it)) }, Icons.Filled.Dns) {
            it?.let { port -> "Port: $port" } ?: "Original port"
        }
        if (state.canRestoreResult) {
            Text("Imported files are retained. Apply your changes or return to the last generated configuration.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = state::restoreResult, modifier = Modifier.fillMaxWidth()) {
                Text("Return to generated configuration")
            }
        }
        GeneratorSectionTile("Advanced settings", if (advanced) "Hide advanced settings" else "Show advanced settings", Icons.Filled.Tune, !busy, advanced) { state.advanced = !advanced }
        GeneratorExpandable(advanced) {
            val defaultJunk = if (s.format == Conf.Format.XRAY) Conf.Junk.CUSTOM else Conf.Junk.LIGHT
            val effectiveJunk = when (s.junk) {
                Conf.Junk.LIGHT -> listOf(3, 1, 3)
                Conf.Junk.HEAVY -> listOf(30, 10, 30)
                Conf.Junk.CUSTOM -> listOf(s.jc, s.jmin, s.jmax)
            }
            JunkPacketEditor(s.noJunk, !busy,
                onToggle = { change(s.copy(noJunk = it)) },
                onRandomize = { change(presets.randomJunk(s)) },
                onReset = {
                    change(if (defaultJunk == Conf.Junk.CUSTOM)
                        s.copy(junk = defaultJunk, jc = 5, jmin = 40, jmax = 70)
                    else s.copy(junk = defaultJunk, jc = 128, jmin = 1279, jmax = 1280))
                },
                preset = {
                    GeneratorChoice("Preset", Conf.Junk.entries, s.junk, !busy, { change(s.copy(junk = it)) }, Icons.Filled.Description) {
                        when (it) { Conf.Junk.LIGHT -> "Jc 3 · 1–3"; Conf.Junk.HEAVY -> "Jc 30 · 10–30"; Conf.Junk.CUSTOM -> "Custom" }
                    }
                }) { label ->
                    val index = listOf("Jc", "Jmin", "Jmax").indexOf(label)
                    GeneratorNumberField(label, effectiveJunk[index], !busy && s.junk == Conf.Junk.CUSTOM) { value ->
                        change(when (index) {
                            0 -> s.copy(jc = value)
                            1 -> s.copy(jmin = value)
                            else -> s.copy(jmax = value)
                        })
                    }
                }
            if (!s.noJunk && s.format != Conf.Format.XRAY) {
                PaddingHeaderEditor(s.paddingHeaders, !busy, preserveSource = true) {
                    change(s.copy(paddingHeaders = it))
                }
            }
            if (s.format == Conf.Format.WIRESOCK) {
                WireSockMaskingEditor(s.wsDomain, s.wsIp, s.wsBrowser, !busy,
                    listOf("quic", "dns"), listOf("chrome", "firefox", "curl"),
                    { change(s.copy(wsDomain = it)) }, { change(s.copy(wsIp = it)) },
                    { change(s.copy(wsBrowser = it)) }) {
                        TextButton(onClick = { change(presets.randomWireSock(s)) }, enabled = !busy) { Text("Random domain") }
                    }
            } else {
                SignatureEditor(s.i, s.format == Conf.Format.XRAY, !busy,
                    "Empty fields preserve the source; if I1 is absent, the bundled packet is used.",
                    { change(s.copy(i = it)) }) {
                        TextButton(onClick = { change(presets.randomI1(s)) }, enabled = !busy) { Text("Randomize") }
                        TextButton(onClick = { domainDialog = true }, enabled = !busy) { Text("From domain") }
                    }
            }
            if (s.format != Conf.Format.XRAY) {
                AwgAdvancedEditor(s.awg3, s.ranges, !busy,
                    { change(s.copy(awg3 = it)) }, { change(s.copy(ranges = it)) },
                    onRandomize = { change(presets.randomAwg3(s)) },
                    note = if (s.format == Conf.Format.WIRESOCK) "AWG 3.x options require a compatible WireSock version." else null) {
                        GeneratorToggle("AWG 3.1 — Disable cookies", s.awg31, !busy) { change(s.copy(awg31 = it)) }
                    }
            }
            NetworkEditor(s.mtu, s.keepalive, !busy, preserveSource = true,
                onMtu = { change(s.copy(mtu = it)) },
                onKeepalive = { change(s.copy(keepalive = it)) })
            if (s.format == Conf.Format.AWG || s.format == Conf.Format.WIRESOCK) {
                GeneratorCard("Split tunneling") {
                    GeneratorToggle("Exclude LAN", s.excludeLan, !busy) { change(presets.excludeLan(s, it)) }
                }
            }
        }
        }
        if (!externalEditActions) {
            if (busy) {
                OutlinedButton(onClick = state::cancelWork, enabled = !state.resetRequested,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Cancel") }
            } else {
                Button(enabled = state.canConvert, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    onClick = { state.convert(scope) }) {
                    Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(if (state.canRestoreResult) "Apply Configuration" else "Convert Configuration")
                }
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, null)
                Text("Select or paste Proton WireGuard files and choose the output format.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!externalEditActions) {
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.importing) "Importing configurations…" else "Working…")
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            batch?.errors?.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(enabled = state.canReset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = reset) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Reset Configuration") }
        }
    }
    }
    if (diagnostics) {
        AlertDialog(onDismissRequest = { diagnostics = false }, title = { Text("Proton diagnostics") },
            text = { Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text(state.diagnosticsText(), style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(onClick = { onCopy(state.diagnosticsText()) }) { Text("Copy log") } },
            dismissButton = { Row {
                TextButton(onClick = { onSave(listOf(Conf.Output("proton-diagnostics.txt", state.diagnosticsText()))) }) { Text("Save") }
                TextButton(enabled = !busy, onClick = { state.clearDiagnostics(); diagnostics = false }) { Text("Clear") }
                TextButton(onClick = { diagnostics = false }) { Text("Close") }
            } })
    }
    if (paste) ProtonTextDialog("Paste configuration", "WireGuard configuration", true, { paste = false }) { value ->
        try {
            state.updateSources(ProtonImport.append(sources, ProtonParser.Source("pasted_${sources.size + 1}.conf", value)))
        } catch (e: IllegalArgumentException) {
            state.fail(state.revision, e.message ?: "Import failed")
        }
        paste = false
    }
    if (domainDialog) ProtonTextDialog("Generate QUIC I1", "Domain", false, { domainDialog = false }) { value ->
        domainDialog = false
        state.generateDomain(scope, presets, value)
    }
    if (state.resetRequested) {
        AlertDialog(onDismissRequest = state::dismissReset,
            title = { Text("Reset configuration?") },
            text = { Text("Imported configurations and conversion results will be cleared. Editor settings and saved files will be kept.") },
            confirmButton = {
                TextButton(onClick = state::confirmReset,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("Reset Configuration")
                }
            },
            dismissButton = { TextButton(onClick = state::dismissReset) { Text("Cancel") } })
    }
}

@Composable
private fun ProtonResults(
    batch: ProtonStructuredExporter.Batch,
    format: Conf.Format,
    native: Boolean,
    overMasque: Boolean,
    probeResult: ProtonMasqueChain.ProbeResult?,
    selectedAwg: ProtonAwgSelection.Candidate?,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    editConfiguration: () -> Unit,
    reset: () -> Unit,
    openDiagnostics: () -> Unit,
    hasDiagnostics: Boolean
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") { GeneratorHeader("ProtonVPN Converter", "Convert Proton WireGuard configurations", Icons.Filled.Security) }
        items(batch.errors.size, key = { "error-$it" }) { index ->
            Text(batch.errors[index], color = MaterialTheme.colorScheme.error)
        }
        item(key = "summary") {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, Modifier.size(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Configuration generated", style = MaterialTheme.typography.titleMedium)
                        Text(if (overMasque && probeResult != null) "Both connectivity checks passed" else if (overMasque) "Chain prepared — connectivity not verified" else if (batch.errors.isEmpty()) "Ready to use" else "Some files failed")
                        if (probeResult != null) Text("WARP: ${probeResult.outerMs} ms · Proton: ${probeResult.endToEndMs} ms")
                        if (selectedAwg != null) Text("Verified WARP: ${selectedAwg.endpoint} · ${selectedAwg.variant.name}")
                    }
                }
            }
        }
        if (hasDiagnostics) item(key = "diagnostics") { OutlinedButton(onClick = openDiagnostics) { Text("Diagnostics") } }
        item(key = "actions") {
            GeneratorCard("Generated configurations (${batch.outputs.size})") {
                if (batch.outputs.size > 1) {
                    GeneratorActions {
                        TextButton(onClick = { onCopy(batch.outputs.joinToString("\n") { "### ${it.fileName}\n${it.text}" }) }) { Text("Copy all") }
                        TextButton(onClick = { onSave(batch.outputs) }) { Text("Save all") }
                    }
                }
            }
        }
        items(batch.outputs, key = { "output:${it.fileName}" }) { output ->
            GeneratorCard(output.fileName) {
                if (overMasque) {
                    var reveal by remember(output) { mutableStateOf(false) }
                    GeneratorToggle("Show private key", reveal, true) { reveal = it }
                    Text("Configuration contains private keys. Copy and save include the original keys.", style = MaterialTheme.typography.bodySmall)
                    ConfigurationPreview(if (reveal) output.text else redactChainKeys(output.text))
                } else ConfigurationPreview(output.text)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Copy") }
                    FilledTonalButton(onClick = { onSave(listOf(output)) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Save") }
                    if (!native && (format == Conf.Format.AWG || format == Conf.Format.WIRESOCK))
                        FilledTonalButton(onClick = { onImport(output.text) }) { Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Share") }
                }
            }
        }
        item(key = "edit") {
            OutlinedButton(onClick = editConfiguration, modifier = Modifier.fillMaxWidth()) {
                Text("Edit configuration")
            }
        }
        item(key = "reset") {
            OutlinedButton(onClick = reset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Reset Configuration")
            }
        }
    }
}

@Composable private fun ProtonTextDialog(title: String, label: String, multiline: Boolean, dismiss: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 5 else 1, maxLines = if (multiline) 10 else 1)
    }, confirmButton = { TextButton(onClick = { submit(value.trim()) }, enabled = value.isNotBlank()) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

private fun redactChainKeys(text: String): String = try {
    fun redact(node: Any?) {
        when (node) {
            is org.json.JSONObject -> node.keys().asSequence().toList().forEach { key ->
                if (key in setOf("private_key", "pre_shared_key")) node.put(key, "<hidden>") else redact(node.opt(key))
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) redact(node.opt(i))
        }
    }
    org.json.JSONObject(text).also(::redact).toString(2)
} catch (_: Exception) { "<hidden>" }
