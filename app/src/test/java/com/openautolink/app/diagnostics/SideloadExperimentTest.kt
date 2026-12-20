package com.openautolink.app.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class SideloadExperimentTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun targetsAreWellFormed() {
        assertTrue(SideloadExperiment.TARGETS.isNotEmpty())
        SideloadExperiment.TARGETS.forEach { t ->
            assertTrue(t.pkg, t.pkg.startsWith("com.gm."))
            assertTrue(t.apkPath, t.apkPath.startsWith("/system/") && t.apkPath.endsWith(".apk"))
            assertTrue(t.label, t.label.isNotBlank())
        }
        // Off-Road and Themes are the headline targets.
        assertTrue(SideloadExperiment.TARGETS.any { it.pkg == "com.gm.offroad" })
        assertTrue(SideloadExperiment.TARGETS.any { it.pkg == "com.gm.gmthemes" })
    }

    @Test fun capabilityNeverThrowsAndReportsEachTarget() {
        val out = SideloadExperiment.capability(app)
        assertTrue(out.contains("canRequestPackageInstalls"))
        assertTrue(out.contains("unknown-sources"))
        SideloadExperiment.TARGETS.forEach { t -> assertTrue(t.label, out.contains(t.label)) }
    }

    @Test fun attemptInstallOnUnreadableApkReportsFailureNotCrash() {
        var msg: String? = null
        SideloadExperiment.setListener { msg = it }
        // /system paths are not readable on the JVM host, so this exercises the guard.
        SideloadExperiment.attemptInstall(app, SideloadExperiment.TARGETS.first())
        SideloadExperiment.setListener(null)
        assertTrue(msg ?: "", (msg ?: "").startsWith("\u2717"))
    }

    @Test fun appsSettingsIntentTargetsFactoryAppsScreen() {
        val plain = SideloadExperiment.appsSettingsIntent(plain = true)
        assertEquals(null, plain.action)
        assertEquals("com.android.car.developeroptions", plain.component?.packageName)
        assertEquals("com.android.settings.Settings\$AppDashboardActivity", plain.component?.className)
        assertTrue(plain.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(android.content.Intent.ACTION_MAIN, SideloadExperiment.appsSettingsIntent(plain = false).action)
    }

    @Test fun statusActionConstantStable() {
        assertEquals("com.openautolink.app.SIDELOAD_STATUS", SideloadExperiment.STATUS_ACTION)
    }
}
