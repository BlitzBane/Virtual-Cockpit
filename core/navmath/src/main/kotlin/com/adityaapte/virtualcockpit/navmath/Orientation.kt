package com.adityaapte.virtualcockpit.navmath

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Helpers on Android-style rotation matrices: 9 values, row-major, mapping device
 * coordinates (X right, Y up the screen, Z out of the screen) to world coordinates
 * (X east, Y north, Z up).
 */
object Orientation {
    /** Forward axis of the aircraft in device coordinates for a phone lying flat, top towards the nose. */
    val FORWARD_FLAT = doubleArrayOf(0.0, 1.0, 0.0)

    /** Forward axis for a phone standing upright in portrait, screen facing the pilot. */
    val FORWARD_UPRIGHT = doubleArrayOf(0.0, 0.0, -1.0)

    /**
     * Heading (degrees from north, clockwise) of the device-frame [forward] vector,
     * or null if it points almost straight up or down.
     */
    fun headingDeg(r: FloatArray, forward: DoubleArray): Double? {
        val east = r[0] * forward[0] + r[1] * forward[1] + r[2] * forward[2]
        val north = r[3] * forward[0] + r[4] * forward[1] + r[5] * forward[2]
        if (hypot(east, north) < 0.2) return null
        return wrap360(Math.toDegrees(atan2(east, north)))
    }

    /**
     * Rate of turn about the world vertical, degrees per second, positive = turning right.
     * Independent of how the phone is mounted. [gyroRadS] is the device-frame gyro vector.
     */
    fun turnRateDps(r: FloatArray, gyroRadS: FloatArray): Double {
        val up = r[6] * gyroRadS[0] + r[7] * gyroRadS[1] + r[8] * gyroRadS[2]
        // Positive rotation about "up" is counter-clockwise seen from above, i.e. a left turn.
        return -Math.toDegrees(up.toDouble())
    }
}

/** Exponential smoothing for angles, handling the 359 -> 0 wrap. */
class AngleSmoother(private val timeConstantS: Double) {
    var value: Double? = null
        private set
    private var lastT: Double? = null

    fun update(deg: Double, tS: Double): Double {
        val v = value
        val prevT = lastT
        lastT = tS
        if (v == null || prevT == null || tS - prevT > 2.0) {
            value = wrap360(deg)
            return value!!
        }
        val a = ((tS - prevT) / timeConstantS).coerceIn(0.0, 1.0)
        value = wrap360(v + a * angleDiff(deg, v))
        return value!!
    }

    fun reset() {
        value = null
        lastT = null
    }
}
