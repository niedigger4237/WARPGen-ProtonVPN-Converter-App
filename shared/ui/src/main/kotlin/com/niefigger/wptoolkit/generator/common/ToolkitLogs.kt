package com.niefigger.wptoolkit.generator.common

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ToolkitLogs(warp: List<String>, proton: List<String>, warpBusy: Boolean, protonBusy: Boolean,
                         onCopy: (String) -> Unit, onSave: (String) -> Unit, onClear: () -> Unit,
                         follow: Boolean, build: GeneratorLog.Build) {
    var filterName by rememberSaveable { mutableStateOf(GeneratorLog.Filter.ALL.name) }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val filter = GeneratorLog.Filter.valueOf(filterName)
    val entries = remember(warp, proton) { GeneratorLog.merge(warp, proton) }
    val visible = remember(entries, filter, query) { GeneratorLog.filter(entries, filter, query) }
    val list = rememberLazyListState()
    val busy = warpBusy || protonBusy
    LaunchedEffect(visible, follow) {
        if (follow && visible.isNotEmpty()) list.scrollToItem(visible.lastIndex)
    }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Unified diagnostics", style = MaterialTheme.typography.titleMedium)
        Text("Session only · up to 200 events per tool · Only verified results confirm connectivity.",
            style = MaterialTheme.typography.bodySmall)
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(listOfNotNull("WARP".takeIf { warpBusy }, "Proton".takeIf { protonBusy }).joinToString(" & ") + " running",
                style = MaterialTheme.typography.labelSmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LogSummary("Events", entries.size, Modifier.weight(1f))
            LogSummary("Success", entries.count { it.level == GeneratorLog.Level.SUCCESS }, Modifier.weight(1f))
            LogSummary("Issues", entries.count { it.level == GeneratorLog.Level.ERROR || it.level == GeneratorLog.Level.WARNING }, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            GeneratorLog.Filter.entries.forEach { item ->
                FilterChip(selected = filter == item, onClick = { filterName = item.name },
                    label = { Text(when (item) {
                        GeneratorLog.Filter.ALL -> "All"
                        GeneratorLog.Filter.WARP -> "WARP"
                        GeneratorLog.Filter.MASQUE -> "MASQUE"
                        GeneratorLog.Filter.PROTON -> "Proton"
                        GeneratorLog.Filter.ERRORS -> "Issues"
                    }) })
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Search logs") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("${visible.size} events", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            if (follow) Text("Following", style = MaterialTheme.typography.labelMedium)
        }
        if (visible.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(if (entries.isEmpty()) "No log events yet" else "No matching events", style = MaterialTheme.typography.bodyMedium)
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visible) { entry -> LogRow(entry) }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(enabled = visible.isNotEmpty(), onClick = { onCopy(GeneratorLog.export(visible, build, visible.size != entries.size)) }) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Copy")
            }
            TextButton(enabled = visible.isNotEmpty(), onClick = { onSave(GeneratorLog.export(visible, build, visible.size != entries.size)) }) {
                Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Save")
            }
            if (visible.size != entries.size) {
                TextButton(onClick = { onSave(GeneratorLog.export(entries, build)) }) {
                    Text(if (Locale.getDefault().language == "ru") "Все события" else "Save all")
                }
            }
            TextButton(enabled = entries.isNotEmpty() && !busy, onClick = { confirmClear = true }) {
                Icon(Icons.Filled.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Clear")
            }
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("Clear all logs?") },
        text = { Text("Both tools' session logs will be removed. Configurations and accounts are unchanged.") },
        confirmButton = { TextButton(enabled = !busy, onClick = { onClear(); confirmClear = false }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
}

@Composable
private fun LogSummary(label: String, count: Int, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(10.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall)
            Text(count.toString(), style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun LogRow(entry: GeneratorLog.Entry) {
    val color = when (entry.level) {
        GeneratorLog.Level.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
        GeneratorLog.Level.SUCCESS -> MaterialTheme.colorScheme.primary
        GeneratorLog.Level.WARNING -> MaterialTheme.colorScheme.tertiary
        GeneratorLog.Level.ERROR -> MaterialTheme.colorScheme.error
    }
    val time = remember(entry.epochMs) { SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date(entry.epochMs)) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(when (entry.level) {
                GeneratorLog.Level.SUCCESS -> Icons.Filled.CheckCircle
                GeneratorLog.Level.WARNING -> Icons.Filled.Warning
                GeneratorLog.Level.ERROR -> Icons.Filled.Error
                GeneratorLog.Level.INFO -> Icons.Filled.Info
            }, entry.level.name, tint = color, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.source.name, color = color, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.weight(1f))
                    Text(time, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                }
                Text(entry.title, style = MaterialTheme.typography.titleSmall)
                if (entry.detail.isNotBlank()) SelectionContainer {
                    Text(entry.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
