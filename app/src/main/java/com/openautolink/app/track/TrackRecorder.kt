package com.openautolink.app.track

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fork addition: live track session — GPS laps, g-meter, car speed and a CSV log.
 * All sensor callbacks and lap state live on one background thread.
 */
class TrackRecorder(context: Context) {

    data class LapRow(val number: Int, val timeMs: Long, val isBest: Boolean)

    data class State(
        val running: Boolean = false,
        val speedKph: Double? = null,
        val speedSource: String = "-",
        val gpsHz: Double = 0.0,
        val gpsAccuracyM: Float? = null,
        val gpsStatus: String = "waiting for GPS",
        val lateralG: Double = 0.0,
        val longitudinalG: Double = 0.0,
        val peakLeft: Double = 0.0,
        val peakRight: Double = 0.0,
        val peakAccel: Double = 0.0,
        val peakBrake: Double = 0.0,
        val gZeroed: Boolean = false,
        val gateSet: Boolean = false,
        /** elapsedRealtime of the current lap start, or null if no lap is running. */
        val lapStartRealtime: Long? = null,
        val deltaMs: Long? = null,
        val laps: List<LapRow> = emptyList(),
        val bestMs: Long? = null,
        val currentPath: List<XY> = emptyList(),
        val bestPath: List<XY> = emptyList(),
        val samples: Int = 0,
        val note: String = "",
    )

    private val app = context.applicationContext
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile private var thread: HandlerThread? = null
    @Volatile private var handler: Handler? = null
    private val gMeter = GMeter()
    @Volatile private var carSpeed: CarSpeedReader? = null
    private var carSpeedMps: Float? = null
    private var carSpeedAt = 0L

    @Volatile private var lastFix: Location? = null
    private val fixTimes = ArrayDeque<Long>()
    private var projection: LocalProjection? = null
    private var timer: LapTimer? = null
    private var pathSnapshot: List<XY> = emptyList()

    private val csv = StringBuilder()
    private var sampleCount = 0
    private var lastCsvAt = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.values.size < 3) return
            gMeter.onSample(event.values[0], event.values[1], event.values[2])
            publish()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val locationListener = LocationListener { loc -> onLocation(loc) }

    @SuppressLint("MissingPermission") // checked in start()
    fun start() {
        if (thread != null) return
        val t = HandlerThread("oal-track").apply { start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        csv.setLength(0)
        csv.append("elapsed_ms,lap,lat,lon,gps_speed_kph,car_speed_kph,lat_g,lon_g,accuracy_m\n")
        sampleCount = 0

        val notes = ArrayList<String>()
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sm != null && accel != null) sm.registerListener(sensorListener, accel, SensorManager.SENSOR_DELAY_GAME, h)
        else notes += "no accelerometer visible"

        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val hasLocation = app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (lm != null && hasLocation) {
            runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, locationListener, t.looper) }
                .onFailure { notes += "GPS: ${it.javaClass.simpleName}" }
        } else notes += "location permission needed for laps"

        val reader = CarSpeedReader { mps ->
            h.post { carSpeedMps = mps; carSpeedAt = SystemClock.elapsedRealtime(); publish() }
        }
        carSpeed = reader
        h.post {
            if (!reader.start(app)) notes += "car speed unavailable (${reader.lastError}); using GPS speed"
            _state.value = _state.value.copy(running = true, note = notes.joinToString("; "))
        }
    }

    /** Stops synchronously from the caller's view, so an immediate start() begins a fresh session. */
    fun stop() {
        val h = handler ?: return
        val t = thread
        val reader = carSpeed
        handler = null
        thread = null
        carSpeed = null
        (app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(sensorListener)
        (app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager)?.removeUpdates(locationListener)
        // Runs after any pending reader.start() on the same queue.
        h.post {
            reader?.stop()
            t?.quitSafely()
            _state.value = _state.value.copy(running = false)
        }
    }

    /** Sets the start/finish line at the current position, across the current direction of travel. */
    fun setGateHere(): Boolean {
        val fix = lastFix ?: return false
        val h = handler ?: return false
        h.post {
            val heading = when {
                fix.hasBearing() && fix.hasSpeed() && fix.speed > 2f -> fix.bearing.toDouble()
                else -> null
            }
            if (heading == null) {
                _state.value = _state.value.copy(note = "Drive across the line at speed, then tap Set line (needs a heading).")
                return@post
            }
            val proj = LocalProjection(fix.latitude, fix.longitude)
            projection = proj
            timer = LapTimer(Gate(proj.toXY(fix.latitude, fix.longitude), heading))
            _state.value = _state.value.copy(gateSet = true, lapStartRealtime = null, laps = emptyList(), bestMs = null,
                bestPath = emptyList(), currentPath = emptyList(), deltaMs = null, note = "Line set. Laps start on your next crossing.")
        }
        return true
    }

    fun zeroG() {
        handler?.post { gMeter.zero(); publish() }
    }

    fun setInvert(lateral: Boolean, longitudinal: Boolean) {
        handler?.post { gMeter.invertLateral = lateral; gMeter.invertLongitudinal = longitudinal }
    }

    fun resetPeaks() {
        handler?.post { gMeter.resetPeaks(); publish() }
    }

    /** CSV of everything recorded since start, plus a lap summary. */
    fun exportCsv(): ByteArray {
        val s = _state.value
        val summary = buildString {
            append("# OpenAutoLink track session, ").append(s.laps.size).append(" laps\n")
            s.laps.forEach { append("# lap ").append(it.number).append(' ').append(formatLapTime(it.timeMs)).append(if (it.isBest) " best" else "").append('\n') }
        }
        return (summary + csv.toString()).toByteArray()
    }

    private fun onLocation(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        fixTimes.addLast(now)
        while (fixTimes.size > 20) fixTimes.removeFirst()
        lastFix = loc
        val fixMs = loc.elapsedRealtimeNanos / 1_000_000
        val t = timer
        val p = projection
        if (t != null && p != null) {
            if (t.onFix(p.toXY(loc.latitude, loc.longitude), fixMs) != null) {
                val best = t.best
                _state.value = _state.value.copy(
                    laps = t.laps.map { LapRow(it.number, it.timeMs, it === best) }.reversed(),
                    bestMs = best?.timeMs,
                    bestPath = best?.path ?: emptyList(),
                )
            }
        }
        pathSnapshot = timer?.currentPath?.toList() ?: emptyList()
        appendCsv(loc, now)
        publish()
    }

    private fun appendCsv(loc: Location, now: Long) {
        if (now - lastCsvAt < 90) return
        lastCsvAt = now
        sampleCount++
        if (csv.length > 8_000_000) return // ~ several hours; stop growing rather than exhaust memory
        val car = carSpeedMps?.takeIf { now - carSpeedAt < 2000 }?.let { it * 3.6 }
        csv.append(String.format(Locale.US, "%d,%d,%.7f,%.7f,%s,%s,%.3f,%.3f,%.1f\n",
            loc.elapsedRealtimeNanos / 1_000_000, timer?.laps?.size?.plus(1) ?: 0, loc.latitude, loc.longitude,
            if (loc.hasSpeed()) String.format(Locale.US, "%.1f", loc.speed * 3.6) else "",
            car?.let { String.format(Locale.US, "%.1f", it) } ?: "",
            gMeter.lateralG, gMeter.longitudinalG, loc.accuracy))
    }

    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        val fix = lastFix
        val hz = if (fixTimes.size >= 2) (fixTimes.size - 1) * 1000.0 / (fixTimes.last() - fixTimes.first()).coerceAtLeast(1) else 0.0
        val car = carSpeedMps?.takeIf { now - carSpeedAt < 2000 }
        val (speed, source) = when {
            car != null -> car * 3.6 to "car"
            fix != null && fix.hasSpeed() -> fix.speed * 3.6 to "GPS"
            else -> null to "-"
        }
        val t = timer
        val lapStartRealtime = t?.lapStartMs
        _state.value = _state.value.copy(
            speedKph = speed,
            speedSource = source,
            gpsHz = hz,
            gpsAccuracyM = fix?.accuracy,
            gpsStatus = if (fix == null) "waiting for GPS" else String.format(Locale.US, "GPS %.1f Hz · ±%.0f m", hz, fix.accuracy),
            lateralG = gMeter.lateralG,
            longitudinalG = gMeter.longitudinalG,
            peakLeft = gMeter.peakLeft,
            peakRight = gMeter.peakRight,
            peakAccel = gMeter.peakAccel,
            peakBrake = gMeter.peakBrake,
            gZeroed = gMeter.isZeroed,
            lapStartRealtime = lapStartRealtime,
            deltaMs = t?.deltaMs(),
            currentPath = pathSnapshot,
            samples = sampleCount,
        )
    }
}
