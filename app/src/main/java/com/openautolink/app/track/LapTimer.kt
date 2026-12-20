package com.openautolink.app.track

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Fork addition: pure lap-timing geometry. No Android dependencies, so it is unit-testable. */

data class XY(val x: Double, val y: Double)

/** Equirectangular projection to metres around an origin; accurate to well under 1% across a track. */
class LocalProjection(private val lat0: Double, private val lon0: Double) {
    private val metresPerDegLat = EARTH_RADIUS_M * Math.PI / 180.0
    private val metresPerDegLon = metresPerDegLat * cos(Math.toRadians(lat0))

    fun toXY(lat: Double, lon: Double): XY = XY((lon - lon0) * metresPerDegLon, (lat - lat0) * metresPerDegLat)

    companion object {
        const val EARTH_RADIUS_M = 6_371_000.0
    }
}

/**
 * A start/finish line: centred on [centre], perpendicular to the direction of travel
 * [headingDeg] (0 = north, 90 = east), [halfWidthM] either side.
 */
class Gate(val centre: XY, headingDeg: Double, val halfWidthM: Double = 20.0) {
    /** Unit vector of travel direction in x=east, y=north. */
    val dir: XY = XY(sin(Math.toRadians(headingDeg)), cos(Math.toRadians(headingDeg)))
    /** Unit vector along the gate line. */
    val along: XY = XY(-dir.y, dir.x)

    /**
     * If moving from [a] to [b] crosses the gate in the forward direction, returns the fraction
     * (0..1) of the way from a to b where it crosses; otherwise null.
     */
    fun crossing(a: XY, b: XY): Double? {
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (dx * dir.x + dy * dir.y <= 0.0) return null // not moving forward through the line
        val denom = cross(dx, dy, along.x, along.y)
        if (abs(denom) < 1e-9) return null
        val cx = centre.x - a.x
        val cy = centre.y - a.y
        val s = cross(cx, cy, along.x, along.y) / denom
        val u = cross(cx, cy, dx, dy) / denom
        if (s < 0.0 || s > 1.0) return null
        if (abs(u) > halfWidthM) return null
        return s
    }

    private fun cross(ax: Double, ay: Double, bx: Double, by: Double) = ax * by - ay * bx
}

/** Elapsed time against distance travelled within one lap, for live delta. */
class DistanceProfile {
    private val distances = ArrayList<Double>()
    private val elapsed = ArrayList<Long>()

    val totalDistance: Double get() = distances.lastOrNull() ?: 0.0
    val size: Int get() = distances.size

    fun add(distanceM: Double, elapsedMs: Long) {
        distances.add(distanceM)
        elapsed.add(elapsedMs)
    }

    /** Linearly interpolated elapsed time at [distanceM], or null outside the recorded range. */
    fun elapsedAt(distanceM: Double): Double? {
        if (distances.isEmpty() || distanceM < distances.first() || distanceM > distances.last()) return null
        var lo = 0
        var hi = distances.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (distances[mid] <= distanceM) lo = mid else hi = mid
        }
        val d0 = distances[lo]
        val d1 = distances[hi]
        if (d1 <= d0) return elapsed[lo].toDouble()
        val f = (distanceM - d0) / (d1 - d0)
        return elapsed[lo] + f * (elapsed[hi] - elapsed[lo])
    }
}

data class Lap(
    val number: Int,
    val timeMs: Long,
    val distanceM: Double,
    val path: List<XY>,
    val profile: DistanceProfile,
)

/**
 * Feeds position fixes (already projected to metres, with a monotonic timestamp) and detects
 * gate crossings, interpolating the crossing time between fixes.
 */
class LapTimer(private val gate: Gate, private val minLapMs: Long = 10_000L) {

    sealed interface Event {
        data class LapStarted(val atMs: Long) : Event
        data class LapCompleted(val lap: Lap, val isBest: Boolean) : Event
    }

    private var lastPoint: XY? = null
    private var lastTimeMs: Long = 0L

    var lapStartMs: Long? = null
        private set
    private var distance = 0.0
    private var path = ArrayList<XY>()
    private var profile = DistanceProfile()

    private val _laps = ArrayList<Lap>()
    val laps: List<Lap> get() = _laps
    var best: Lap? = null
        private set

    val currentDistance: Double get() = distance
    val currentPath: List<XY> get() = path

    fun onFix(p: XY, timeMs: Long): Event? {
        val prev = lastPoint
        val prevTime = lastTimeMs
        lastPoint = p
        lastTimeMs = timeMs
        if (prev == null) return null

        val s = gate.crossing(prev, p)
        val start = lapStartMs
        if (s != null && (start == null || timeMs - start >= minLapMs)) {
            val crossTime = prevTime + (s * (timeMs - prevTime)).toLong()
            val crossPoint = XY(prev.x + s * (p.x - prev.x), prev.y + s * (p.y - prev.y))
            var event: Event = Event.LapStarted(crossTime)
            if (start != null) {
                // Close the running lap at the crossing point.
                distance += hypot(crossPoint.x - prev.x, crossPoint.y - prev.y)
                path.add(crossPoint)
                profile.add(distance, crossTime - start)
                val lap = Lap(_laps.size + 1, crossTime - start, distance, path, profile)
                _laps.add(lap)
                val isBest = best == null || lap.timeMs < best!!.timeMs
                if (isBest) best = lap
                event = Event.LapCompleted(lap, isBest)
            }
            // Open the next lap from the crossing point.
            lapStartMs = crossTime
            path = arrayListOf(crossPoint, p)
            profile = DistanceProfile().also { it.add(0.0, 0L) }
            distance = hypot(p.x - crossPoint.x, p.y - crossPoint.y)
            profile.add(distance, timeMs - crossTime)
            return event
        }

        if (start != null) {
            distance += hypot(p.x - prev.x, p.y - prev.y)
            path.add(p)
            profile.add(distance, timeMs - start)
        }
        return null
    }

    /**
     * Current lap time minus the best lap's time at the same distance; negative = ahead.
     * Uses the last fix time, not the wall clock, so it doesn't drift between fixes.
     */
    fun deltaMs(): Long? {
        val start = lapStartMs ?: return null
        val ref = best ?: return null
        val refElapsed = ref.profile.elapsedAt(distance) ?: return null
        return ((lastTimeMs - start) - refElapsed).toLong()
    }
}

/** Formats milliseconds as m:ss.SSS. */
fun formatLapTime(ms: Long): String {
    val total = if (ms < 0) 0 else ms
    val minutes = total / 60_000
    val seconds = (total % 60_000) / 1000
    val millis = total % 1000
    return String.format(java.util.Locale.US, "%d:%02d.%03d", minutes, seconds, millis)
}

/** Formats a delta as +0.42 / -1.07 seconds. */
fun formatDelta(ms: Long): String =
    String.format(java.util.Locale.US, "%+.2f", ms / 1000.0)
