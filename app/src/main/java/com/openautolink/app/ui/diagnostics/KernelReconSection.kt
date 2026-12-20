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
import com.openautolink.app.diagnostics.KernelRecon
import com.openautolink.app.diagnostics.SystemDumpHolder
import com.openautolink.app.diagnostics.SystemDumpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: read-only kernel feasibility recon. Self-contained for clean upstream merges. */
@Composable
internal fun KernelReconSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<KernelRecon.Report?>(null) }
    var sendStatus by remember { mutableStateOf("") }

    Text(
        text = "Kernel Recon (read-only)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Reads kernel config, sandbox limits and pointer-leak protection to judge feasibility. " +
            "Reads only — triggers nothing, changes nothing.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(onClick = {
            scope.launch { report = withContext(Dispatchers.IO) { KernelRecon.run() } }
        }) { Text("Run recon", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            enabled = report != null,
            onClick = {
                val text = report?.text ?: return@OutlinedButton
                val host = SystemDumpHolder.lastHost
                val port = SystemDumpHolder.lastPort.toIntOrNull() ?: 0
                if (host.isBlank() || port !in 1..65535) {
                    sendStatus = "Enter the phone address and port in System Dump above first."
                } else {
                    val policy = report?.policyBytes
                    scope.launch {
                        sendStatus = "Sending…"
                        sendStatus = withContext(Dispatchers.IO) {
                            runCatching {
                                val extras = buildMap {
                                    put("kernel-recon.txt", text.toByteArray())
                                    if (policy != null) put("selinux-policy.bin", policy)
                                }
                                SystemDumpServer(context).pushTo(host, port, extras = extras, extrasOnly = true) { }
                                val extra = if (policy != null) " + selinux-policy.bin (${policy.size}B)" else ""
                                "Sent kernel-recon.txt$extra to $host:$port."
                            }.getOrElse { "Send failed: ${it.message}" }
                        }
                    }
                }
            },
        ) { Text("Send to phone", fontSize = 12.sp) }
    }
    report?.let { r ->
        Text(
            r.verdict,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(4.dp),
        )
        Text(
            r.text,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
    if (sendStatus.isNotBlank()) Text(sendStatus, fontSize = 12.sp, modifier = Modifier.padding(4.dp))
}
