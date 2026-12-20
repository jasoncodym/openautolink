package com.openautolink.app.ui.diagnostics

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
}
