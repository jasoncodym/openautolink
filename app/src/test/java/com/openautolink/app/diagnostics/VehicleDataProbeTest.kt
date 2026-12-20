package com.openautolink.app.diagnostics

import android.app.Application
import android.content.pm.PermissionInfo
import android.hardware.Sensor
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, manifest = Config.NONE, sdk = [32, 34])
class VehicleDataProbeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun levelUnitReadsZeroPitchAndRoll() {
        val (pitch, roll) = VehicleDataProbe.pitchRollDegrees(0f, 0f, 9.81f)
        assertEquals(0.0, pitch, 0.01)
        assertEquals(0.0, roll, 0.01)
    }

    @Test fun tiltAlongEachAxisShowsUpOnTheMatchingAngle() {
        val g = 9.81f
        val s45 = (g / Math.sqrt(2.0)).toFloat()
        val (pitch, roll0) = VehicleDataProbe.pitchRollDegrees(-s45, 0f, s45)
        assertEquals(45.0, pitch, 0.1)
        assertEquals(0.0, roll0, 0.1)
        val (pitch0, roll) = VehicleDataProbe.pitchRollDegrees(0f, s45, s45)
        assertEquals(0.0, pitch0, 0.1)
        assertEquals(45.0, roll, 0.1)
    }

    @Test fun protectionLevelsMatchTheCarsManifestEncoding() {
        // Values as read from the car's CarService manifest: 0x0 normal, 0x1 dangerous, 0x12 signature|privileged.
        assertEquals("normal", VehicleDataProbe.protectionName(0x0))
        assertEquals("dangerous", VehicleDataProbe.protectionName(0x1))
        assertEquals("signature|privileged", VehicleDataProbe.protectionName(0x12))
        assertTrue(VehicleDataProbe.obtainableByOrdinaryApp(PermissionInfo.PROTECTION_NORMAL))
        assertTrue(VehicleDataProbe.obtainableByOrdinaryApp(PermissionInfo.PROTECTION_DANGEROUS))
        assertFalse(VehicleDataProbe.obtainableByOrdinaryApp(0x12))
    }

    @Test fun sensorNamesCoverTheMotionTypes() {
        assertEquals("GRAVITY", VehicleDataProbe.sensorTypeName(Sensor.TYPE_GRAVITY))
        assertEquals("ACCELEROMETER", VehicleDataProbe.sensorTypeName(Sensor.TYPE_ACCELEROMETER))
        assertEquals("type=999", VehicleDataProbe.sensorTypeName(999))
    }

    @Test fun runNeverThrowsAndReportsEverySection() {
        val r = VehicleDataProbe.run(app, motionSampleMs = 50L)
        assertTrue(r.verdict.startsWith("Inclinometer:"))
        listOf("== Permissions ==", "== Sensors ==", "== Location ==", "== Car properties ==").forEach {
            assertTrue(it, r.text.contains(it))
        }
        VehicleDataProbe.PERMISSIONS.forEach { p -> assertTrue(p, r.text.contains(p.substringAfterLast('.'))) }
    }
}
