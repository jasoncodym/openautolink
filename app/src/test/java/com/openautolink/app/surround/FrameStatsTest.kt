package com.openautolink.app.surround

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameStatsTest {

    private fun frame(w: Int, h: Int, pixel: (x: Int, y: Int) -> Int) =
        IntArray(w * h) { i -> pixel(i % w, i / w) }

    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    @Test fun blackFrameIsNotVideo() {
        val s = FrameStats.of(frame(200, 100) { _, _ -> grey(0) }, 200, 100)
        assertEquals(0.0, s.nonBlackFraction, 0.0)
        assertFalse(s.looksLikeVideo)
    }

    @Test fun flatGreyIsNotVideo() {
        val s = FrameStats.of(frame(200, 100) { _, _ -> grey(128) }, 200, 100)
        assertEquals(1.0, s.nonBlackFraction, 0.0)
        assertEquals(0.0, s.lumaStdDev, 1e-6)
        assertFalse(s.looksLikeVideo)
    }

    @Test fun texturedFrameLooksLikeVideo() {
        val s = FrameStats.of(frame(200, 100) { x, y -> grey(40 + ((x * 7 + y * 13) % 180)) }, 200, 100)
        assertTrue(s.looksLikeVideo)
    }

    @Test fun onlyTheCentreCounts() {
        // Bright UI border around a black centre (GM chrome around a protected video surface).
        val s = FrameStats.of(frame(200, 100) { x, y ->
            if (x < 50 || x >= 150 || y < 25 || y >= 75) grey(200) else grey(0)
        }, 200, 100, centreFraction = 0.4)
        assertEquals(0.0, s.nonBlackFraction, 0.0)
    }
}
