package com.openautolink.app.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GMeterTest {

    @Test fun nothingIsReportedUntilZeroed() {
        val g = GMeter()
        g.onSample(3f, 9.8f, 1f, alpha = 1.0)
        assertFalse(g.isZeroed)
        assertEquals(0.0, g.lateralG, 0.0)
    }

    @Test fun zeroRemovesGravityAndMountingTilt() {
        val g = GMeter()
        // Screen tilted back: gravity splits between y and z.
        g.onSample(0f, 9.0f, 3.9f, alpha = 1.0)
        g.zero()
        g.onSample(0f, 9.0f, 3.9f, alpha = 1.0)
        assertEquals(0.0, g.lateralG, 1e-6)
        assertEquals(0.0, g.longitudinalG, 1e-6)
        // Hard braking reads rearward (+z, toward the driver), while turning right (+x).
        g.onSample(4.9f, 9.0f, 3.9f + 7.85f, alpha = 1.0)
        assertEquals(0.5, g.lateralG, 0.01)
        assertEquals(-0.8, g.longitudinalG, 0.01)
        assertEquals(0.8, g.peakBrake, 0.01)
        assertEquals(0.5, g.peakRight, 0.01)
        assertTrue(g.isZeroed)
    }

    @Test fun invertFlagsFlipSigns() {
        val (lat, lon) = GMeter.toG(9.80665f, -9.80665f, invertLat = true, invertLon = true)
        // Raw: lat +1, lon +1 (dz = -g is forward). Both flipped.
        assertEquals(-1.0, lat, 1e-6)
        assertEquals(-1.0, lon, 1e-6)
    }
}
