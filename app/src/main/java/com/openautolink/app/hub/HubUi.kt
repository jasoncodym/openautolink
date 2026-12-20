package com.openautolink.app.hub

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.openautolink.app.diagnostics.SystemDumpHolder
import com.openautolink.app.diagnostics.SystemDumpServer
import com.openautolink.app.surround.SurroundCapture
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Fork addition: OAL Hub pages. Kept in its own package so upstream merges stay clean. */
@Composable
internal fun HubRoot(requestedPage: String?, onPageConsumed: () -> Unit) {
    var page by rememberSaveable { mutableStateOf("home") }
    LaunchedEffect(requestedPage) {
        if (requestedPage != null) {
            page = requestedPage
            onPageConsumed()
        }
    }
    BackHandler(enabled = page != "home") { page = "home" }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (page) {
            "track" -> HubPage("Track", onBack = { page = "home" }) { TrackPage() }
            "surround" -> HubPage("Surround capture", onBack = { page = "home" }) { SurroundPage() }
            "apps" -> HubPage("Apps", onBack = { page = "home" }) { AppsPage() }
            else -> HomePage(onOpen = { page = it })
        }
    }
}

@Composable
private fun HubPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onBack, shape = RoundedCornerShape(20.dp)) { Text("‹  Home", fontSize = 18.sp) }
            Spacer(Modifier.width(20.dp))
            Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxSize()) { content() }
    }
}

private data class HubAction(val key: String, val title: String, val subtitle: String, val hero: Boolean = false)

@Composable
private fun HomePage(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val actions = listOf(
        HubAction("aa", "Android Auto", "Fullscreen projection", hero = true),
        HubAction("track", "Track", "Lap timer · g-meter"),
        HubAction("surround", "Surround", "Capture the camera view"),
        HubAction("camera", "Cameras", "GM camera view"),
        HubAction("apps", "Apps", "Everything installed"),
    )
    Row(Modifier.fillMaxSize().padding(28.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(0.34f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
            Text(SimpleDateFormat("h:mm", Locale.getDefault()).format(Date(now)),
                fontSize = 96.sp, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onBackground)
            Text(SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date(now)),
                style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(0.66f).fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(actions, key = { it.key }) { action ->
                HubTile(action) {
                    message = ""
                    when (action.key) {
                        "aa" -> runCatching {
                            context.startActivity(Intent().setClassName(context.packageName, "com.openautolink.app.MainActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure { message = "Couldn't open Android Auto: ${it.message}" }
                        "camera" -> SurroundCapture.openGmCamera(context)?.let { message = "GM camera: $it" }
                        else -> onOpen(action.key)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HubTile(action: HubAction, onClick: () -> Unit) {
    val container = if (action.hero) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val onContainer = if (action.hero) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(if (action.hero) 40.dp else 32.dp),
        color = container,
        modifier = Modifier.fillMaxWidth().aspectRatio(1.7f),
    ) {
        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.Bottom) {
            Spacer(Modifier.weight(1f))
            Text(action.title, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = onContainer)
            Text(action.subtitle, fontSize = 18.sp, color = onContainer.copy(alpha = 0.75f))
        }
    }
}

private data class AppEntry(val label: String, val packageName: String, val className: String, val icon: Bitmap?)

@Composable
private fun AppsPage() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<AppEntry>?>(null) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { loadApps(context) } }
    Column {
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
        val list = apps
        if (list == null) {
            Text("Loading…", style = MaterialTheme.typography.titleLarge)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(list, key = { it.packageName + "/" + it.className }) { app ->
                    Column(
                        Modifier.clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                                        .setClassName(app.packageName, app.className).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }.onFailure { message = "${app.label}: ${it.message}" }
                            }
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (app.icon != null) Image(app.icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp))
                        else Box(Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary))
                        Spacer(Modifier.height(8.dp))
                        Text(app.label, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION") // ResolveInfoFlags needs API 33; OAL supports 32
private fun loadApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .filter { it.activityInfo.packageName != context.packageName || it.activityInfo.name.endsWith("LauncherStandardIcon") }
        .map { ri ->
            val icon = runCatching { ri.loadIcon(pm).toBitmap(128, 128) }.getOrNull()
            AppEntry(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, ri.activityInfo.name, icon)
        }
        .sortedBy { it.label.lowercase(Locale.getDefault()) }
}

/** Phone address + Send button, shared with the Debug tab's System Dump listener settings. */
@Composable
internal fun SendToPhoneRow(label: String = "Send to phone", files: () -> Map<String, ByteArray>) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(SystemDumpHolder.lastHost) }
    var port by remember { mutableStateOf(SystemDumpHolder.lastPort) }
    var status by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(host, { host = it; SystemDumpHolder.lastHost = it }, label = { Text("Phone IP") },
            singleLine = true, modifier = Modifier.width(200.dp))
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(port, { port = it; SystemDumpHolder.lastPort = it }, label = { Text("Port") },
            singleLine = true, modifier = Modifier.width(110.dp))
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = {
            val p = port.trim().toIntOrNull() ?: 0
            if (host.isBlank() || p !in 1..65535) { status = "Enter the phone's IP and port."; return@TextButton }
            scope.launch {
                status = "Sending…"
                status = withContext(Dispatchers.IO) {
                    runCatching {
                        val payload = files()
                        if (payload.isEmpty()) return@runCatching "Nothing to send yet."
                        SystemDumpServer(context).pushTo(host.trim(), p, extras = payload, extrasOnly = true) { }
                        "Sent ${payload.size} file(s)."
                    }.getOrElse { "Send failed: ${it.message}" }
                }
            }
        }) { Text(label, fontSize = 16.sp) }
    }
    if (status.isNotBlank()) Text(status, color = Color(0xFF9E9E9E), fontSize = 14.sp)
}
