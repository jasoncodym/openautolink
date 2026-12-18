package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openautolink.app.diagnostics.SystemScreenExplorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Interesting = Color(0xFFFFB74D)
private val Launchable = Color(0xFF4CAF50)
private val Blocked = Color(0xFF90A4AE)

/**
 * Fork addition: lists factory apps on the head unit and opens their hidden screens.
 * Self-contained (own state, no ViewModel changes) so upstream merges stay conflict-free.
 */
@Composable
internal fun SystemScreenExplorerSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var filter by rememberSaveable { mutableStateOf(SystemScreenExplorer.DEFAULT_PACKAGE_FILTER) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SystemScreenExplorer.ScanResult?>(null) }
    var showBlocked by rememberSaveable { mutableStateOf(false) }
    var onlyInteresting by rememberSaveable { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var launchMessage by remember { mutableStateOf<String?>(null) }
    var manualPackage by rememberSaveable { mutableStateOf("") }
    var manualClass by rememberSaveable { mutableStateOf("") }

    fun open(pkg: String, cls: String) {
        launchMessage = SystemScreenExplorer.launch(context, pkg, cls)
    }

    Text(
        text = "System Screen Explorer",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Lists factory apps (GM / Acura / Honda) on this head unit and their screens. " +
            "Green screens can be opened. Orange marks names that look like off-road, camera or " +
            "recorder features. Opening a screen only shows it: the car still decides whether the " +
            "feature works. Use while parked.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )

    OutlinedTextField(
        value = filter,
        onValueChange = { if (it.length <= 300) filter = it },
        label = { Text("Package filter (regex, empty = all apps)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = {
                running = true
                scope.launch {
                    result = withContext(Dispatchers.IO) { SystemScreenExplorer.scan(context, filter) }
                    expanded = result?.packages?.filter { p -> p.interesting }?.map { p -> p.packageName }?.toSet() ?: emptySet()
                    running = false
                }
            },
            enabled = !running,
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) { Text(if (running) "Scanning…" else "Scan apps", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = { filter = SystemScreenExplorer.DEFAULT_PACKAGE_FILTER },
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) { Text("Reset filter", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = onlyInteresting,
            onClick = { onlyInteresting = !onlyInteresting },
            label = { Text("Likely matches only", fontSize = 12.sp) },
        )
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = showBlocked,
            onClick = { showBlocked = !showBlocked },
            label = { Text("Show blocked screens", fontSize = 12.sp) },
        )
    }

    launchMessage?.let {
        Text(
            it,
            color = if (it.startsWith("✓")) Launchable else Color(0xFFEF5350),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }

    result?.let { res ->
        Text(
            res.error?.let { "Scan failed: $it" }
                ?: ("${res.packages.size} matching of ${res.visibleTotal} visible apps, " +
                    "${res.packages.count { it.interesting }} likely matches" +
                    (res.reportPath?.let { " · report: $it" } ?: "")),
            color = if (res.error != null) Color(0xFFEF5350) else Color.Gray,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
        res.packages
            .filter { !onlyInteresting || it.interesting }
            .forEach { p ->
                val isOpen = p.packageName in expanded
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(4.dp)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expanded = if (isOpen) expanded - p.packageName else expanded + p.packageName
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                (if (isOpen) "▾ " else "▸ ") + (p.label.ifBlank { p.packageName }),
                                color = if (p.interesting) Interesting else Color.White,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                            )
                            Text(
                                p.packageName + (p.versionName?.let { " · v$it" } ?: "") +
                                    (if (!p.installed) " · NOT INSTALLED FOR USER" else "") +
                                    (if (p.installed && !p.enabled) " · APP DISABLED" else ""),
                                color = Color.Gray,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Text(
                            "${p.launchableCount}/${p.activities.size} openable",
                            color = if (p.launchableCount > 0) Launchable else Blocked,
                            fontSize = 11.sp,
                        )
                    }
                    if (isOpen) {
                        p.error?.let {
                            Text("  $it", color = Color(0xFFEF5350), fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp))
                        }
                        p.activities
                            .filter { showBlocked || it.launchable }
                            .forEach { a ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            a.className.removePrefix(p.packageName),
                                            color = when {
                                                a.interesting -> Interesting
                                                a.launchable -> Color.White
                                                else -> Blocked
                                            },
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        val sub = listOfNotNull(
                                            a.label?.let { "\"$it\"" },
                                            a.blockReason,
                                            if (a.className == p.launcherClass) "launcher entry" else null,
                                        ).joinToString(" · ")
                                        if (sub.isNotEmpty()) {
                                            Text(sub, color = Color.Gray, fontSize = 11.sp)
                                        }
                                    }
                                    FilledTonalButton(
                                        onClick = { open(p.packageName, a.className) },
                                        modifier = Modifier.height(32.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp),
                                    ) { Text(if (a.launchable) "Open" else "Try", fontSize = 11.sp) }
                                }
                            }
                        if (!showBlocked && p.activities.any { !it.launchable }) {
                            Text(
                                "  ${p.activities.count { !it.launchable }} blocked screens hidden",
                                color = Color.Gray,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
    }

    Spacer(Modifier.height(12.dp))
    Text(
        "Open by name (for apps the scan can't see)",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = manualPackage,
            onValueChange = { if (it.length <= 200) manualPackage = it },
            label = { Text("Package (or pkg/.Activity)") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(
            value = manualClass,
            onValueChange = { if (it.length <= 200) manualClass = it },
            label = { Text("Activity (.Name or full)") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(
            onClick = { open(manualPackage, manualClass) },
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) { Text("Open", fontSize = 12.sp) }
    }
}
