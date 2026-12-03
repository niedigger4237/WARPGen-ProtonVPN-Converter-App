package com.niefigger.wptoolkit.generator.proton

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp

/** Shared action content; desktop places it in navigation, Android below the editor. */
@Composable
internal fun ProtonEditActions(state: ProtonScreenState, horizontal: Boolean) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val errors = listOfNotNull(state.error) + state.result?.errors.orEmpty()
        if (errors.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().heightIn(max = if (horizontal) 80.dp else 96.dp)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                errors.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val canReset = !state.busy && !state.resetRequested &&
            (state.sources.isNotEmpty() || state.result != null || state.error != null)
        if (horizontal) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedIconButton(onClick = { focus.clearFocus(); state.requestReset() },
                    enabled = canReset, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Reset Configuration",
                        tint = if (canReset) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                }
                Button(onClick = { focus.clearFocus(); state.convert(scope) },
                    enabled = state.canConvert, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(if (state.busy) "Working…" else "Convert Configuration")
                }
            }
        } else {
            Button(onClick = { focus.clearFocus(); state.convert(scope) },
                enabled = state.canConvert, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.busy) "Working…" else "Convert Configuration")
            }
            OutlinedButton(onClick = state::requestReset, enabled = canReset,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Reset Configuration")
            }
        }
    }
}
