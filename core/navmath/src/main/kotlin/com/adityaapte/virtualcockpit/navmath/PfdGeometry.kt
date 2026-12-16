package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sign
import kotlin.math.sin

/**
 * Display conventions for the PFD and HUD, checked against the Boeing 737 NG/MAX and Airbus A320
 * PFDs (Dec 2026 audit). Screen angles are clockwise-positive, as in Compose rotate().
 *
 * Bank: both Boeing and Airbus use a SKY POINTER. The bank scale is fixed at the top and the pointer
 * turns with the horizon, so in a right bank it moves LEFT of the zero index (it points at the sky).
 * Bank direction is read from the horizon; the pointer gives the amount.
 */
object PfdGeometry {
    /** Rotation of the horizon, pitch ladder and bank pointer for a bank (+ = right wing down). */
    fun horizonRotationDeg(rollDeg: Double): Double = -rollDeg

    /** Sky pointer: turns with the horizon. */
    fun bankPointerRotationDeg(rollDeg: Double): Double = horizonRotationDeg(rollDeg)

    /** Horizontal offset of the bank pointer tip from the zero index, in radii (+ = right on screen). */
    fun bankPointerTipX(rollDeg: Double): Double = sin(Math.toRadians(bankPointerRotationDeg(rollDeg)))

    /**
     * VSI pointer position as a signed fraction of the scale half-height, on the 737/A320 scale:
     * marks 1, 2 and 6 thousand fpm, the first thousand stretched (0.42), pegged beyond 6,000.
     */
    fun vsiFraction(fpm: Double): Double {
        val a = abs(fpm).coerceAtMost(6000.0)
        val k = when {
            a <= 1000 -> a / 1000 * 0.42
            a <= 2000 -> 0.42 + (a - 1000) / 1000 * 0.28
            else -> 0.70 + (a - 2000) / 4000 * 0.30
        }
        return sign(fpm) * k
    }

    /** Boeing shows the vertical speed digits only above 400 fpm (A320: above 200 fpm in hundreds). */
    const val VSI_DIGITS_MIN_FPM = 400.0

    /** Flight path angle (deg) from vertical speed and ground speed; null below taxi speed. */
    fun flightPathAngleDeg(vsFpm: Double?, gsKt: Double?): Double? {
        if (vsFpm == null || gsKt == null || gsKt < 30.0) return null
        return Math.toDegrees(atan2(vsFpm / 60.0, gsKt * 6076.12 / 3600.0))
    }

    /**
     * Flight path marker position relative to the boresight (aircraft nose), in degrees:
     * x = drift (track right of heading = right), y = degrees BELOW the boresight (pitch minus flight
     * path angle). With GPS-derived pitch (pitch = flight path angle) it sits on the boresight.
     */
    fun fpmOffsetDeg(pitchDeg: Double, vsFpm: Double?, gsKt: Double?, driftDeg: Double?): Pair<Double, Double> {
        val gamma = flightPathAngleDeg(vsFpm, gsKt) ?: pitchDeg
        val dx = (driftDeg ?: 0.0).coerceIn(-20.0, 20.0)
        val dy = (pitchDeg - gamma).coerceIn(-15.0, 15.0)
        return dx to dy
    }

    /** Drift = true track minus true heading, wrapped to +-180. */
    fun driftDeg(trackTrueDeg: Double?, headingTrueDeg: Double?): Double? {
        if (trackTrueDeg == null || headingTrueDeg == null) return null
        return ((trackTrueDeg - headingTrueDeg + 540.0) % 360.0) - 180.0
    }
}
