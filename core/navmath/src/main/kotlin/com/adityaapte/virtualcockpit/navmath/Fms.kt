package com.adityaapte.virtualcockpit.navmath

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Airliner-style performance and progress estimates. Rules of thumb, clearly not an FMS. */
object Fms {
    const val FT_PER_NM_3DEG = 318.0   // 3 deg path: tan(3 deg) * 6076 ft

    /** Distance before the destination to start a [angleDeg] descent from [cruiseFt] to [destElevFt] (+ [levelOffNm]). */
    fun todDistNm(cruiseFt: Double, destElevFt: Double, angleDeg: Double = 3.0, levelOffNm: Double = 10.0): Double =
        ((cruiseFt - destElevFt).coerceAtLeast(0.0) / (6076.0 * kotlin.math.tan(Math.toRadians(angleDeg)))) + levelOffNm

    /** Altitude above (+) or below (−) a 3 deg path to the destination, with [levelOffNm] flat before it. */
    fun vdevFt(altFt: Double, distToGoNm: Double, destElevFt: Double, levelOffNm: Double = 10.0): Double =
        altFt - (destElevFt + (distToGoNm - levelOffNm).coerceAtLeast(0.0) * FT_PER_NM_3DEG + 1500.0 * (distToGoNm.coerceAtMost(levelOffNm) / levelOffNm))

    /** Distance to the top of climb at the present climb rate, or null when not climbing. */
    fun tocDistNm(altFt: Double, cruiseFt: Double, vsFpm: Double?, gsKt: Double?): Double? {
        if (vsFpm == null || gsKt == null || vsFpm < 300 || altFt >= cruiseFt - 200) return null
        return (cruiseFt - altFt) / vsFpm / 60.0 * gsKt
    }

    // ---- ISA, TAS, Mach ----
    fun isaTempC(altFt: Double): Double = if (altFt <= 36089) 15.0 - 1.98 * altFt / 1000.0 else -56.5
    fun speedOfSoundKt(oatC: Double): Double = 38.967854 * sqrt(oatC + 273.15)
    fun mach(tasKt: Double, oatC: Double): Double = tasKt / speedOfSoundKt(oatC)

    /** True airspeed and heading from ground vector and wind (FROM [windFromDeg]). Returns (TAS kt, heading true deg). */
    fun airVector(gsKt: Double, trackTrueDeg: Double, windFromDeg: Double, windKt: Double): Pair<Double, Double> {
        val gx = gsKt * sin(Math.toRadians(trackTrueDeg)); val gy = gsKt * cos(Math.toRadians(trackTrueDeg))
        val wTo = Math.toRadians(windFromDeg + 180.0)
        val wx = windKt * sin(wTo); val wy = windKt * cos(wTo)
        val ax = gx - wx; val ay = gy - wy
        return hypot(ax, ay) to ((Math.toDegrees(atan2(ax, ay)) + 360.0) % 360.0)
    }

    /** Linear interpolation of (dir, kt, tempC) between pressure levels by flight level. Dir via vector mean. */
    fun interpolate(levels: List<Triple<Int, Pair<Double, Double>, Double>>, fl: Int): Triple<Double, Double, Double>? {
        val s = levels.sortedBy { it.first }
        if (s.isEmpty()) return null
        val lo = s.lastOrNull { it.first <= fl } ?: s.first()
        val hi = s.firstOrNull { it.first >= fl } ?: s.last()
        val t = if (hi.first == lo.first) 0.0 else (fl - lo.first).toDouble() / (hi.first - lo.first)
        fun uv(d: Double, k: Double) = (k * sin(Math.toRadians(d))) to (k * cos(Math.toRadians(d)))
        val (u1, v1) = uv(lo.second.first, lo.second.second); val (u2, v2) = uv(hi.second.first, hi.second.second)
        val u = u1 + (u2 - u1) * t; val v = v1 + (v2 - v1) * t
        val dir = (Math.toDegrees(atan2(u, v)) + 360.0) % 360.0
        return Triple(dir, hypot(u, v), lo.third + (hi.third - lo.third) * t)
    }

    /** Equal-time point from A on the A->B leg given ground speeds toward B (out) and back toward A (home). */
    fun etpFromANm(distNm: Double, gsOutKt: Double, gsHomeKt: Double): Double = distNm * gsHomeKt / (gsOutKt + gsHomeKt)

    // ---- Sun ----
    /** Solar elevation (deg) at a time and place (NOAA approximation, ±0.1 deg). */
    fun sunElevationDeg(epochMs: Long, lat: Double, lon: Double): Double {
        val jd = epochMs / 86_400_000.0 + 2440587.5
        val n = jd - 2451545.0
        val l = Math.toRadians((280.460 + 0.9856474 * n) % 360.0)
        val g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val lambda = l + Math.toRadians(1.915) * sin(g) + Math.toRadians(0.020) * sin(2 * g)
        val eps = Math.toRadians(23.439 - 0.0000004 * n)
        val dec = asin(sin(eps) * sin(lambda))
        val ra = atan2(cos(eps) * sin(lambda), cos(lambda))
        val gmst = (18.697374558 + 24.06570982441908 * n) % 24.0
        val lst = Math.toRadians(gmst * 15.0 + lon)
        val ha = lst - ra
        val la = Math.toRadians(lat)
        return Math.toDegrees(asin(sin(la) * sin(dec) + cos(la) * cos(dec) * cos(ha)))
    }

    /** Solar azimuth (deg true, 0 = north, clockwise) at a time and place. */
    fun sunAzimuthDeg(epochMs: Long, lat: Double, lon: Double): Double {
        val jd = epochMs / 86_400_000.0 + 2440587.5
        val n = jd - 2451545.0
        val l = Math.toRadians((280.460 + 0.9856474 * n) % 360.0)
        val g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val lambda = l + Math.toRadians(1.915) * sin(g) + Math.toRadians(0.020) * sin(2 * g)
        val eps = Math.toRadians(23.439 - 0.0000004 * n)
        val dec = asin(sin(eps) * sin(lambda))
        val ra = atan2(cos(eps) * sin(lambda), cos(lambda))
        val gmst = (18.697374558 + 24.06570982441908 * n) % 24.0
        val ha = Math.toRadians(gmst * 15.0 + lon) - ra
        val la = Math.toRadians(lat)
        val az = Math.toDegrees(atan2(-sin(ha), kotlin.math.tan(dec) * cos(la) - sin(la) * cos(ha)))
        return (az + 360.0) % 360.0
    }

    /** Where the sun is relative to the nose: clock position (1-12) and side ("LEFT"/"RIGHT"/"AHEAD"/"BEHIND"). */
    fun sunClock(sunAzDeg: Double, trackDeg: Double): Pair<Int, String> {
        val rel = ((sunAzDeg - trackDeg) % 360.0 + 360.0) % 360.0
        val clock = ((rel / 30.0).roundToIntSafe().let { if (it == 0) 12 else it })
        val side = when { rel < 15 || rel > 345 -> "AHEAD"; rel in 165.0..195.0 -> "BEHIND"; rel < 180 -> "RIGHT"; else -> "LEFT" }
        return clock to side
    }
    private fun Double.roundToIntSafe(): Int = kotlin.math.round(this).toInt() % 12

    /** Apparent horizon dip (deg) seen from [altFt] (with standard refraction). */
    fun horizonDipDeg(altFt: Double): Double = 0.0293 * sqrt((altFt * 0.3048).coerceAtLeast(0.0))

    /**
     * Next sunrise or sunset at this place and altitude within [hours]: the time the sun's upper limb
     * crosses the dipped horizon. Returns (epochMs, isSunrise) or null.
     */
    fun nextSunEvent(nowMs: Long, lat: Double, lon: Double, altFt: Double, hours: Int = 24): Pair<Long, Boolean>? {
        val h0 = -0.833 - horizonDipDeg(altFt)
        var prev = sunElevationDeg(nowMs, lat, lon) - h0
        var t = nowMs
        val step = 60_000L
        repeat(hours * 60) {
            t += step
            val e = sunElevationDeg(t, lat, lon) - h0
            if (prev < 0 && e >= 0) return t to true
            if (prev >= 0 && e < 0) return t to false
            prev = e
        }
        return null
    }

    /** Sub-solar point (lat = declination, lon) at a time. */
    fun subsolar(epochMs: Long): Pair<Double, Double> {
        val n = epochMs / 86_400_000.0 + 2440587.5 - 2451545.0
        val l = Math.toRadians((280.460 + 0.9856474 * n) % 360.0)
        val g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val lambda = l + Math.toRadians(1.915) * sin(g) + Math.toRadians(0.020) * sin(2 * g)
        val eps = Math.toRadians(23.439 - 0.0000004 * n)
        val dec = asin(sin(eps) * sin(lambda))
        val ra = atan2(cos(eps) * sin(lambda), cos(lambda))
        val gmst = ((18.697374558 + 24.06570982441908 * n) % 24.0) * 15.0
        var lon = Math.toDegrees(ra) - gmst
        lon = ((lon + 540.0) % 360.0) - 180.0
        return Math.toDegrees(dec) to lon
    }

    /** Night-side polygon (lon, lat ring) for a map overlay: terminator line closed over the dark pole. */
    fun nightPolygon(epochMs: Long, stepDeg: Double = 2.0): List<Pair<Double, Double>> {
        val (dec, sLon) = subsolar(epochMs)
        val d = if (kotlin.math.abs(dec) < 0.01) 0.01 else dec
        val pts = mutableListOf<Pair<Double, Double>>()
        var lon = -180.0
        while (lon <= 180.0) {
            val lat = Math.toDegrees(kotlin.math.atan(-cos(Math.toRadians(lon - sLon)) / kotlin.math.tan(Math.toRadians(d))))
            pts += lon to lat.coerceIn(-85.0, 85.0)
            lon += stepDeg
        }
        val pole = if (d > 0) -85.0 else 85.0     // the pole in darkness
        return pts + listOf(180.0 to pole, -180.0 to pole) + pts.first()
    }

    @Suppress("unused") private val unusedPi = PI + acos(1.0)
}
