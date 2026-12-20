package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openautolink.app.diagnostics.LocalAdbExperiment
import com.openautolink.app.diagnostics.SideloadExperiment
import com.openautolink.app.diagnostics.SystemDumpHolder
import com.openautolink.app.diagnostics.SystemDumpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Fork addition: talk to the unit's own adbd over loopback and un-hide factory packages. */
@Composable
internal fun LocalAdbSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(SideloadExperiment.TARGETS.first()) }

    fun runAdb(commands: List<String>) {
        if (busy) return
        busy = true
        log = ""
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    LocalAdbExperiment.run(context, LocalAdbExperiment.DEFAULT_PORT, commands) { line -> log += line + "\n" }
                }.onFailure { log += "\u2717 ${it.javaClass.simpleName}: ${it.message}\n" }
            }
            busy = false
        }
    }

    Text(
        text = "Local ADB (experiment)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Connects to this unit's own adbd on 127.0.0.1:${LocalAdbExperiment.DEFAULT_PORT}. Needs 'USB debugging' " +
            "switched on in the factory developer options. The first connect shows the unit's own " +
            "'Allow USB debugging?' prompt: tap Allow (tick 'Always allow'). Runs only what you tap.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                log = withContext(Dispatchers.IO) { LocalAdbExperiment.gmAuthProbe() }
                busy = false
            }
        }) { Text("GM auth probe", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(enabled = !busy, onClick = { runAdb(emptyList()) }) { Text("Connect + id", fontSize = 12.sp) }
    }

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
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            runAdb(listOf(LocalAdbExperiment.installExistingCommand(selected.pkg)))
        }) { Text("Un-hide ${selected.label}", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(enabled = !busy, onClick = {
            runAdb(listOf(LocalAdbExperiment.uninstallForUserCommand(selected.pkg)))
        }) { Text("Undo ${selected.label}", fontSize = 12.sp) }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text("shell command") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedButton(enabled = !busy && command.isNotBlank(), onClick = { runAdb(listOf(command.trim())) }) {
            Text("Run", fontSize = 12.sp)
        }
    }

    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            val host = SystemDumpHolder.lastHost
            val port = SystemDumpHolder.lastPort.toIntOrNull() ?: 0
            if (host.isBlank() || port !in 1..65535) {
                log = "Enter the phone address and port in System Dump above first."
            } else {
                busy = true
                val text = log
                scope.launch {
                    log = withContext(Dispatchers.IO) {
                        runCatching {
                            val extras = LinkedHashMap<String, ByteArray>()
                            extras["local-adb-log.txt"] = text.toByteArray()
                            for (path in LocalAdbExperiment.ADBD_FILES) {
                                runCatching { File(path).readBytes() }
                                    .onSuccess { extras["adbd/" + File(path).name] = it }
                                    .onFailure { extras["adbd/" + File(path).name + ".error.txt"] = it.toString().toByteArray() }
                            }
                            SystemDumpServer(context).pushTo(host, port, extras = extras, extrasOnly = true) { }
                            text + "\nSent log and ${extras.size - 1} adbd files to $host:$port."
                        }.getOrElse { text + "\nSend failed: ${it.message}" }
                    }
                    busy = false
                }
            }
        }) { Text("Send log + adbd files to phone", fontSize = 12.sp) }
    }

    if (busy) {
        Text("Working\u2026", fontSize = 12.sp, color = Color(0xFF808080), modifier = Modifier.padding(4.dp))
    }
    if (log.isNotBlank()) {
        SelectionContainer {
            Text(
                log,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}
