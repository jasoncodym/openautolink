package com.openautolink.app.diagnostics

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * Fork addition: owner experiment to make GM's shipped-but-hidden packages visible in this
 * profile by installing the factory APK (already in /system, same signature) through the
 * normal PackageInstaller. No exploit, no system modification: it installs GM's own signed
 * APK into the owner's own user profile, and it can be uninstalled again.
 *
 * The open question on this head unit is whether the "install unknown apps" consent UI exists
 * (it appears stubbed). capability() reports that up front; attemptInstall() reports the exact
 * outcome.
 */
object SideloadExperiment {

    data class Target(val label: String, val pkg: String, val apkPath: String)

    /** GM packages present in /system but left uninstalled for the user. All are 0644 (world-readable). */
    val TARGETS = listOf(
        Target("Off-Road", "com.gm.offroad", "/system/app/GMOffRoad/GMOffRoad.apk"),
        Target("Themes", "com.gm.gmthemes", "/system/app/GMThemes/GMThemes.apk"),
        Target("Performance", "com.gm.performance", "/system/app/GMPerformance/GMPerformance.apk"),
        Target("Trailering", "com.gm.hmi.trailer", "/system/app/GMTrailer/GMTrailer.apk"),
        Target("Ambient Lighting", "com.gm.ambientlighting", "/system/app/GMAmbientLighting/GMAmbientLighting.apk"),
        Target("HVAC", "com.gm.hvac", "/system/app/GMHvac/GMHvac.apk"),
        Target("Passenger Controls", "com.gm.passengercontrols", "/system/app/GMPassengerControls/GMPassengerControls.apk"),
        Target("Auto Park Assist", "com.gm.hmi.apa", "/system/app/GMAPA/GMAPA.apk"),
    )

    const val STATUS_ACTION = "com.openautolink.app.SIDELOAD_STATUS"

    @Volatile private var listener: ((String) -> Unit)? = null
    fun setListener(l: ((String) -> Unit)?) { listener = l }

    /** The factory developer-options app carries the full Apps settings screen, left exported. */
    const val APPS_SETTINGS_PACKAGE = "com.android.car.developeroptions"
    const val APPS_SETTINGS_ACTIVITY = "com.android.settings.Settings\$AppDashboardActivity"

    /**
     * Builds the intent for the unit's own Apps settings screen, from which the owner can reach
     * Special app access > Install unknown apps. With [plain] the intent carries no action, which
     * keeps the settings app from treating it as a deep link and redirecting it.
     */
    fun appsSettingsIntent(plain: Boolean): Intent =
        (if (plain) Intent() else Intent(Intent.ACTION_MAIN))
            .setClassName(APPS_SETTINGS_PACKAGE, APPS_SETTINGS_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens the Apps settings screen; the owner flips the switch there by hand. */
    fun openAppsSettings(context: Context, plain: Boolean): String = try {
        context.startActivity(appsSettingsIntent(plain))
        "\u2713 Opened Apps settings. Go to Special app access \u2192 Install unknown apps \u2192 this app \u2192 Allow."
    } catch (e: Exception) {
        "\u2717 Could not open Apps settings: ${e.javaClass.simpleName}: ${e.message}"
    }
    private fun emit(s: String) { listener?.invoke(s) }

    /** Up-front read-only check of whether this install route is even possible on this unit. */
    fun capability(context: Context): String = buildString {
        append("Capability at ").append(java.util.Date()).append('\n')
        val pm = context.packageManager
        val canInstall = runCatching { pm.canRequestPackageInstalls() }.getOrDefault(false)
        append("canRequestPackageInstalls = ").append(canInstall).append('\n')

        // Is there a device-wide (not just GM's UI) restriction blocking unknown-source installs?
        runCatching {
            val um = context.getSystemService(Context.USER_SERVICE) as android.os.UserManager
            val restrictions = um.userRestrictions
            listOf(
                "no_install_unknown_sources" to android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
                "no_install_unknown_sources_globally" to android.os.UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY,
                "no_install_apps" to android.os.UserManager.DISALLOW_INSTALL_APPS,
            ).forEach { (label, key) ->
                append(label).append(" restriction set on this profile = ").append(restrictions.getBoolean(key)).append('\n')
            }
        }.onFailure { append("could not read user restrictions: ${it.javaClass.simpleName}: ${it.message}\n") }

        // Is the "install unknown apps" consent screen present, or stubbed away?
        val unknownSrc = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
        val resolvesUnknown = unknownSrc.resolveActivity(pm) != null
        append("unknown-sources settings screen present = ").append(resolvesUnknown)
        if (!resolvesUnknown) append("  <-- if false, grant UI is stubbed; install likely blocked")
        append('\n')

        // Is a package installer UI present at all?
        val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        append("ACTION_INSTALL_PACKAGE handler present = ")
            .append(installIntent.resolveActivity(pm) != null).append('\n')
        append('\n')

        TARGETS.forEach { t ->
            val f = File(t.apkPath)
            val installed = runCatching { pm.getPackageInfo(t.pkg, 0); true }.getOrDefault(false)
            append(t.label).append(" (").append(t.pkg).append("): ")
            append(if (installed) "ALREADY VISIBLE" else "hidden")
            append(", apk ").append(if (f.canRead()) "readable ${f.length()}B" else "UNREADABLE")
            append('\n')
        }
    }

    /** Attempt to install the factory APK for this profile. Result arrives via the status listener. */
    fun attemptInstall(context: Context, t: Target) {
        val f = File(t.apkPath)
        if (!f.canRead()) { emit("\u2717 cannot read ${t.apkPath}"); return }
        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(t.pkg)
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, f.length()).use { out ->
                    f.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val statusIntent = Intent(context, SideloadStatusReceiver::class.java).setAction(STATUS_ACTION)
                val flags = if (Build.VERSION.SDK_INT >= 31)
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                else PendingIntent.FLAG_UPDATE_CURRENT
                val pending = PendingIntent.getBroadcast(context, sessionId, statusIntent, flags)
                session.commit(pending.intentSender)
            }
            emit("Committed install session for ${t.pkg}; awaiting result\u2026")
        } catch (e: SecurityException) {
            emit("\u2717 SecurityException: ${e.message} (installer privilege refused)")
        } catch (e: Exception) {
            emit("\u2717 ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Receives the PackageInstaller result. Registered in the manifest (not exported). */
    class SideloadStatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm == null) {
                        emit("PENDING_USER_ACTION but no confirm intent provided \u2014 consent UI likely stubbed")
                    } else {
                        try {
                            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(confirm)
                            emit("Approve the install prompt on the car screen\u2026")
                        } catch (e: Exception) {
                            emit("\u2717 consent screen would not open: ${e.javaClass.simpleName} (stubbed on this unit)")
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> emit("\u2713 SUCCESS: $pkg is now installed for this profile")
                else -> emit("\u2717 install failed: status=$status ${msg ?: ""} ($pkg)")
            }
        }
    }
}
