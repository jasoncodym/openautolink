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
import com.openautolink.app.diagnostics.AdbFlagExperiment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: GM ADB flag experiment. Self-contained for conflict-free upstream merges. */
@Composable
internal fun AdbFlagSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var lastSend by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch { status = withContext(Dispatchers.IO) { AdbFlagExperiment.status(context) } }
    }

    Text(
        text = "GM ADB Flag (experiment)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Sends GM's own \"remember ADB as on/off\" message to its USB projection service, then shows " +
            "the ADB and USB status values. ON may make a front USB-C port act differently; OFF undoes it. " +
            "Use while parked. After ON: turn the car fully off and on, then plug a computer into a front " +
            "USB-C port and run adb devices.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(onClick = { refresh() }) { Text("Read status", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = {
            scope.launch {
                lastSend = withContext(Dispatchers.IO) { AdbFlagExperiment.send(context, true) }
                status = withContext(Dispatchers.IO) { AdbFlagExperiment.status(context) }
            }
        }) { Text("Flag ON", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = {
            scope.launch {
                lastSend = withContext(Dispatchers.IO) { AdbFlagExperiment.send(context, false) }
                status = withContext(Dispatchers.IO) { AdbFlagExperiment.status(context) }
            }
        }) { Text("Flag OFF (undo)", fontSize = 12.sp) }
    }
    lastSend?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(4.dp)) }
    if (status.isNotBlank()) {
        Text(
            status,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}
