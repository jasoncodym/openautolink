package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openautolink.app.diagnostics.SideloadExperiment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: factory-APK sideload experiment for the hidden GM packages. */
@Composable
internal fun SideloadSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var capability by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(SideloadExperiment.TARGETS.first()) }

    DisposableEffect(Unit) {
        SideloadExperiment.setListener { s -> status = s }
        onDispose { SideloadExperiment.setListener(null) }
    }

    Text(
        text = "Sideload hidden packages (experiment)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Installs GM's own factory APK (already in /system, same signature) into this profile to " +
            "un-hide a feature. No system change; uninstallable. 'Check route' first — if the consent " +
            "screen is stubbed, install will be blocked and the result says so.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SideloadExperiment.TARGETS.forEach { t ->
            FilterChip(
                selected = selected.pkg == t.pkg,
                onClick = { selected = t },
                label = { Text(t.label, fontSize = 11.sp) },
            )
        }
    }

    Text(
        "Step 1: open Apps settings, then Special app access \u2192 Install unknown apps \u2192 this app \u2192 Allow. " +
            "If nothing opens, try the alternate button. Step 2: Check route, then Install.",
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
        FilledTonalButton(onClick = { status = SideloadExperiment.openAppsSettings(context, plain = true) }) {
            Text("Open Apps settings", fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { status = SideloadExperiment.openAppsSettings(context, plain = false) }) {
            Text("Alternate", fontSize = 12.sp)
        }
    }

    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        FilledTonalButton(onClick = {
            scope.launch { capability = withContext(Dispatchers.IO) { SideloadExperiment.capability(context) } }
        }) { Text("Check route", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = {
            status = "Attempting ${selected.label}\u2026"
            scope.launch { withContext(Dispatchers.IO) { SideloadExperiment.attemptInstall(context, selected) } }
        }) { Text("Install ${selected.label}", fontSize = 12.sp) }
    }

    if (status.isNotBlank()) {
        Text(status, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(4.dp))
    }
    if (capability.isNotBlank()) {
        Text(
            capability,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}
