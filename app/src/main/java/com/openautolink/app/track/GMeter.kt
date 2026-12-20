package com.openautolink.app.track

/**
 * Fork addition: lateral/longitudinal g from raw accelerometer readings.
 *
 * The head unit's screen faces the driver, so in Android's sensor frame +x is to the car's right,
 * +y is up and +z points rearward toward the cabin. Tapping "Zero" while stopped stores the
 * at-rest reading (gravity plus the screen's mounting tilt); later readings minus that reference
 * leave only the car's own acceleration. The invert flags cover a unit mounted differently.
 */
class GMeter {
    private var reference: FloatArray? = null
    var invertLateral = false
    var invertLongitudinal = false

    var lateralG = 0.0
        private set
    var longitudinalG = 0.0
        private set
    var peakLeft = 0.0
        private set
    var peakRight = 0.0
        private set
    var peakAccel = 0.0
        private set
    var peakBrake = 0.0
        private set

    val isZeroed: Boolean get() = reference != null
    private var last: FloatArray? = null

    fun zero() {
        reference = last?.copyOf()
        resetPeaks()
    }

    fun resetPeaks() {
        peakLeft = 0.0; peakRight = 0.0; peakAccel = 0.0; peakBrake = 0.0
    }

    /** Feeds one accelerometer sample (m/s²). [alpha] is the smoothing factor for display. */
    fun onSample(x: Float, y: Float, z: Float, alpha: Double = 0.25) {
        last = floatArrayOf(x, y, z)
        val ref = reference ?: return
        val (lat, lon) = toG(x - ref[0], z - ref[2], invertLateral, invertLongitudinal)
        lateralG += alpha * (lat - lateralG)
        longitudinalG += alpha * (lon - longitudinalG)
        if (lateralG > peakRight) peakRight = lateralG
        if (-lateralG > peakLeft) peakLeft = -lateralG
        if (longitudinalG > peakAccel) peakAccel = longitudinalG
        if (-longitudinalG > peakBrake) peakBrake = -longitudinalG
    }

    companion object {
        const val STANDARD_GRAVITY = 9.80665

        /**
         * Converts gravity-free x/z acceleration to (lateral, longitudinal) g.
         * An accelerometer reads force in the direction the car accelerates. Forward is -z (the
         * screen faces the rear), so longitudinal = -z: positive when speeding up, negative when
         * braking. Lateral = +x: positive while turning right.
         */
        fun toG(dx: Float, dz: Float, invertLat: Boolean, invertLon: Boolean): Pair<Double, Double> {
            var lat = dx / STANDARD_GRAVITY
            var lon = -dz / STANDARD_GRAVITY
            if (invertLat) lat = -lat
            if (invertLon) lon = -lon
            return lat to lon
        }
    }
}
