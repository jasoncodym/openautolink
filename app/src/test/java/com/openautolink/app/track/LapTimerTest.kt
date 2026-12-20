package com.openautolink.app.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LapTimerTest {

    // Gate at the origin, facing north (travel +y); line runs east-west, ±20 m.
    private val gate = Gate(XY(0.0, 0.0), headingDeg = 0.0, halfWidthM = 20.0)

    @Test fun forwardCrossingIsDetectedAtTheRightFraction() {
        val s = gate.crossing(XY(0.0, -10.0), XY(0.0, 30.0))
        assertNotNull(s)
        assertEquals(0.25, s!!, 1e-9)
    }

    @Test fun backwardOrWideOrMissingCrossingsAreIgnored() {
        assertNull("backwards", gate.crossing(XY(0.0, 10.0), XY(0.0, -10.0)))
        assertNull("outside the line width", gate.crossing(XY(50.0, -10.0), XY(50.0, 10.0)))
        assertNull("doesn't reach the line", gate.crossing(XY(0.0, -30.0), XY(0.0, -10.0)))
    }

    /** Drives a 400 m square loop (100 m sides) starting south of the gate, one fix per second. */
    private fun lapFixes(speedMps: Double, startMs: Long): List<Pair<XY, Long>> {
        val corners = listOf(XY(0.0, -50.0), XY(0.0, 50.0), XY(-100.0, 50.0), XY(-100.0, -50.0), XY(0.0, -50.0))
        val out = ArrayList<Pair<XY, Long>>()
        var t = startMs
        for (i in 0 until corners.size - 1) {
            val a = corners[i]; val b = corners[i + 1]
            val len = kotlin.math.hypot(b.x - a.x, b.y - a.y)
            val steps = (len / speedMps).toInt()
            for (k in 0 until steps) {
                val f = k.toDouble() / steps
                out += XY(a.x + f * (b.x - a.x), a.y + f * (b.y - a.y)) to t
                t += 1000
            }
        }
        return out
    }

    @Test fun lapsAreTimedFromInterpolatedCrossings() {
        val timer = LapTimer(gate, minLapMs = 10_000)
        val events = ArrayList<LapTimer.Event>()
        var t = 0L
        repeat(3) {
            for ((p, time) in lapFixes(10.0, t)) timer.onFix(p, time)?.let(events::add)
            t += 40_000
        }
        timer.onFix(XY(0.0, -50.0), t)
        timer.onFix(XY(0.0, 10.0), t + 6000)?.let(events::add)

        assertTrue(events.first() is LapTimer.Event.LapStarted)
        assertEquals(3, timer.laps.size)
        // 400 m at 10 m/s.
        timer.laps.forEach { assertEquals(40_000.0, it.timeMs.toDouble(), 1.0) }
        assertEquals(400.0, timer.laps.first().distanceM, 1.0)
    }

    @Test fun deltaIsNegativeWhenFasterThanBest() {
        val timer = LapTimer(gate, minLapMs = 10_000)
        var t = 0L
        // Lap 1 at 10 m/s becomes best.
        for ((p, time) in lapFixes(10.0, t)) timer.onFix(p, time)
        t += 40_000
        for ((p, time) in lapFixes(10.0, t)) timer.onFix(p, time)
        t += 40_000
        // Start a faster lap at 20 m/s: half the reference time at each distance.
        val fast = lapFixes(20.0, t)
        for ((p, time) in fast.take(10)) timer.onFix(p, time)
        val delta = timer.deltaMs()
        assertNotNull(delta)
        assertTrue("expected ahead, got $delta", delta!! < 0)
    }

    @Test fun shortCrossingsAreDebounced() {
        val timer = LapTimer(gate, minLapMs = 10_000)
        timer.onFix(XY(0.0, -5.0), 0)
        timer.onFix(XY(0.0, 5.0), 1000) // starts a lap
        timer.onFix(XY(0.0, -5.0), 2000)
        assertNull(timer.onFix(XY(0.0, 5.0), 3000)) // too soon to count
        assertEquals(0, timer.laps.size)
    }

    @Test fun distanceProfileInterpolates() {
        val p = DistanceProfile()
        p.add(0.0, 0); p.add(100.0, 10_000); p.add(200.0, 30_000)
        assertEquals(5_000.0, p.elapsedAt(50.0)!!, 1e-6)
        assertEquals(20_000.0, p.elapsedAt(150.0)!!, 1e-6)
        assertNull(p.elapsedAt(250.0))
    }

    @Test fun formatting() {
        assertEquals("1:23.456", formatLapTime(83_456))
        assertEquals("+0.42", formatDelta(420))
        assertEquals("-1.07", formatDelta(-1070))
    }

    @Test fun projectionIsMetric() {
        val proj = LocalProjection(42.0, -83.0)
        val p = proj.toXY(42.001, -83.0)
        assertEquals(111.2, p.y, 0.5) // ~111 m per 0.001° latitude
        assertEquals(0.0, p.x, 1e-9)
    }
}
