package com.openautolink.app.diagnostics

import android.content.Context
import android.content.Intent
import android.provider.Settings
import java.util.concurrent.TimeUnit

/**
 * Fork addition: owner-run experiment on GM head units.
 *
 * GM's projection service (com.gm.domain.server.diag, RemoteDeviceServiceWrapper) remembers
 * whether its ADB-over-USB-bridge feature was last on, in a preference it updates from the
 * SAVE_ADB_PERSISTENCE broadcast. This sends that one broadcast with "true" or "false" and
 * shows the related read-only status values, so the owner can see whether GM's own code
 * then brings ADB up. It sends nothing else.
 */
object AdbFlagExperiment {
    const val ACTION = "com.gm.server.screenprojection.RemoteDeviceService.intent.action.SAVE_ADB_PERSISTENCE"
    const val EXTRA_LAST_ADB_STATUS = "LAST_ADB_STATUS"

    /** Read-only system properties worth watching before and after. */
    val WATCHED_PROPS = listOf(
        "vendor.gm.adb.status",
        "init.svc.adbd",
        "sys.usb.config",
        "persist.sys.usb.config",
        "sys.usb.state",
        "sys.usb.controller",
        "vendor.usb.controller",
        "sys.usb.adb.disabled",
        "persist.adb.tcp.port",
        "service.adb.tcp.port",
        "vendor.gm.test.adb",
    )

    fun buildIntent(on: Boolean): Intent =
        Intent(ACTION).putExtra(EXTRA_LAST_ADB_STATUS, if (on) "true" else "false")

    fun send(context: Context, on: Boolean): String {
        return try {
            context.sendBroadcast(buildIntent(on))
            OalLog.i("AdbFlag", "Sent SAVE_ADB_PERSISTENCE $EXTRA_LAST_ADB_STATUS=$on")
            "Sent: GM ADB flag ${if (on) "ON" else "OFF"} at ${java.util.Date()}"
        } catch (e: Exception) {
            "✗ Could not send: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    fun status(context: Context): String = buildString {
        append("Status at ").append(java.util.Date()).append('\n')
        val cr = context.contentResolver
        fun global(name: String) = runCatching { Settings.Global.getString(cr, name) ?: "unset" }.getOrElse { "unreadable" }
        append("settings adb_enabled = ").append(global("adb_enabled")).append('\n')
        append("settings development_settings_enabled = ").append(global("development_settings_enabled")).append('\n')
        val props = readProps()
        WATCHED_PROPS.forEach { k -> append(k).append(" = ").append(props[k] ?: "unset").append('\n') }
    }

    private fun readProps(): Map<String, String> = runCatching {
        val p = ProcessBuilder("getprop").redirectErrorStream(true).start()
        p.outputStream.close()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor(10, TimeUnit.SECONDS)
        parseGetprop(text)
    }.getOrDefault(emptyMap())

    /** Parses lines like "[key]: [value]". */
    internal fun parseGetprop(text: String): Map<String, String> {
        val re = Regex("""^\[([^\]]+)\]: \[(.*)\]$""")
        return text.lineSequence().mapNotNull { re.find(it.trim())?.destructured?.let { (k, v) -> k to v } }.toMap()
    }
}
