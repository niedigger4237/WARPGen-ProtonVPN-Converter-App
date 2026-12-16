package com.niefigger.wptoolkit.generator.warp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import com.niefigger.wptoolkit.generator.common.ConfigurationPreview
import com.niefigger.wptoolkit.generator.common.GeneratorActions
import com.niefigger.wptoolkit.generator.common.PaddingHeaderEditor
import com.niefigger.wptoolkit.generator.common.GeneratorNumberField
import com.niefigger.wptoolkit.generator.common.NetworkEditor
import com.niefigger.wptoolkit.generator.common.AwgAdvancedEditor
import com.niefigger.wptoolkit.generator.common.WireSockMaskingEditor
import com.niefigger.wptoolkit.generator.common.SignatureEditor
import com.niefigger.wptoolkit.generator.common.JunkPacketEditor
import com.niefigger.wptoolkit.generator.common.GeneratorCard
import com.niefigger.wptoolkit.generator.common.GeneratorChoice
import com.niefigger.wptoolkit.generator.common.GeneratorExpandable
import com.niefigger.wptoolkit.generator.common.GeneratorField
import com.niefigger.wptoolkit.generator.common.GeneratorHeader
import com.niefigger.wptoolkit.generator.common.GeneratorSectionTile
import com.niefigger.wptoolkit.generator.common.GeneratorTile
import com.niefigger.wptoolkit.generator.common.GeneratorToggle
import kotlin.random.Random
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.Settings
import kotlinx.coroutines.launch

@Composable
internal fun WarpScreen(model: WarpViewModel, onCopy: (String) -> Unit,
                        onSave: (WarpConfExporter.Output) -> Unit,
                        onImport: (String) -> Unit,
                        dpiSettings: (@Composable (() -> Unit) -> Unit)? = null,
                        externalEditActions: Boolean = false) {
    val state by model.state.collectAsState()
    val logs by model.logs.collectAsState()
    var logsOpen by rememberSaveable { mutableStateOf(false) }
    val s = state.settings
    val enabled = !state.busy
    val useExternalActions = externalEditActions && state.canShowEditActions
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Keep expansion state outside the conditional editor so it survives
    // transitions between generated output and settings.
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(scrollState).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader("WARP Generator", "Generate a Cloudflare WARP configuration", Icons.Filled.Cloud)
        TabRow(selectedTabIndex = if (logsOpen) 1 else 0) {
            Tab(selected = !logsOpen, onClick = { logsOpen = false }, text = { Text("Configuration") })
            Tab(selected = logsOpen, onClick = { logsOpen = true }, text = { Text("Logs") })
        }
        if (logsOpen) {
            Text("Generation diagnostics only. No tunnel connectivity test or private keys. Last 200 events in memory.", style = MaterialTheme.typography.bodySmall)
            GeneratorActions {
                TextButton(enabled = logs.isNotEmpty(), onClick = { onCopy(model.logsText()) }) { Text("Copy") }
                TextButton(enabled = logs.isNotEmpty() && !state.busy, onClick = model::clearLogs) { Text("Clear") }
            }
            if (logs.isEmpty()) Text("No log events yet.")
            else SelectionContainer { Text(logs.joinToString("\n"), style = MaterialTheme.typography.bodySmall) }
        } else {
        if (state.accountAddress != null) {
            Text("Using the existing WARP account. No new registration is needed.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.output == null || state.busy) {
        GeneratorChoice("WARP Protocol", WarpViewModel.Protocol.entries, state.protocol,
            enabled && !state.resetRequested, model::protocol, Icons.Filled.Cloud) {
            if (it == WarpViewModel.Protocol.MASQUE) "MASQUE" else "WireGuard / AmneziaWG"
        }
        WarpTransportChoice(state.transport, enabled && state.accountAddress == null,
            model.availableTransports, model::transport, dpiSettings)
        if (model.canRememberAccount) {
            GeneratorToggle("Remember WARP account", state.rememberAccount, enabled && !state.resetRequested,
                model::rememberAccount)
            Text("Optional encrypted storage on this device. Saved on Generate; turning off removes the saved copy.",
                style = MaterialTheme.typography.bodySmall)
        }
        state.strategyProgress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (state.protocol == WarpViewModel.Protocol.MASQUE) {
            val ms = state.masqueSettings
            GeneratorChoice("Config Format", MasqueExporter.availableFormats, ms.format, enabled, { format ->
                val http = if (ms.http in MasqueExporter.allowedHttp(format)) ms.http else MasqueExporter.Http.H3
                model.masqueSettings(ms.copy(format = format, http = http))
            }, Icons.Filled.Description) { format -> when (format) {
                MasqueExporter.Format.NF_CORE -> "NF Core (.json)"
                MasqueExporter.Format.MIHOMO -> "Mihomo (.yaml)"
                MasqueExporter.Format.XRAY -> "Xray (.json)"
            } }
            GeneratorChoice("HTTP Transport", MasqueExporter.allowedHttp(ms.format), ms.http, enabled,
                { model.masqueSettings(ms.copy(http = it)) }, Icons.Filled.Dns) { http -> when (http) {
                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                MasqueExporter.Http.AUTO -> "Auto (HTTP/3 → HTTP/2)"
            } }
            GeneratorField("TLS server name (SNI)", ms.sni, enabled) {
                model.masqueSettings(ms.copy(sni = it))
            }
            Text("Used for the MASQUE TLS handshake. The registered peer public key is retained.",
                style = MaterialTheme.typography.bodySmall)
            if (ms.format == MasqueExporter.Format.NF_CORE) {
                if (ms.http != MasqueExporter.Http.H3) {
                    GeneratorField("HTTP/2 endpoint", ms.http2Address, enabled) {
                        model.masqueSettings(ms.copy(http2Address = it))
                    }
                    GeneratorField("HTTP/2 port", ms.http2Port, enabled) {
                        model.masqueSettings(ms.copy(http2Port = it))
                    }
                }
                Text("Requires an experimental NF Core with MASQUE static import (M5 or newer). Live Cloudflare connectivity is not verified.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("Exported configurations contain a private key; keep it secret.",
                style = MaterialTheme.typography.bodySmall)
        } else {
        GeneratorChoice("Config Format", WarpGenerator.Format.entries, s.format, enabled,
                { model.settings(s.copy(format = it)) }, Icons.Filled.Description, { format -> when (format) {
                    WarpGenerator.Format.AWG -> "AmneziaWG (.conf)"
                    WarpGenerator.Format.WIRESOCK -> "WireSock (.conf)"
                    WarpGenerator.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    WarpGenerator.Format.XRAY -> "Xray (.json)"
                } })
        GeneratorChoice("Endpoint", WarpPresets.EndpointMode.entries, s.endpointMode, enabled,
                { model.settings(s.copy(endpointMode = it)) }, Icons.Filled.Dns)
            if (s.endpointMode == WarpPresets.EndpointMode.CUSTOM)
                GeneratorField("Custom endpoint", s.customEndpoint, enabled) { model.settings(s.copy(customEndpoint = it)) }
        GeneratorSectionTile("Advanced settings", if (advancedExpanded) "Hide advanced settings" else "Show advanced settings", Icons.Filled.Tune, enabled, advancedExpanded) { advancedExpanded = !advancedExpanded }
        GeneratorExpandable(advancedExpanded) {
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.XRAY) {
            GeneratorCard("Configuration options") {
                if (s.format == WarpGenerator.Format.AWG)
                    GeneratorChoice("Variant", WarpConfExporter.Variant.entries, s.variant, enabled,
                        { model.settings(s.copy(variant = it)) })
                if (s.format == WarpGenerator.Format.XRAY || s.variant == WarpConfExporter.Variant.DOMAIN)
                    GeneratorField("Domain", s.domain, enabled) { model.settings(s.copy(domain = it)) }
            }
        }
        val defaults = WarpConfigValidation.junk(emptyMap(), xray = s.format == WarpGenerator.Format.XRAY)
        JunkPacketEditor(s.noJunk, enabled,
            onToggle = { model.settings(s.copy(noJunk = it)) },
            onRandomize = {
                val min = Random.nextInt(1, 201)
                model.settings(s.copy(junkOverrides = mapOf(
                    "jc" to Random.nextInt(1, 101).toString(),
                    "jmin" to min.toString(), "jmax" to Random.nextInt(min + 1, 202).toString())))
            },
            onReset = { model.settings(s.copy(junkOverrides = emptyMap())) },
            preset = {
                val custom = s.junkOverrides.isNotEmpty()
                GeneratorChoice("Preset", listOf(false, true), custom, enabled, {
                    model.settings(s.copy(junkOverrides = if (it) defaults else emptyMap()))
                }, Icons.Filled.Description) {
                    if (it) "Custom" else "Jc ${defaults.getValue("jc")} · ${defaults.getValue("jmin")}–${defaults.getValue("jmax")}"
                }
            }) { label ->
                val key = label.lowercase(java.util.Locale.ROOT)
                GeneratorNumberField(label, s.junkOverrides[key]?.toIntOrNull() ?: defaults.getValue(key).toInt(),
                    enabled && s.junkOverrides.isNotEmpty()) {
                    model.settings(s.copy(junkOverrides = s.junkOverrides + (key to it.toString())))
                }
            }
        if (!s.noJunk && s.format != WarpGenerator.Format.XRAY) {
            PaddingHeaderEditor(s.paddingHeaders, enabled, preserveSource = false) {
                model.settings(s.copy(paddingHeaders = it))
            }
        }
        if (s.format == WarpGenerator.Format.WIRESOCK) {
            WireSockMaskingEditor(s.domain, s.wireSockIp, s.wireSockIb, enabled,
                listOf("QUIC", "DNS"), listOf("Chrome", "Firefox", "cURL"),
                { model.settings(s.copy(domain = it)) }, { model.settings(s.copy(wireSockIp = it)) },
                { model.settings(s.copy(wireSockIb = it)) })
        } else {
            SignatureEditor(s.i, s.format == WarpGenerator.Format.XRAY, enabled,
                "Empty fields use the selected variant or bundled packet.",
                { model.settings(s.copy(i = it)) })
        }
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.CLASH) {
            AwgAdvancedEditor(s.awg3Enabled, s.awg3, enabled,
                { model.settings(s.copy(awg3Enabled = it)) }, { model.settings(s.copy(awg3 = it)) },
                onRandomize = {
                    fun range(a: Int, b: Int, c: Int, d: Int) = "${Random.nextInt(a, b + 1)}-${Random.nextInt(c, d + 1)}"
                    model.settings(s.copy(awg3 = mapOf(
                        "ContentPaddingAddition" to range(5,49,50,110),
                        "MaxHandshakeAttempts" to range(5,24,25,40),
                        "KeepaliveTimeout" to range(5,10,11,25),
                        "RejectAfterTime" to range(50,99,100,200),
                        "RekeyAfterTime" to range(50,99,100,150),
                        "RekeyTimeout" to range(3,9,10,15))))
                }) {
                    GeneratorToggle("AWG 3.1", s.awg31Enabled, enabled) { model.settings(s.copy(awg31Enabled = it)) }
                    if (s.awg31Enabled) {
                        GeneratorToggle("Random trailers", s.randomTrailers, enabled) { model.settings(s.copy(randomTrailers = it)) }
                        Text("Requires matching server support. Leave off for standard WARP servers.",
                            style = MaterialTheme.typography.bodySmall)
                        GeneratorToggle("Disable cookies", s.disableCookies, enabled) { model.settings(s.copy(disableCookies = it)) }
                        Text("Disables local handshake flood protection.", style = MaterialTheme.typography.bodySmall)
                    }
                }
        }
        NetworkEditor(s.mtu, s.keepalive, enabled, preserveSource = false,
            onMtu = { it?.let { n -> model.settings(s.copy(mtu = n)) } },
            onKeepalive = { model.settings(s.copy(keepalive = it)) },
            beforeMtu = {
                GeneratorChoice("DNS", model.presets.dns.map { it.id }, s.dnsId, enabled,
                    { model.settings(s.copy(dnsId = it)) },
                    display = { id -> model.presets.dns.first { it.id == id }.label })
            },
            beforeKeepalive = {
                GeneratorToggle("IPv6", s.ipv6, enabled) { model.settings(s.copy(ipv6 = it)) }
            })
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK) {
            var expanded by remember { mutableStateOf(false) }
            GeneratorCard("Split tunneling") {
                GeneratorToggle("Exclude LAN", s.excludeLan, enabled) {
                    model.settings(s.copy(excludeLan = it, sites = if (it) emptySet() else s.sites))
                }
                TextButton(onClick = { expanded = !expanded }) { Text("Select services (${s.sites.size})") }
                if (expanded) model.presets.siteNames.forEach { (id, name) ->
                    GeneratorToggle(name, id in s.sites, enabled && !s.excludeLan) {
                        model.settings(s.copy(sites = if (it) s.sites + id else s.sites - id))
                    }
                }
            }
        }
        }
        }
        if (state.busy) {
            if (!useExternalActions) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = model::cancel) { Text("Cancel") }
            }
        } else if (!useExternalActions) Button(onClick = model::generate, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (state.accountAddress == null) "Generate Configuration" else "Apply Configuration")
        }
        }
        if (!useExternalActions) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.output?.let { output ->
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null); Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text("Configuration generated", style = MaterialTheme.typography.titleMedium); Text("Ready to use") }
                }
            }
            GeneratorCard("Configuration") {
                Text(output.fileName)
                var revealKey by remember(output) { mutableStateOf(false) }
                GeneratorToggle("Show private key", revealKey, true) { revealKey = it }
                ConfigurationPreview(output.previewText(revealKey))
                Text("Copy and Save include the private key. Do not share generated configurations publicly.",
                    style = MaterialTheme.typography.bodySmall)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Copy") }
                    FilledTonalButton(onClick = { onSave(output) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Save") }
                    if (state.protocol == WarpViewModel.Protocol.WIREGUARD &&
                        (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK))
                        FilledTonalButton(onClick = { onImport(output.text) }) { Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Share") }
                }
            }
            OutlinedButton(onClick = {
                advancedExpanded = true
                model.editConfiguration()
                scope.launch { scrollState.animateScrollTo(0) }
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Edit configuration")
            }
            OutlinedButton(onClick = model::regenerate, modifier = Modifier.fillMaxWidth()) {
                Text("Regenerate configuration")
            }
        }
        if ((state.accountAddress != null || state.rememberAccount) && enabled && !useExternalActions) {
            OutlinedButton(onClick = model::requestResetAccount, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Reset account")
            }
        }
        }
    }
    if (state.resetRequested) {
        AlertDialog(
            onDismissRequest = model::dismissResetAccount,
            title = { Text("Reset account?") },
            text = { Text("The current WARP account and generated configuration will be cleared from this app. Your editor settings and previously saved files will be kept. The next generation will register a new account.") },
            confirmButton = {
                TextButton(onClick = model::confirmResetAccount,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text("Reset account")
                }
            },
            dismissButton = {
                TextButton(onClick = model::dismissResetAccount) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun WarpTransportChoice(value: WarpViewModel.Transport, enabled: Boolean, options: List<WarpViewModel.Transport>, change: (WarpViewModel.Transport) -> Unit, dpiSettings: (@Composable (() -> Unit) -> Unit)?) {
    var expanded by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) {
            expanded = false
            settings = false
        }
    }
    fun label(t: WarpViewModel.Transport) = when (t) {
        WarpViewModel.Transport.AUTO -> "Automatic"
        WarpViewModel.Transport.DIRECT -> "Direct / TLS"
        WarpViewModel.Transport.LOCAL_PROXY -> "Local proxy"
        WarpViewModel.Transport.BYEDPI -> "ByeDPI (automatic)"
    }
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { GeneratorTile("API Connection", label(value), Icons.Filled.AccountTree, enabled, expanded) { expanded = true } }
            if (dpiSettings != null && (value == WarpViewModel.Transport.BYEDPI ||
                (value == WarpViewModel.Transport.AUTO && WarpViewModel.Transport.BYEDPI in options))) IconButton(onClick = { settings = true }, enabled = enabled) {
                Icon(Icons.Filled.Settings, contentDescription = "ByeDPI settings")
            }
        }
        DropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) },
                    onClick = { expanded = false; change(option) },
                    trailingIcon = if (option == WarpViewModel.Transport.BYEDPI) {
                        {
                            IconButton(onClick = { expanded = false; settings = true }) {
                                Icon(Icons.Filled.Settings, contentDescription = "ByeDPI settings")
                            }
                        }
                    } else null)
            }
        }
    }
    if (settings && enabled) dpiSettings?.invoke { settings = false }
}
