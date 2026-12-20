package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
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
import com.openautolink.app.diagnostics.ContentProbe
import com.openautolink.app.diagnostics.SystemDumpHolder
import com.openautolink.app.diagnostics.SystemDumpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: read-only viewer for factory data providers. */
@Composable
internal fun ContentProbeSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var uri by rememberSaveable { mutableStateOf(ContentProbe.PRESETS.first().uri) }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sendStatus by remember { mutableStateOf<String?>(null) }

    fun launchRead(block: () -> String) {
        busy = true
        scope.launch {
            result = withContext(Dispatchers.IO) { block() }
            busy = false
        }
    }

    Text(
        text = "Data Viewer (read-only)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Shows what factory apps share through their data providers. Read-only: it never changes anything. " +
            "Tap a preset or type a content:// address.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
    ) {
        ContentProbe.PRESETS.forEach { p ->
            AssistChip(onClick = { uri = p.uri }, label = { Text(p.label, fontSize = 12.sp) })
            Spacer(Modifier.width(6.dp))
        }
    }
    OutlinedTextField(
        value = uri,
        onValueChange = { if (it.length <= 300) uri = it },
        label = { Text("content:// address") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(onClick = { launchRead { ContentProbe.query(context, uri) } }, enabled = !busy) {
            Text("Read", fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { launchRead { ContentProbe.queryAll(context) } }, enabled = !busy) {
            Text("Read all presets", fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = {
                val host = SystemDumpHolder.lastHost
                val port = SystemDumpHolder.lastPort.toIntOrNull() ?: 0
                if (host.isBlank() || port !in 1..65535) {
                    sendStatus = "Enter the phone address and port in System Dump above first."
                } else {
                    sendStatus = "Sending…"
                    val report = result.ifBlank { null }
                    scope.launch {
                        sendStatus = withContext(Dispatchers.IO) {
                            runCatching {
                                val text = report ?: ContentProbe.queryAll(context)
                                SystemDumpServer(context).pushTo(
                                    host, port,
                                    extras = mapOf("content-probe.txt" to text.toByteArray()),
                                    extrasOnly = true,
                                ) { }
                                "Sent to $host:$port."
                            }.getOrElse { "Send failed: ${it.message}" }
                        }
                    }
                }
            },
            enabled = !busy,
        ) { Text("Send results to phone", fontSize = 12.sp) }
    }
    sendStatus?.let { Text(it, fontSize = 12.sp, modifier = Modifier.padding(4.dp)) }
    if (busy) Text("Reading…", fontSize = 12.sp, modifier = Modifier.padding(4.dp))
    if (result.isNotBlank()) {
        SelectionContainer {
            Text(
                result,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}
