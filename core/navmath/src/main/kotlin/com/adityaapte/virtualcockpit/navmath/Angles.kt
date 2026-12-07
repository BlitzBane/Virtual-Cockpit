package com.adityaapte.virtualcockpit.navmath

/** Normalise any angle to [0, 360). */
fun wrap360(deg: Double): Double {
    val d = deg % 360.0
    return if (d < 0) d + 360.0 else d
}

/** Normalise any angle to [-180, 180). */
fun wrap180(deg: Double): Double = wrap360(deg + 180.0) - 180.0

/** Signed smallest difference a - b, in [-180, 180). Positive = a is clockwise (right) of b. */
fun angleDiff(a: Double, b: Double): Double = wrap180(a - b)

/** Convert a true direction to magnetic. Declination is + east, - west. */
fun trueToMagnetic(trueDeg: Double, declinationDeg: Double): Double = wrap360(trueDeg - declinationDeg)

/** Convert a magnetic direction to true. Declination is + east, - west. */
fun magneticToTrue(magDeg: Double, declinationDeg: Double): Double = wrap360(magDeg + declinationDeg)
