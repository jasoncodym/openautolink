package com.openautolink.app.diagnostics

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Fork addition: read-only survey of the vehicle data an ordinary app can see —
 * motion sensors (for an inclinometer), location, and the car properties a trail
 * dashboard would use. Reads only; writes nothing to the car.
 */
object VehicleDataProbe {

    data class Report(val verdict: String, val text: String)

    /** Car and location permissions the trail screen would want, in the order shown. */
    val PERMISSIONS = listOf(
        "android.car.permission.CAR_SPEED",
        "android.car.permission.CAR_ENERGY",
        "android.car.permission.CAR_POWERTRAIN",
        "android.car.permission.CAR_EXTERIOR_ENVIRONMENT",
        "android.car.permission.CAR_INFO",
        "android.car.permission.CAR_ENERGY_PORTS",
        "android.car.permission.CAR_MILEAGE",
        "android.car.permission.CAR_TIRES",
        "android.car.permission.CAR_DYNAMICS_STATE",
        "android.car.permission.READ_CAR_STEERING",
        "android.permission.ACCESS_FINE_LOCATION",
    )

    /** Runtime-grantable ones the probe's button asks for. */
    val RUNTIME_REQUEST = arrayOf(
        "android.car.permission.CAR_SPEED",
        "android.car.permission.CAR_ENERGY",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
    )

    /** VehiclePropertyIds field names; ids are resolved on the device, not hard-coded. */
    val PROPERTY_NAMES = listOf(
        "INFO_MAKE", "INFO_MODEL", "INFO_MODEL_YEAR", "INFO_EV_BATTERY_CAPACITY",
        "PERF_VEHICLE_SPEED", "PERF_VEHICLE_SPEED_DISPLAY", "GEAR_SELECTION", "CURRENT_GEAR",
        "IGNITION_STATE", "PARKING_BRAKE_ON", "EV_BATTERY_LEVEL", "RANGE_REMAINING",
        "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE", "ENV_OUTSIDE_TEMPERATURE", "PERF_ODOMETER",
        "PERF_STEERING_ANGLE", "TIRE_PRESSURE", "NIGHT_MODE", "EV_CHARGE_PORT_CONNECTED",
        "DISTANCE_DISPLAY_UNITS",
    )

    private val MOTION_TYPES: List<Int> = listOf(
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_LINEAR_ACCELERATION,
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_ROTATION_VECTOR,
        Sensor.TYPE_GAME_ROTATION_VECTOR,
        Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_PRESSURE,
    )

    /**
     * Pitch and roll in degrees from a gravity vector (or a resting accelerometer
     * reading) in the sensor frame. Which physical axis is "pitch" depends on how
     * the head unit is mounted, so the trail screen zeroes these on level ground.
     */
    fun pitchRollDegrees(x: Float, y: Float, z: Float): Pair<Double, Double> {
        val xd = x.toDouble()
        val yd = y.toDouble()
        val zd = z.toDouble()
        val pitch = Math.toDegrees(atan2(-xd, sqrt(yd * yd + zd * zd)))
        val roll = Math.toDegrees(atan2(yd, zd))
        return pitch to roll
    }

    /** Human-readable protection level, e.g. "normal", "dangerous", "signature|privileged". */
    fun protectionName(level: Int): String {
        val base = when (level and PermissionInfo.PROTECTION_MASK_BASE) {
            PermissionInfo.PROTECTION_NORMAL -> "normal"
            PermissionInfo.PROTECTION_DANGEROUS -> "dangerous"
            PermissionInfo.PROTECTION_SIGNATURE -> "signature"
            3 -> "signatureOrSystem"
            else -> "base=${level and PermissionInfo.PROTECTION_MASK_BASE}"
        }
        val flags = buildList {
            if (level and 0x10 != 0) add("privileged")
            if (level and 0x20 != 0) add("development")
            if (level and 0x40 != 0) add("appop")
            if (level and 0x100 != 0) add("installer")
            if (level and 0x400 != 0) add("preinstalled")
        }
        return (listOf(base) + flags).joinToString("|")
    }

    /** True when an ordinary Play-installed app can ever hold a permission at this level. */
    fun obtainableByOrdinaryApp(level: Int): Boolean {
        val base = level and PermissionInfo.PROTECTION_MASK_BASE
        return base == PermissionInfo.PROTECTION_NORMAL || base == PermissionInfo.PROTECTION_DANGEROUS
    }

    fun sensorTypeName(type: Int): String = when (type) {
        Sensor.TYPE_ACCELEROMETER -> "ACCELEROMETER"
        Sensor.TYPE_GRAVITY -> "GRAVITY"
        Sensor.TYPE_LINEAR_ACCELERATION -> "LINEAR_ACCELERATION"
        Sensor.TYPE_GYROSCOPE -> "GYROSCOPE"
        Sensor.TYPE_ROTATION_VECTOR -> "ROTATION_VECTOR"
        Sensor.TYPE_GAME_ROTATION_VECTOR -> "GAME_ROTATION_VECTOR"
        Sensor.TYPE_MAGNETIC_FIELD -> "MAGNETIC_FIELD"
        Sensor.TYPE_PRESSURE -> "PRESSURE"
        else -> "type=$type"
    }

    /** Runs the whole survey. Blocks for about [motionSampleMs]; call off the main thread. */
    fun run(context: Context, motionSampleMs: Long = 3000L): Report {
        val sb = StringBuilder()
        sb.append("Vehicle Data Probe — ").append(Build.MANUFACTURER).append(' ')
            .append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n\n")

        sb.append("== Permissions ==\n")
        val pm = context.packageManager
        for (perm in PERMISSIONS) {
            val granted = context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
            val level = runCatching { pm.getPermissionInfo(perm, 0).protectionLevel }.getOrNull()
            val levelText = level?.let { protectionName(it) } ?: "not defined on this device"
            val reachable = level?.let { if (obtainableByOrdinaryApp(it)) "" else "  [not obtainable]" } ?: ""
            sb.append(if (granted) "GRANTED  " else "denied   ").append(perm.substringAfterLast('.'))
                .append("  (").append(levelText).append(')').append(reachable).append('\n')
        }

        val motion = surveySensors(context, motionSampleMs, sb)
        surveyLocation(context, sb)
        surveyCameras(context, sb)
        surveyMapsAssistedDriving(context, sb)
        sb.append(runCatching { SuperCruiseMapInfo.report(context) }.getOrElse { "\n== Super Cruise HD map ==\nfailed: " + it + "\n" })
        val car = surveyCarProperties(context, sb)

        val verdict = buildString {
            append("Inclinometer: ").append(motion).append("   |   Car values readable: ").append(car)
        }
        return Report(verdict, sb.toString())
    }

    private class SampleState {
        var count = 0
        var last: FloatArray? = null
    }

    private fun surveySensors(context: Context, sampleMs: Long, sb: StringBuilder): String {
        sb.append("\n== Sensors ==\n")
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (sm == null) {
            sb.append("SensorManager unavailable\n")
            return "NO (no SensorManager)"
        }
        val all = sm.getSensorList(Sensor.TYPE_ALL)
        sb.append("visible sensors: ").append(all.size).append('\n')
        for (s in all) {
            sb.append(String.format(Locale.US, "  %-28s type=%-3d %-20s vendor=%s range=%.1f res=%.4f minDelay=%dus%s\n",
                s.name.take(28), s.type, s.stringType.substringAfterLast('.').take(20), s.vendor,
                s.maximumRange, s.resolution, s.minDelay, if (s.isWakeUpSensor) " wake" else ""))
        }
        val dynamic = runCatching { sm.getDynamicSensorList(Sensor.TYPE_ALL) }.getOrDefault(emptyList())
        if (dynamic.isNotEmpty()) {
            sb.append("dynamic sensors: ").append(dynamic.size).append('\n')
            dynamic.forEach { sb.append("  ").append(it.name).append(" type=").append(it.type).append('\n') }
        }

        val targets = MOTION_TYPES.mapNotNull { t -> sm.getDefaultSensor(t)?.let { t to it } }
        if (targets.isEmpty()) {
            sb.append("no motion sensors exposed to this app\n")
            return "NO (no motion sensors exposed)"
        }

        val states = targets.associate { (t, _) -> t to SampleState() }
        val thread = HandlerThread("vehicle-probe-sensors").apply { start() }
        val handler = Handler(thread.looper)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val st = states[event.sensor.type] ?: return
                synchronized(st) {
                    st.count++
                    st.last = event.values.copyOf()
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        try {
            targets.forEach { (_, s) -> sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_UI, handler) }
            Thread.sleep(sampleMs)
        } finally {
            sm.unregisterListener(listener)
            thread.quitSafely()
        }

        sb.append("\n-- ").append(sampleMs).append(" ms motion sample --\n")
        for ((type, sensor) in targets) {
            val st = states.getValue(type)
            val (count, last) = synchronized(st) { st.count to st.last }
            sb.append(String.format(Locale.US, "  %-22s %-28s events=%d", sensorTypeName(type), sensor.name.take(28), count))
            if (last != null) sb.append("  last=").append(last.joinToString(prefix = "[", postfix = "]") { String.format(Locale.US, "%.3f", it) })
            sb.append('\n')
        }

        val source = listOf(Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER).firstNotNullOfOrNull { t ->
            val st = states[t] ?: return@firstNotNullOfOrNull null
            synchronized(st) { if (st.count > 0 && (st.last?.size ?: 0) >= 3) t to st.last!! else null }
        }
        if (source == null) {
            sb.append("gravity/accelerometer delivered no events — sensors are listed but silent to this app\n")
            return "NO (listed but no events)"
        }
        val (pitch, roll) = pitchRollDegrees(source.second[0], source.second[1], source.second[2])
        sb.append(String.format(Locale.US, "raw pitch=%.1f°  roll=%.1f°  (from %s, before mounting zero)\n",
            pitch, roll, sensorTypeName(source.first)))
        return "YES via ${sensorTypeName(source.first)}"
    }

    /** The car's camera HAL manifest disables the standard provider; this confirms what apps actually see. */
    /**
     * Read-only: what GM's VMSPlugin currently tells Google Maps about hands-free driving
     * (HD map dataset and state) plus the Maps display settings it controls.
     */
    private fun surveyMapsAssistedDriving(context: Context, sb: StringBuilder) {
        sb.append("\n== Google Maps assisted-driving feed (read-only) ==\n")
        val uris = listOf(
            "content://google_maps_assisted_driving/profile",
            "content://google_maps_assisted_driving/state",
            "content://google_maps_settings/content",
        )
        for (u in uris) {
            sb.append(u).append('\n')
            val result = runCatching {
                context.contentResolver.query(android.net.Uri.parse(u), null, null, null, null)?.use { c ->
                    sb.append("  columns=").append(c.columnNames.joinToString()).append(" rows=").append(c.count).append('\n')
                    while (c.moveToNext()) {
                        sb.append("  ")
                        for (i in 0 until c.columnCount) {
                            val v = runCatching { c.getString(i) }.getOrNull()
                            sb.append(c.getColumnName(i)).append('=').append(v).append("  ")
                        }
                        sb.append('\n')
                    }
                } ?: sb.append("  null cursor\n")
            }
            result.onFailure { sb.append("  failed: ").append(it.javaClass.simpleName).append(": ").append(it.message).append('\n') }
        }
    }

    private fun surveyCameras(context: Context, sb: StringBuilder) {
        sb.append("\n== Cameras (standard API) ==\n")
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
        if (cm == null) {
            sb.append("CameraManager unavailable\n")
            return
        }
        val ids = runCatching { cm.cameraIdList.toList() }
        ids.onFailure { sb.append("cameraIdList failed: ").append(it.javaClass.simpleName).append('\n') }
        ids.onSuccess { list ->
            sb.append("cameras visible to this app: ").append(list.size).append('\n')
            for (id in list) {
                val facing = runCatching {
                    cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING)
                }.getOrNull()
                sb.append("  id=").append(id).append(" facing=").append(facing ?: "?").append('\n')
            }
        }
    }

    @SuppressLint("MissingPermission") // checked explicitly below
    private fun surveyLocation(context: Context, sb: StringBuilder) {
        sb.append("\n== Location ==\n")
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null) {
            sb.append("LocationManager unavailable\n")
            return
        }
        val providers = runCatching { lm.allProviders }.getOrDefault(emptyList())
        sb.append("providers: ").append(providers.joinToString()).append('\n')
        val canRead = listOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        ).any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (!canRead) {
            sb.append("no location permission granted — tap Grant permissions, then run again\n")
            return
        }
        for (p in providers) {
            val enabled = runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)
            val loc = runCatching { lm.getLastKnownLocation(p) }
            sb.append("  ").append(p).append(" enabled=").append(enabled)
            loc.onSuccess { l ->
                if (l == null) sb.append("  last=none")
                else sb.append(String.format(Locale.US,
                    "  alt=%s bearing=%s speed=%s acc=%.0fm age=%ds",
                    if (l.hasAltitude()) String.format(Locale.US, "%.1fm", l.altitude) else "-",
                    if (l.hasBearing()) String.format(Locale.US, "%.0f°", l.bearing) else "-",
                    if (l.hasSpeed()) String.format(Locale.US, "%.1fm/s", l.speed) else "-",
                    l.accuracy,
                    (System.currentTimeMillis() - l.time) / 1000))
            }.onFailure { sb.append("  last=").append(it.javaClass.simpleName) }
            sb.append('\n')
        }
    }

    private fun surveyCarProperties(context: Context, sb: StringBuilder): String {
        sb.append("\n== Car properties ==\n")
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            sb.append("not an automotive device\n")
            return "n/a"
        }
        var car: Any? = null
        try {
            val carClass = Class.forName("android.car.Car")
            car = carClass.getMethod("createCar", Context::class.java).invoke(null, context)
                ?: run { sb.append("Car.createCar returned null\n"); return "0 (no Car)" }
            val service = carClass.getField("PROPERTY_SERVICE").get(null) as String
            val mgr = carClass.getMethod("getCarManager", String::class.java).invoke(car, service)
                ?: run { sb.append("CarPropertyManager is null\n"); return "0 (no manager)" }

            val visible = runCatching { (mgr.javaClass.getMethod("getPropertyList").invoke(mgr) as List<*>).size }
            sb.append("properties visible to this app: ").append(visible.getOrNull() ?: "?").append('\n')

            val ids = Class.forName("android.car.VehiclePropertyIds")
            val getConfig = mgr.javaClass.getMethod("getCarPropertyConfig", Int::class.javaPrimitiveType)
            val getProperty = mgr.javaClass.getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            var readable = 0
            for (name in PROPERTY_NAMES) {
                val id = runCatching { ids.getField(name).getInt(null) }.getOrNull()
                if (id == null) {
                    sb.append(String.format(Locale.US, "  %-38s not in this API level\n", name))
                    continue
                }
                val config = runCatching { getConfig.invoke(mgr, id) }.getOrNull()
                if (config == null) {
                    sb.append(String.format(Locale.US, "  %-38s not exposed (unsupported or no permission)\n", name))
                    continue
                }
                val areas = runCatching { config.javaClass.getMethod("getAreaIds").invoke(config) as IntArray }
                    .getOrDefault(intArrayOf(0)).let { if (it.isEmpty()) intArrayOf(0) else it }
                var anyOk = false
                val parts = areas.map { area ->
                    runCatching {
                        val value = getProperty.invoke(mgr, id, area)
                        val status = runCatching { value!!.javaClass.getMethod("getPropertyStatus").invoke(value) as Int }
                            .recoverCatching { value!!.javaClass.getMethod("getStatus").invoke(value) as Int }
                            .getOrDefault(0)
                        val raw = value?.javaClass?.getMethod("getValue")?.invoke(value)
                        val shown = when (raw) {
                            is FloatArray -> raw.joinToString(prefix = "[", postfix = "]")
                            is IntArray -> raw.joinToString(prefix = "[", postfix = "]")
                            is Array<*> -> raw.joinToString(prefix = "[", postfix = "]")
                            else -> raw.toString()
                        }
                        val label = if (areas.size > 1) "0x${area.toString(16)}=" else ""
                        if (status == 0) anyOk = true
                        label + shown + if (status != 0) "(status=$status)" else ""
                    }.getOrElse { e ->
                        val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                        "${cause.javaClass.simpleName}"
                    }
                }
                if (anyOk) readable++
                sb.append(String.format(Locale.US, "  %-38s %s\n", name, parts.joinToString("  ")))
            }
            return "$readable of ${PROPERTY_NAMES.size} probed"
        } catch (e: Exception) {
            sb.append("car API failed: ").append(e.javaClass.simpleName).append(": ").append(e.message).append('\n')
            return "error"
        } finally {
            runCatching { car?.javaClass?.getMethod("disconnect")?.invoke(car) }
        }
    }
}
