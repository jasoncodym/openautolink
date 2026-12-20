package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.openautolink.app.diagnostics.SystemDumpHolder
import com.openautolink.app.diagnostics.SystemDumpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fork addition: switch for the read-only system dump server. Self-contained so upstream
 * merges stay conflict-free.
 */
@Composable
internal fun SystemDumpSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }

    @Suppress("UNUSED_VARIABLE") val refresh = tick
    val server = SystemDumpHolder.current
    val running = server?.isRunning == true

    Text(
        text = "System Dump (read-only)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Lets a computer on the car's Wi-Fi hotspot copy this head unit's readable system files " +
            "(apps, startup scripts, settings files) for offline study. Read-only: it changes nothing. " +
            "It never serves this app's own data. Each start makes a new access code. " +
            "It stops by itself after 30 minutes without requests.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = {
                error = null
                scope.launch {
                    error = withContext(Dispatchers.IO) {
                        runCatching {
                            SystemDumpHolder.current?.stop()
                            val s = SystemDumpServer(context)
                            s.start()
                            SystemDumpHolder.current = s
                        }.exceptionOrNull()?.let { "Could not start: ${it.message}" }
                    }
                    tick++
                }
            },
            enabled = !running,
        ) { Text("Start", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = {
                scope.launch { withContext(Dispatchers.IO) { SystemDumpHolder.current?.stop() }; tick++ }
            },
            enabled = running,
        ) { Text("Stop", fontSize = 12.sp) }
    }

    error?.let { Text(it, color = Color(0xFFE57373), fontSize = 12.sp, modifier = Modifier.padding(4.dp)) }

    if (server != null && running) {
        Text(
            "Access code: ${server.token}",
            fontFamily = FontFamily.Monospace,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        )
        val addresses = SystemDumpServer.reachableAddresses()
        if (addresses.isEmpty()) {
            Text("No network address found. Is the car's Wi-Fi hotspot on?", fontSize = 12.sp, modifier = Modifier.padding(4.dp))
        }
        addresses.forEach { (nif, ip) ->
            Text(
                "http://$ip:${server.port}   ($nif)",
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        Text("Requests served: ${server.requestCount}", fontSize = 12.sp, color = Color(0xFF808080), modifier = Modifier.padding(4.dp))
    } else if (server?.stoppedReason != null) {
        Text("Server ${server.stoppedReason}.", fontSize = 12.sp, color = Color(0xFF808080), modifier = Modifier.padding(4.dp))
    }

    // Push mode: for head units whose firewall drops incoming connections.
    var host by rememberSaveable { mutableStateOf(SystemDumpHolder.lastHost) }
    var port by rememberSaveable { mutableStateOf(SystemDumpHolder.lastPort) }
    Text(
        "Send to phone: if the computer can't connect in, the car can send everything out instead. " +
            "Start a receiver on the phone first, then enter the phone's Wi-Fi address and port.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = host,
            onValueChange = { if (it.length <= 64) { host = it.trim(); SystemDumpHolder.lastHost = host } },
            label = { Text("Phone address") },
            singleLine = true,
            modifier = Modifier.width(260.dp),
        )
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(
            value = port,
            onValueChange = { v -> if (v.length <= 5 && v.all { it.isDigit() }) { port = v; SystemDumpHolder.lastPort = v } },
            label = { Text("Port") },
            singleLine = true,
            modifier = Modifier.width(120.dp),
        )
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(
            onClick = {
                val p = port.toIntOrNull() ?: 0
                if (p !in 1..65535) {
                    error = "Port must be 1–65535"
                } else {
                SystemDumpHolder.pushing = true
                SystemDumpHolder.push = SystemDumpServer.PushProgress(0, 0, "connecting…", false)
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        SystemDumpServer(context).pushTo(host, p) { SystemDumpHolder.push = it }
                    }.onFailure { e ->
                        val last = SystemDumpHolder.push
                        SystemDumpHolder.push = SystemDumpServer.PushProgress(
                            last?.files ?: 0, last?.bytes ?: 0, last?.current.orEmpty(), true, e.message ?: e.toString(),
                        )
                    }
                    SystemDumpHolder.pushing = false
                }
                }
            },
            enabled = !SystemDumpHolder.pushing && host.isNotBlank() && port.isNotBlank(),
        ) { Text("Send to phone", fontSize = 12.sp) }
    }
    SystemDumpHolder.push?.let { pr ->
        val mb = pr.bytes / (1024 * 1024)
        val status = when {
            pr.error != null -> "Stopped with an error after ${pr.files} files ($mb MB): ${pr.error}"
            pr.done -> "Done: ${pr.files} files, $mb MB sent."
            else -> "Sending… ${pr.files} files, $mb MB\n${pr.current}"
        }
        Text(
            status,
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            color = if (pr.error != null) Color(0xFFE57373) else Color.Unspecified,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}
