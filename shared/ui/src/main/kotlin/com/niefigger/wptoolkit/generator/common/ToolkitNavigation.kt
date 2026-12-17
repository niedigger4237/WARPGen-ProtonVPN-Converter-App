package com.niefigger.wptoolkit.generator.common

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
        Text("NF Probe Lite", Modifier.padding(16.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun ToolkitTopBar(page: ToolkitPage, onMenu: () -> Unit, onLogs: () -> Unit) {
    Surface(tonalElevation = 2.dp) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Navigation menu") }
            Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (page != ToolkitPage.LOGS) IconButton(onClick = onLogs) { Icon(Icons.Filled.List, "Open logs") }
        }
    }
}

@Composable
internal fun ToolkitSettings(openDpi: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorCard("Appearance") {
            Text("Follows the system light or dark theme.")
        }
        GeneratorCard("Network tools") {
            OutlinedButton(onClick = openDpi, modifier = Modifier.fillMaxWidth()) { Text("ByeDPI settings") }
        }
        GeneratorCard("Diagnostics") {
            Text("Logs are kept in memory during this session. Export explicitly to keep a copy.")
        }
    }
}

@Composable
internal fun ToolkitAbout() {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Filled.Security, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Text("WP Toolkit", style = MaterialTheme.typography.headlineMedium)
        Text("WARP Generator & Proton Converter")
        Text("NF Probe Lite · WireGuard · AmneziaWG · MASQUE", style = MaterialTheme.typography.bodySmall)
    }
}
