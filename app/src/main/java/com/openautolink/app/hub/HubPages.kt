package com.openautolink.app.hub

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openautolink.app.surround.SurroundCapture
import com.openautolink.app.surround.SurroundCaptureService
import com.openautolink.app.track.TrackRecorder
import com.openautolink.app.track.XY
import com.openautolink.app.track.formatDelta
import com.openautolink.app.track.formatLapTime
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Ahead = Color(0xFF2ECC71)
private val Behind = Color(0xFFE74C3C)

@Composable
internal fun TrackPage() {
    val context = LocalContext.current.applicationContext
    val recorder = remember { TrackRecorder(context) }
    val state by recorder.state.collectAsStateWithLifecycle()
    var invertLat by remember { mutableStateOf(false) }
    var invertLon by remember { mutableStateOf(false) }
    var restartKey by remember { mutableStateOf(0) }
    var nowRealtime by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        restartKey++ // restart sensors so newly granted location/speed take effect
    }
    DisposableEffect(restartKey) {
        recorder.start()
        onDispose { recorder.stop() }
    }
    LaunchedEffect(Unit) {
        permissions.launch(arrayOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            "android.car.permission.CAR_SPEED",
        ))
    }
    LaunchedEffect(Unit) {
        while (true) { nowRealtime = SystemClock.elapsedRealtime(); delay(50) }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        // Left: timing.
        Column(Modifier.weight(0.38f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            val running = state.lapStartRealtime?.let { nowRealtime - it }
            Text(running?.let { formatLapTime(it) } ?: "-:--.---", fontSize = 64.sp, fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace)
            val delta = state.deltaMs
            Text(delta?.let { formatDelta(it) } ?: "Δ  --", fontSize = 40.sp, fontWeight = FontWeight.Bold,
                color = when { delta == null -> MaterialTheme.colorScheme.onSurfaceVariant; delta <= 0 -> Ahead; else -> Behind })
            Text("Best  " + (state.bestMs?.let { formatLapTime(it) } ?: "--"), fontSize = 24.sp,
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(state.speedKph?.let { String.format(Locale.US, "%.0f", it * 0.621371) } ?: "--",
                fontSize = 56.sp, fontWeight = FontWeight.ExtraBold)
            Text("mph · ${state.speedSource}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            state.laps.take(12).forEach { lap ->
                Text(String.format(Locale.US, "Lap %2d   %s%s", lap.number, formatLapTime(lap.timeMs), if (lap.isBest) "  ★" else ""),
                    fontFamily = FontFamily.Monospace, fontSize = 20.sp,
                    color = if (lap.isBest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
        // Middle: g-meter.
        Column(Modifier.weight(0.3f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            GCircle(state.lateralG, state.longitudinalG, Modifier.fillMaxWidth().aspectRatio(1f))
            Text(String.format(Locale.US, "lat %+.2f g   long %+.2f g", state.lateralG, state.longitudinalG),
                fontFamily = FontFamily.Monospace, fontSize = 18.sp)
            Text(String.format(Locale.US, "peaks  L %.2f  R %.2f  accel %.2f  brake %.2f",
                state.peakLeft, state.peakRight, state.peakAccel, state.peakBrake),
                fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!state.gZeroed) Text("Stop on level ground and tap Zero g", color = MaterialTheme.colorScheme.error)
        }
        // Right: map and controls.
        Column(Modifier.weight(0.32f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            TrackMap(state.currentPath, state.bestPath, Modifier.fillMaxWidth().aspectRatio(1.2f))
            Text(state.gpsStatus, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            if (state.note.isNotBlank()) Text(state.note, fontSize = 14.sp, color = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { recorder.setGateHere() }, shape = RoundedCornerShape(20.dp)) {
                    Text(if (state.gateSet) "Reset line here" else "Set line here")
                }
                FilledTonalButton(onClick = { recorder.zeroG() }, shape = RoundedCornerShape(20.dp)) { Text("Zero g") }
                FilledTonalButton(onClick = { recorder.resetPeaks() }, shape = RoundedCornerShape(20.dp)) { Text("Reset peaks") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = invertLat, onClick = { invertLat = !invertLat; recorder.setInvert(invertLat, invertLon) },
                    label = { Text("Flip left/right") })
                FilterChip(selected = invertLon, onClick = { invertLon = !invertLon; recorder.setInvert(invertLat, invertLon) },
                    label = { Text("Flip accel/brake") })
            }
            Spacer(Modifier.height(8.dp))
            Text("${state.samples} samples logged", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SendToPhoneRow(label = "Send CSV") {
                mapOf("track-${System.currentTimeMillis() / 1000}.csv" to recorder.exportCsv())
            }
        }
    }
}

@Composable
private fun GCircle(lat: Double, lon: Double, modifier: Modifier) {
    val ring = MaterialTheme.colorScheme.outlineVariant
    val dot = MaterialTheme.colorScheme.primary
    Canvas(modifier.padding(12.dp)) {
        val r = min(size.width, size.height) / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        for (g in 1..3) drawCircle(ring, radius = r * g / 3f, center = c, style = Stroke(width = 2f))
        drawLine(ring, Offset(c.x - r, c.y), Offset(c.x + r, c.y), strokeWidth = 2f)
        drawLine(ring, Offset(c.x, c.y - r), Offset(c.x, c.y + r), strokeWidth = 2f)
        // 1.5 g at the outer ring; accel plotted upward, right turns to the right.
        val scale = r / 1.5f
        val p = Offset(c.x + (lat * scale).toFloat().coerceIn(-r, r), c.y - (lon * scale).toFloat().coerceIn(-r, r))
        drawCircle(dot, radius = r / 12f, center = p)
    }
}

@Composable
private fun TrackMap(current: List<XY>, best: List<XY>, modifier: Modifier) {
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val bestColor = MaterialTheme.colorScheme.outline
    val curColor = MaterialTheme.colorScheme.primary
    Canvas(modifier.clip(RoundedCornerShape(28.dp)).background(bg).padding(16.dp)) {
        val all = best + current
        if (all.size < 2) return@Canvas
        var minX = all[0].x; var maxX = all[0].x; var minY = all[0].y; var maxY = all[0].y
        for (p in all) { minX = min(minX, p.x); maxX = max(maxX, p.x); minY = min(minY, p.y); maxY = max(maxY, p.y) }
        val span = max(max(maxX - minX, maxY - minY), 1.0)
        val s = min(size.width, size.height) / span
        val ox = (size.width - (maxX - minX) * s) / 2
        val oy = (size.height - (maxY - minY) * s) / 2
        fun toOffset(p: XY) = Offset((ox + (p.x - minX) * s).toFloat(), (size.height - oy - (p.y - minY) * s).toFloat())
        fun pathOf(points: List<XY>) = Path().apply {
            points.forEachIndexed { i, p -> val o = toOffset(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
        }
        if (best.size > 1) drawPath(pathOf(best), bestColor, style = Stroke(width = 6f))
        if (current.size > 1) {
            drawPath(pathOf(current), curColor, style = Stroke(width = 8f))
            drawCircle(curColor, radius = 12f, center = toOffset(current.last()))
        }
    }
}

@Composable
internal fun SurroundPage() {
    val activity = LocalContext.current
    val context = activity.applicationContext
    val scope = rememberCoroutineScope()
    val status by SurroundCapture.status.collectAsStateWithLifecycle()
    var pendingMode by remember { mutableStateOf(SurroundCapture.MODE_TEST) }
    var message by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(status.previewFile) {
        preview = status.previewFile?.let { f -> withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() } }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            message = "Screen capture permission was declined."
            return@rememberLauncherForActivityResult
        }
        val svc = Intent(context, SurroundCaptureService::class.java)
            .putExtra(SurroundCapture.EXTRA_MODE, pendingMode)
            .putExtra(SurroundCapture.EXTRA_RESULT_CODE, result.resultCode)
            .putExtra(SurroundCapture.EXTRA_DATA, result.data)
        try {
            context.startForegroundService(svc)
        } catch (t: Throwable) {
            message = "Couldn't start capture: ${t.javaClass.simpleName}: ${t.message}"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            delay(700)
            message = SurroundCapture.openGmCamera(activity)?.let { "GM camera didn't open ($it). Open the camera view yourself now." }
                ?: "GM camera opened. Come back here when it finishes."
        }
    }

    fun begin(mode: String) {
        pendingMode = mode
        message = ""
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        runCatching { consent.launch(mpm.createScreenCaptureIntent()) }
            .onFailure { message = "Screen capture isn't available: ${it.message}" }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberScrollState())) {
            Text("Records what GM's camera view shows, using Android's screen capture. Choose \"Entire screen\" " +
                "if the prompt asks. The test captures for 15 seconds and saves the clearest frame.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !status.busy, onClick = { begin(SurroundCapture.MODE_TEST) }, shape = RoundedCornerShape(24.dp)) {
                    Text("Run capture test", fontSize = 18.sp)
                }
                FilledTonalButton(enabled = !status.busy, onClick = { begin(SurroundCapture.MODE_RECORD) }, shape = RoundedCornerShape(24.dp)) {
                    Text("Record 30 s", fontSize = 18.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = { message = SurroundCapture.openGmCamera(activity)?.let { "GM camera: $it" } ?: "" },
                shape = RoundedCornerShape(24.dp)) { Text("Open GM camera only") }
            if (status.phase.isNotBlank()) Text(status.phase, fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
            if (message.isNotBlank()) Text(message, fontSize = 16.sp, color = MaterialTheme.colorScheme.tertiary)
            if (status.verdict.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(status.verdict, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                SendToPhoneRow(label = "Send results") {
                    status.files.filter { it.exists() && it.length() < 200L * 1024 * 1024 }.associate { it.name to it.readBytes() }
                }
                Text(status.report, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
        Column(Modifier.weight(0.55f).fillMaxHeight()) {
            val bmp = preview
            if (bmp != null) {
                Image(bmp.asImageBitmap(), contentDescription = "Captured frame",
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)))
                Text("Clearest captured frame", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Spacer(Modifier.width(1.dp))
            }
        }
    }
}
