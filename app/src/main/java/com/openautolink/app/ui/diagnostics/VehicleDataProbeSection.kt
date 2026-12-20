package com.openautolink.app.ui.diagnostics

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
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
import com.openautolink.app.diagnostics.VehicleDataProbe
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: read-only sensor and vehicle-data survey. Self-contained for clean upstream merges. */
@Composable
internal fun VehicleDataProbeSection() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<VehicleDataProbe.Report?>(null) }
    var running by remember { mutableStateOf(false) }
    var sendStatus by remember { mutableStateOf("") }
    var permStatus by remember { mutableStateOf("") }
    var live by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permStatus = result.entries.joinToString("  ") { (p, ok) -> "${p.substringAfterLast('.')}=${if (ok) "yes" else "no"}" }
    }

    Text(
        text = "Sensors & Vehicle Data (read-only)",
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    Text(
        "Lists the motion sensors, location and car values this app can read, to see what a trail " +
            "screen could show. Reads only — writes nothing to the car.",
        color = Color(0xFF808080),
        fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(onClick = { permLauncher.launch(VehicleDataProbe.RUNTIME_REQUEST) }) {
            Text("Grant permissions", fontSize = 12.sp)
        }
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(
            enabled = !running,
            onClick = {
                running = true
                scope.launch {
                    report = withContext(Dispatchers.IO) { VehicleDataProbe.run(context) }
                    running = false
                }
            },
        ) { Text(if (running) "Running…" else "Run probe", fontSize = 12.sp) }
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
                    scope.launch {
                        sendStatus = "Sending…"
                        sendStatus = withContext(Dispatchers.IO) {
                            runCatching {
                                SystemDumpServer(context).pushTo(
                                    host, port,
                                    extras = mapOf("vehicle-data-probe.txt" to text.toByteArray()),
                                    extrasOnly = true,
                                ) { }
                                "Sent vehicle-data-probe.txt to $host:$port."
                            }.getOrElse { "Send failed: ${it.message}" }
                        }
                    }
                }
            },
        ) { Text("Send to phone", fontSize = 12.sp) }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { live = !live }) {
            Text(if (live) "Stop live tilt" else "Live tilt", fontSize = 12.sp)
        }
    }
    if (permStatus.isNotBlank()) Text(permStatus, fontSize = 12.sp, modifier = Modifier.padding(4.dp))
    if (live) LiveTilt(context)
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

/** Live pitch/roll from the gravity sensor (accelerometer fallback), with a zero offset. */
@Composable
private fun LiveTilt(context: Context) {
    var pitch by remember { mutableDoubleStateOf(Double.NaN) }
    var roll by remember { mutableDoubleStateOf(Double.NaN) }
    var zeroPitch by remember { mutableDoubleStateOf(0.0) }
    var zeroRoll by remember { mutableDoubleStateOf(0.0) }
    var source by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        source = sensor?.let { VehicleDataProbe.sensorTypeName(it.type) + " · " + it.name } ?: "no gravity/accelerometer sensor visible"
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.size < 3) return
                val (p, r) = VehicleDataProbe.pitchRollDegrees(event.values[0], event.values[1], event.values[2])
                pitch = p
                roll = r
            }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
        if (sm != null && sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm?.unregisterListener(listener) }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val text = if (pitch.isNaN()) "waiting for sensor events…"
        else String.format(Locale.US, "pitch %+.1f°   roll %+.1f°", pitch - zeroPitch, roll - zeroRoll)
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(12.dp))
        OutlinedButton(
            enabled = !pitch.isNaN(),
            onClick = { zeroPitch = pitch; zeroRoll = roll },
        ) { Text("Zero here", fontSize = 12.sp) }
    }
    Text(source, color = Color(0xFF808080), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp))
}
