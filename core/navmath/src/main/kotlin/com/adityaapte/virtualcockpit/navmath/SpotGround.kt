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
     * Height of the drawn mesh surface at a point: the same triangle split as the view's index buffer
     * (a, d, b) / (b, d, e) per grid square. This, not [sample], is what the GPU draws: on the coarse
     * 1' grid the two differ by up to ~26 m around VOMM, which put the clamped camera under the ground.
     */
    fun meshHeight(h: FloatArray, n: Int, north: Double, west: Double, step: Double, lat: Double, lon: Double): Double? {
        if (n < 2 || h.size < n * n) return null
        val r = (north - lat) / step; val c = (lon - west) / step
        if (r.isNaN() || c.isNaN() || r < 0 || c < 0 || r > n - 1 || c > n - 1) return null
        val r0 = floor(r).toInt().coerceAtMost(n - 2); val c0 = floor(c).toInt().coerceAtMost(n - 2)
        val fr = r - r0; val fc = c - c0
        fun at(rr: Int, cc: Int) = max(0f, h[rr * n + cc]).toDouble()
        val a = at(r0, c0); val b = at(r0, c0 + 1); val d = at(r0 + 1, c0); val e = at(r0 + 1, c0 + 1)
        return if (fr + fc <= 1.0) a + (b - a) * fc + (d - a) * fr else e + (d - e) * (1 - fc) + (b - e) * (1 - fr)
    }

    /**
     * 3 x 3 median of the height grid. The terrain tiles hold the MAXIMUM of each ~1.85 km cell of a surface
     * model (right for MORA, wrong for a ground-level view): at VOMM, a 16 m field, single posts read 75, 102
     * and 145 m. The median removes such single-post spikes and keeps real ridges.
     */
    fun despike(h: FloatArray, n: Int): FloatArray {
        if (n < 3) return h.copyOf()
        val out = FloatArray(h.size)
        val w = FloatArray(9)
        for (r in 0 until n) for (c in 0 until n) {
            var k = 0
            for (dr in -1..1) for (dc in -1..1) {
                val rr = (r + dr).coerceIn(0, n - 1); val cc = (c + dc).coerceIn(0, n - 1)
                w[k++] = h[rr * n + cc]
            }
            w.sort()
            out[r * n + c] = w[4]
        }
        return out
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
