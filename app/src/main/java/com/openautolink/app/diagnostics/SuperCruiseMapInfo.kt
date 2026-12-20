package com.openautolink.app.diagnostics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Fork addition: read-only lookup of the hands-free driving module's HD map version and
 * software version, the same "module info" request the head unit's navigation service
 * makes on the vehicle's internal network. GET only; nothing is ever sent to the module
 * beyond the query. Each distinct answer is kept with the date it was first seen, so map
 * or software updates show up as new history entries.
 */
object SuperCruiseMapInfo {
    const val DEFAULT_SERVER = "http://172.16.4.14:65521"
    const val PATH = "/protocol/navmapandroute/mapdata"
    private val PROTOCOLS = listOf("2.0", "1.0")
    private const val PREFS = "oal_supercruise_map"
    private const val KEY_HISTORY = "history"
    private const val MAX_BODY = 8 * 1024

    data class Info(
        val mapVersion: String?,
        val softwareVersion: String?,
        val protocolVersion: String?,
        val routeLengthM: String?,
        val rawBody: String,
    )

    data class Result(val info: Info?, val attempts: List<String>)

    data class HistoryEntry(val firstSeen: String, val mapVersion: String, val softwareVersion: String)

    /** Pure: pull the fields out of the module's JSON reply. */
    fun parse(body: String): Info? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        fun str(key: String) = json.optString(key, "").takeIf { it.isNotEmpty() }
        return Info(
            mapVersion = str("HDMapVersion"),
            softwareVersion = str("ServerSWVersion"),
            protocolVersion = str("ProtocolVersion"),
            routeLengthM = str("RouteLength"),
            rawBody = body.take(MAX_BODY),
        )
    }

    /** Blocking; call off the main thread. */
    fun query(server: String = DEFAULT_SERVER, timeoutMs: Int = 2500): Result {
        val attempts = mutableListOf<String>()
        for (protocol in PROTOCOLS) {
            val url = "$server$PATH?nmr=$protocol"
            val outcome = runCatching {
                val conn = URL(url).openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "GET"
                    conn.connectTimeout = timeoutMs
                    conn.readTimeout = timeoutMs
                    conn.useCaches = false
                    conn.setRequestProperty("Connection", "close")
                    conn.setRequestProperty("Date", httpDate(Date()))
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.use { s -> s.readBytes().take(MAX_BODY).toByteArray().toString(Charsets.UTF_8) } ?: ""
                    code to body
                } finally {
                    conn.disconnect()
                }
            }
            outcome.onFailure { attempts += "$url -> ${it.javaClass.simpleName}: ${it.message}" }
            val (code, body) = outcome.getOrNull() ?: continue
            attempts += "$url -> HTTP $code (${body.length} bytes)"
            val info = parse(body)
            if (code in 200..299 && info != null) return Result(info, attempts)
        }
        return Result(null, attempts)
    }

    /** Adds an entry when the map or software version differs from the last one recorded. */
    fun recordIfChanged(context: Context, info: Info, now: Date = Date()): Boolean {
        val map = info.mapVersion ?: return false
        val sw = info.softwareVersion ?: ""
        val history = history(context)
        val last = history.lastOrNull()
        if (last != null && last.mapVersion == map && last.softwareVersion == sw) return false
        val updated = history + HistoryEntry(isoDate(now), map, sw)
        val arr = JSONArray()
        updated.takeLast(50).forEach {
            arr.put(JSONObject().put("firstSeen", it.firstSeen).put("map", it.mapVersion).put("sw", it.softwareVersion))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_HISTORY, arr.toString()).apply()
        return true
    }

    fun history(context: Context): List<HistoryEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HISTORY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            HistoryEntry(o.optString("firstSeen"), o.optString("map"), o.optString("sw"))
        }
    }

    /** Head-unit properties the navigation service uses as overrides (usually unreadable to apps). */
    fun systemProperties(): Map<String, String> {
        val names = listOf(
            "persist.sys.ac.hdmap.version",
            "persist.sys.ac.hdmap.server",
            "persist.sys.ac.adas.entitled",
        )
        val getter = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
        }.getOrNull()
        return names.associateWith { name ->
            getter?.let { g -> runCatching { g.invoke(null, name, "") as String }.getOrDefault("(denied)") } ?: "(unavailable)"
        }
    }

    fun report(context: Context): String = buildString {
        append("\n== Super Cruise HD map (read-only module query) ==\n")
        val result = query()
        result.attempts.forEach { append("  ").append(it).append('\n') }
        val info = result.info
        if (info == null) {
            append("  no answer from the module (blocked for this app, module asleep, or different address)\n")
        } else {
            append("  HD map version:   ").append(info.mapVersion ?: "?").append('\n')
            append("  module software:  ").append(info.softwareVersion ?: "?").append('\n')
            append("  protocol:         ").append(info.protocolVersion ?: "?").append('\n')
            append("  min route length: ").append(info.routeLengthM ?: "?").append(" m\n")
            append("  raw: ").append(info.rawBody.replace('\n', ' ').take(600)).append('\n')
            if (recordIfChanged(context, info)) append("  (new version recorded)\n")
        }
        systemProperties().forEach { (k, v) -> append("  ").append(k).append(" = ").append(v.ifEmpty { "(empty)" }).append('\n') }
        val history = history(context)
        if (history.isNotEmpty()) {
            append("  history (first seen -> map / software):\n")
            history.forEach { append("    ").append(it.firstSeen).append(" -> ").append(it.mapVersion).append(" / ").append(it.softwareVersion).append('\n') }
        }
    }

    private fun httpDate(d: Date): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.format(d)

    private fun isoDate(d: Date): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(d)
}
