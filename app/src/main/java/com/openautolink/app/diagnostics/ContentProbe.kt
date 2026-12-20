package com.openautolink.app.diagnostics

import android.content.Context
import android.database.Cursor
import android.net.Uri

/**
 * Fork addition: read-only viewer for factory content providers on the head unit.
 * Only ever calls ContentResolver.query/getType: it never inserts, updates or deletes.
 * Each provider's package must be listed in the manifest's <queries> to be visible.
 */
object ContentProbe {
    data class Preset(val label: String, val uri: String)

    val PRESETS = listOf(
        Preset("GM device DB: devices", "content://com.gm.ddb_contentprovider/devices"),
        Preset("GM device DB: properties", "content://com.gm.ddb_contentprovider/property"),
        Preset("GM device DB: VCA devices", "content://com.gm.ddb_contentprovider/vca_devices"),
        Preset("Theme manager", "content://com.gm.theme/"),
        Preset("Theme manager tasks", "content://com.gm.theme/task/"),
        Preset("Favorites", "content://com.gm.favoritesprovider/"),
        Preset("GM media", "content://gm.media.provider"),
        Preset("GM analytics", "content://com.gm.analytics.provider/"),
        Preset("HMI analytics", "content://com.gm.hmianalytics.db.DbContentProvider"),
        Preset("App client", "content://com.gm.aapclient.contentprovider/"),
        // GM app-store (AAP) updater provider: exported, no caller check. Read-only probe of its 13 tables.
        Preset("AAP: app state", "content://com.gm.aapupdater.contentprovider/APPSTATETABLE"),
        Preset("AAP: new apps", "content://com.gm.aapupdater.contentprovider/NEWAPPSTABLE"),
        Preset("AAP: app details", "content://com.gm.aapupdater.contentprovider/APP_DETAILS"),
        Preset("AAP: app history", "content://com.gm.aapupdater.contentprovider/APP_HISTORY"),
        Preset("AAP: app consent", "content://com.gm.aapupdater.contentprovider/APP_CONSENT"),
        Preset("AAP: bundle details", "content://com.gm.aapupdater.contentprovider/BUNDLE_DETAILS"),
        Preset("AAP: bundle cache", "content://com.gm.aapupdater.contentprovider/BUNDLE_CACHE"),
        Preset("AAP: system details", "content://com.gm.aapupdater.contentprovider/SYSTEM_DETAILS"),
        Preset("AAP: consent", "content://com.gm.aapupdater.contentprovider/CONSENTTABLE"),
        Preset("AAP: initial sync", "content://com.gm.aapupdater.contentprovider/INITIALSYNCTABLE"),
        Preset("AAP: recon", "content://com.gm.aapupdater.contentprovider/RECON_TABLE"),
        Preset("AAP: recon ack", "content://com.gm.aapupdater.contentprovider/RECON_ACK"),
        Preset("AAP: garage mode", "content://com.gm.aapupdater.contentprovider/GARAGEMODETABLE"),
        Preset("Performance history", "content://com.gm.performance.HistoryProvider/"),
        Preset("Energy graph", "content://com.gm.vehicleinfo.EnergyEfficiencyGraphProvider/"),
        Preset("Maps energy model", "content://gm_maps_energy/model"),
        Preset("Maps energy forecast", "content://gm_maps_energy/forecast"),
        Preset("Maps vehicle profile", "content://google_maps_vehicle_profile/content"),
    )

    const val MAX_ROWS = 40
    private const val MAX_VALUE = 160

    /** Queries one URI and returns a plain-text report. Never throws. */
    fun query(context: Context, uriText: String, maxRows: Int = MAX_ROWS): String {
        val text = uriText.trim()
        if (!text.startsWith("content://")) return "✗ $text: address must start with content://\n"
        val uri = Uri.parse(text)
        val sb = StringBuilder("── $text\n")
        val resolver = context.contentResolver
        runCatching { resolver.getType(uri) }.onSuccess { if (it != null) sb.append("type: ").append(it).append('\n') }
        val cursor: Cursor? = try {
            resolver.query(uri, null, null, null, null)
        } catch (e: Exception) {
            return sb.append("✗ ").append(e.javaClass.simpleName).append(": ").append(e.message).append('\n').toString()
        }
        if (cursor == null) return sb.append("✗ no result (provider not visible, or nothing at this address)\n").toString()
        cursor.use { c ->
            sb.append("rows: ").append(c.count).append("  columns: ").append(c.columnNames.joinToString(", ")).append('\n')
            var n = 0
            while (n < maxRows && runCatching { c.moveToNext() }.getOrDefault(false)) {
                sb.append("#").append(n).append(' ')
                for (i in 0 until c.columnCount) {
                    sb.append(c.getColumnName(i)).append('=').append(cell(c, i)).append("; ")
                }
                sb.append('\n')
                n++
            }
            if (c.count > maxRows) sb.append("… ").append(c.count - maxRows).append(" more rows\n")
        }
        return sb.toString()
    }

    fun queryAll(context: Context): String = buildString {
        append("Content probe, ").append(java.util.Date()).append('\n')
        PRESETS.forEach { append(query(context, it.uri)).append('\n') }
    }

    internal fun cell(c: Cursor, i: Int): String = runCatching {
        when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> "null"
            Cursor.FIELD_TYPE_BLOB -> "<blob ${c.getBlob(i)?.size ?: 0} bytes>"
            else -> truncate(c.getString(i) ?: "null")
        }
    }.getOrElse { "<${it.javaClass.simpleName}>" }

    internal fun truncate(s: String): String =
        if (s.length <= MAX_VALUE) s.replace('\n', ' ') else s.substring(0, MAX_VALUE).replace('\n', ' ') + "…"
}
