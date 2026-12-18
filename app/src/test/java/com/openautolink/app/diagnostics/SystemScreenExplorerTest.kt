package com.openautolink.app.diagnostics

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class SystemScreenExplorerTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    // ── pure helpers ──

    @Test fun emptyFilterMatchesEverything() {
        assertNull(SystemScreenExplorer.compileFilter("  "))
        assertTrue(SystemScreenExplorer.matchesFilter("com.example", "Example", null))
    }

    @Test fun filterIsCaseInsensitiveRegexOnPackageOrLabel() {
        val f = SystemScreenExplorer.compileFilter("gm|acura")
        assertTrue(SystemScreenExplorer.matchesFilter("com.GM.hmi.settings", "", f))
        assertTrue(SystemScreenExplorer.matchesFilter("com.example", "Acura Camera", f))
        assertFalse(SystemScreenExplorer.matchesFilter("com.example", "Example", f))
    }

    @Test fun invalidRegexFallsBackToLiteral() {
        val f = SystemScreenExplorer.compileFilter("off(road")
        assertNotNull(f)
        assertTrue(SystemScreenExplorer.matchesFilter("x.off(road", "", f))
    }

    @Test fun interestingNames() {
        assertTrue(SystemScreenExplorer.isInteresting("com.gm.offroad.OffRoadActivity"))
        assertTrue(SystemScreenExplorer.isInteresting(null, "Surround Vision Recorder"))
        assertTrue(SystemScreenExplorer.isInteresting("com.gm.hmi.drive_mode"))
        assertFalse(SystemScreenExplorer.isInteresting("com.gm.hmi.radio.RadioActivity", null))
    }

    @Test fun blockReasons() {
        assertNull(SystemScreenExplorer.blockReason(exported = true, enabled = true, permission = null, permissionGranted = true))
        assertEquals("disabled", SystemScreenExplorer.blockReason(true, false, null, true))
        assertEquals("private (not exported)", SystemScreenExplorer.blockReason(false, true, null, true))
        assertEquals("needs CAMERA_ACCESS", SystemScreenExplorer.blockReason(true, true, "gm.permission.CAMERA_ACCESS", false))
    }

    @Test fun resolveComponentForms() {
        assertEquals("com.gm.a" to "com.gm.a.Main", SystemScreenExplorer.resolveComponent("com.gm.a", ".Main"))
        assertEquals("com.gm.a" to "com.gm.a.Main", SystemScreenExplorer.resolveComponent("com.gm.a/.Main", ""))
        assertEquals("com.gm.a" to "x.y.Z", SystemScreenExplorer.resolveComponent(" com.gm.a ", " x.y.Z "))
        assertNull(SystemScreenExplorer.resolveComponent("com.gm.a", ""))
        assertNull(SystemScreenExplorer.resolveComponent("", ".Main"))
    }

    // ── scan + launch against a fake package manager ──

    private fun install(pkg: String, label: String, vararg activities: Triple<String, Boolean, String?>) {
        val ai = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            flags = ApplicationInfo.FLAG_INSTALLED or ApplicationInfo.FLAG_SYSTEM
            enabled = true
        }
        val info = PackageInfo().apply {
            packageName = pkg
            versionName = "1.0"
            applicationInfo = ai
            this.activities = activities.map { (cls, exported, perm) ->
                ActivityInfo().apply {
                    name = cls
                    packageName = pkg
                    applicationInfo = ai
                    this.exported = exported
                    permission = perm
                    enabled = true
                }
            }.toTypedArray()
        }
        shadowOf(app.packageManager).installPackage(info)
    }

    @Test fun scanFindsFilteredPackagesAndRanksLikelyMatchesFirst() {
        install("com.gm.hmi.radio", "Radio", Triple("com.gm.hmi.radio.RadioActivity", true, null))
        install(
            "com.gm.offroad", "Off-Road",
            Triple("com.gm.offroad.MainActivity", true, null),
            Triple("com.gm.offroad.InternalActivity", false, null),
            Triple("com.gm.offroad.PitchRollActivity", true, "gm.permission.VEHICLE_DYNAMICS"),
        )
        install("com.example.other", "Other", Triple("com.example.other.Main", true, null))

        val res = SystemScreenExplorer.scan(app, "gm")

        assertNull(res.error)
        assertEquals(listOf("com.gm.offroad", "com.gm.hmi.radio"), res.packages.map { it.packageName })
        val offroad = res.packages.first()
        assertTrue(offroad.interesting)
        assertEquals(1, offroad.launchableCount)
        val pitch = offroad.activities.first { it.className.endsWith("PitchRollActivity") }
        assertEquals("needs VEHICLE_DYNAMICS", pitch.blockReason)
        val internal = offroad.activities.first { it.className.endsWith("InternalActivity") }
        assertEquals("private (not exported)", internal.blockReason)
        assertTrue(SystemScreenExplorer.formatReport(res).contains("OPEN com.gm.offroad.MainActivity"))
    }

    @Test fun disabledComponentIsReportedAsDisabled() {
        install("com.gm.svr", "Surround Vision Recorder", Triple("com.gm.svr.RecorderActivity", true, null))
        app.packageManager.setComponentEnabledSetting(
            ComponentName("com.gm.svr", "com.gm.svr.RecorderActivity"),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            0,
        )
        val entry = SystemScreenExplorer.scan(app, "svr").packages.single()
        assertEquals("disabled", entry.activities.single().blockReason)
    }

    @Test fun launchStartsExactlyTheChosenActivity() {
        val msg = SystemScreenExplorer.launch(app, "com.gm.offroad", ".MainActivity")
        assertTrue(msg, msg.startsWith("✓"))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(ComponentName("com.gm.offroad", "com.gm.offroad.MainActivity"), started.component)
    }

    @Test fun launchRejectsBlankInput() {
        assertTrue(SystemScreenExplorer.launch(app, "", "").startsWith("✗"))
    }
}
