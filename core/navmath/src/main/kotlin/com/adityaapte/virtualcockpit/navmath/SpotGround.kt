package com.adityaapte.virtualcockpit.navmath

import kotlin.math.floor
import kotlin.math.max

/**
 * Ground handling for the 3D spot view: terrain height under a point from the view's height grid,
 * and the rule that neither the aircraft nor the camera is ever drawn below it. Reported altitudes on
 * the runway are unreliable (ADS-B baro without QNH reads hundreds of feet low; a phone indoors reads
 * below field elevation), so the clamp does not depend on any on-ground flag.
 */
object SpotGround {
    /**
     * Bilinear height (metres, sea and below-sea posts = 0) at [lat]/[lon] in an [n] x [n] grid whose
     * row 0 is [north], column 0 is [west], posts [step] degrees apart. Null outside the grid.
     */
    fun sample(h: FloatArray, n: Int, north: Double, west: Double, step: Double, lat: Double, lon: Double): Double? {
        if (n < 2 || h.size < n * n) return null
        val r = (north - lat) / step; val c = (lon - west) / step
        if (r.isNaN() || c.isNaN() || r < 0 || c < 0 || r > n - 1 || c > n - 1) return null
        val r0 = floor(r).toInt().coerceAtMost(n - 2); val c0 = floor(c).toInt().coerceAtMost(n - 2)
        val fr = r - r0; val fc = c - c0
        fun at(rr: Int, cc: Int) = max(0f, h[rr * n + cc]).toDouble()
        return (at(r0, c0) * (1 - fc) + at(r0, c0 + 1) * fc) * (1 - fr) +
            (at(r0 + 1, c0) * (1 - fc) + at(r0 + 1, c0 + 1) * fc) * fr
    }

    /**
     * Altitude (m) to draw the aircraft at: on the ground it sits on the terrain plus [gearM]; airborne
     * it is the reported altitude, never lower than terrain + [gearM]. Unknown terrain = reported.
     */
    fun aircraftAltM(reportedM: Double?, groundM: Double?, gearM: Double, onGround: Boolean): Double {
        if (groundM == null) return reportedM ?: 0.0
        val floorM = groundM + gearM
        if (onGround || reportedM == null || reportedM.isNaN()) return floorM
        return max(reportedM, floorM)
    }

    /** Camera height (m): at least [marginM] above the terrain under it. */
    fun cameraAltM(eyeM: Double, groundM: Double?, marginM: Double = 2.0): Double =
        if (groundM == null) eyeM else max(eyeM, groundM + marginM)

    /**
     * Near clip plane (m) for the terrain pass: proportional to the camera's height above the ground, so
     * a low camera does not clip away the ground in front of it (which looked like being under it).
     */
    fun terrainNearM(eyeM: Double, groundM: Double?): Double {
        val agl = eyeM - (groundM ?: 0.0)
        return (agl / 4.0).coerceIn(0.5, 400.0)
    }
}
