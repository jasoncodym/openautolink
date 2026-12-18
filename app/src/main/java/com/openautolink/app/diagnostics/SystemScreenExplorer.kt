package com.openautolink.app.diagnostics

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.util.Log
import java.io.File

/**
 * Fork addition: finds factory (GM / Acura / Honda) screens that are installed on the head
 * unit but hidden from its menus, and opens one when the user taps it.
 *
 * Read-only except [launch], which only starts the activity the user picked. It never writes
 * vehicle properties, settings or component state. Hidden packages that are disabled or
 * uninstalled for the user are reported, but cannot be enabled from here (that needs ADB).
 */
object SystemScreenExplorer {

    private const val TAG = "OalScreenExplorer"

    const val DEFAULT_PACKAGE_FILTER =
        "gm|acura|honda|cadillac|chevrolet|buick|harman|camera|record|road|vehicle|drive|perf"

    /** Words that suggest the screens we are looking for (off-road, surround-view recorder, ...). */
    private val INTEREST = Regex(
        "off.?road|terrain|record|svr|dashcam|surround|camera|pitch|incline|trail|perf|drive.?mode|track",
        RegexOption.IGNORE_CASE,
    )

    data class ActivityEntry(
        val className: String,
        val label: String?,
        val exported: Boolean,
        val enabled: Boolean,
        val permission: String?,
        val permissionGranted: Boolean,
        val interesting: Boolean,
    ) {
        val blockReason: String? get() = blockReason(exported, enabled, permission, permissionGranted)
        val launchable: Boolean get() = blockReason == null
    }

    data class PackageEntry(
        val packageName: String,
        val label: String,
        val versionName: String?,
        val installed: Boolean,
        val enabled: Boolean,
        val system: Boolean,
        val launcherClass: String?,
        val activities: List<ActivityEntry>,
        val interesting: Boolean,
        val error: String? = null,
    ) {
        val launchableCount: Int get() = activities.count { it.launchable }
    }

    data class ScanResult(
        val timestampMs: Long,
        val filter: String,
        val visibleTotal: Int,
        val packages: List<PackageEntry>,
        val reportPath: String?,
        val error: String?,
    )

    // ── Pure helpers (unit-tested) ──────────────────────────────────

    /** Null means "match everything"; an invalid pattern falls back to a literal match. */
    fun compileFilter(text: String): Regex? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return runCatching { Regex(t, RegexOption.IGNORE_CASE) }
            .getOrElse { Regex(Regex.escape(t), RegexOption.IGNORE_CASE) }
    }

    fun matchesFilter(packageName: String, label: String, filter: Regex?): Boolean =
        filter == null || filter.containsMatchIn(packageName) || filter.containsMatchIn(label)

    fun isInteresting(vararg text: String?): Boolean =
        text.any { it != null && INTEREST.containsMatchIn(it) }

    fun blockReason(exported: Boolean, enabled: Boolean, permission: String?, permissionGranted: Boolean): String? =
        when {
            !enabled -> "disabled"
            !exported -> "private (not exported)"
            permission != null && !permissionGranted -> "needs ${permission.substringAfterLast('.')}"
            else -> null
        }

    /** Accepts "com.pkg/.Cls", "com.pkg/com.pkg.Cls", or a separate package + ".Cls". */
    fun resolveComponent(packageName: String, className: String): Pair<String, String>? {
        var pkg = packageName.trim()
        var cls = className.trim()
        if (cls.isEmpty() && pkg.contains('/')) {
            cls = pkg.substringAfter('/')
            pkg = pkg.substringBefore('/')
        }
        if (pkg.isEmpty() || cls.isEmpty()) return null
        if (cls.startsWith(".")) cls = pkg + cls
        return pkg to cls
    }

    // ── Scan ────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    fun scan(context: Context, filterText: String): ScanResult {
        val pm = context.packageManager
        val filter = compileFilter(filterText)
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        return try {
            val all = pm.getInstalledPackages(flags)
            val packages = all.asSequence()
                .filter { it.packageName != context.packageName }
                .filter { matchesFilter(it.packageName, appLabel(pm, it.applicationInfo), filter) }
                .map { describePackage(context, pm, it.packageName, flags) }
                .sortedWith(compareByDescending<PackageEntry> { it.interesting }.thenBy { it.packageName })
                .toList()
            val result = ScanResult(System.currentTimeMillis(), filterText, all.size, packages, null, null)
            val path = writeReport(context, result)
            result.copy(reportPath = path)
        } catch (e: Exception) {
            Log.w(TAG, "scan failed", e)
            ScanResult(System.currentTimeMillis(), filterText, 0, emptyList(), null, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun describePackage(context: Context, pm: PackageManager, packageName: String, baseFlags: Int): PackageEntry {
        val info: PackageInfo = try {
            pm.getPackageInfo(packageName, baseFlags or PackageManager.GET_ACTIVITIES)
        } catch (e: Exception) {
            return PackageEntry(packageName, packageName, null, false, false, false, null, emptyList(),
                isInteresting(packageName), "${e.javaClass.simpleName}: ${e.message}")
        }
        val app = info.applicationInfo
        val label = appLabel(pm, app)
        val appEnabled = app?.enabled ?: false
        val installed = app != null && (app.flags and ApplicationInfo.FLAG_INSTALLED) != 0
        val activities = (info.activities ?: emptyArray()).map { a ->
            val component = ComponentName(packageName, a.name)
            val state = runCatching { pm.getComponentEnabledSetting(component) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            val enabled = installed && appEnabled && when (state) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> a.enabled
                else -> false
            }
            val aLabel = runCatching { a.loadLabel(pm).toString() }.getOrNull()?.takeIf { it != label }
            val perm = a.permission
            ActivityEntry(
                className = a.name,
                label = aLabel,
                exported = a.exported,
                enabled = enabled,
                permission = perm,
                permissionGranted = perm == null ||
                    context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED,
                interesting = isInteresting(a.name, aLabel),
            )
        }.sortedWith(
            compareByDescending<ActivityEntry> { it.interesting }
                .thenByDescending { it.launchable }
                .thenBy { it.className },
        )
        return PackageEntry(
            packageName = packageName,
            label = label,
            versionName = info.versionName,
            installed = installed,
            enabled = appEnabled,
            system = app != null && (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            launcherClass = runCatching { pm.getLaunchIntentForPackage(packageName)?.component?.className }.getOrNull(),
            activities = activities,
            interesting = isInteresting(packageName, label) || activities.any { it.interesting },
        )
    }

    private fun appLabel(pm: PackageManager, app: ApplicationInfo?): String =
        app?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: ""

    // ── Launch ──────────────────────────────────────────────────────

    /** Starts exactly the named activity. Returns a one-line human-readable outcome. */
    fun launch(context: Context, packageName: String, className: String): String {
        val (pkg, cls) = resolveComponent(packageName, className)
            ?: return "✗ Enter a package and an activity class"
        val component = ComponentName(pkg, cls)
        return try {
            val intent = Intent(Intent.ACTION_MAIN)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Log.i(TAG, "launched ${component.flattenToShortString()}")
            "✓ Started ${component.flattenToShortString()}"
        } catch (e: Exception) {
            Log.w(TAG, "launch ${component.flattenToShortString()} failed", e)
            "✗ ${component.flattenToShortString()}: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    // ── Report ──────────────────────────────────────────────────────

    fun formatReport(result: ScanResult): String = buildString {
        appendLine("OpenAutoLink system screen explorer")
        appendLine("time=${result.timestampMs} filter=\"${result.filter}\" visible=${result.visibleTotal} matched=${result.packages.size}")
        result.error?.let { appendLine("error=$it") }
        result.packages.forEach { p ->
            appendLine()
            appendLine(
                "${if (p.interesting) "* " else ""}${p.packageName} \"${p.label}\" v=${p.versionName} " +
                    "installed=${p.installed} enabled=${p.enabled} system=${p.system} launcher=${p.launcherClass}",
            )
            p.error?.let { appendLine("  error=$it") }
            p.activities.forEach { a ->
                appendLine(
                    "  ${if (a.interesting) "*" else " "} ${if (a.launchable) "OPEN" else "----"} ${a.className}" +
                        (a.label?.let { " \"$it\"" } ?: "") +
                        (a.blockReason?.let { " [$it]" } ?: "") +
                        (a.permission?.let { " perm=$it" } ?: ""),
                )
            }
        }
    }

    /** Saved to the app's external files dir, so it can be fetched with `adb pull` if ADB ever works. */
    private fun writeReport(context: Context, result: ScanResult): String? = runCatching {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(dir, "screen-explorer.txt")
        val text = formatReport(result)
        file.writeText(text)
        text.lineSequence().chunked(40).forEach { Log.i(TAG, it.joinToString("\n")) }
        file.absolutePath
    }.getOrNull()
}
