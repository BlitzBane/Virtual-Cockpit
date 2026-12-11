package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.navmath.FlightTrack
import com.adityaapte.virtualcockpit.navmath.MPS_TO_KT
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import com.adityaapte.virtualcockpit.navmath.TrackPoint
import com.adityaapte.virtualcockpit.navmath.TrackStats
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure (Android-free) helpers behind the Relive replay map, the profile chart and the share card.
 * Kept separate so they are unit-tested on the JVM and every input edge (empty, one point, nulls) is covered.
 */
object FlightReplay {

    /** At most [max] indices into a list of [size], evenly spread, always including the first and last. */
    fun decimate(size: Int, max: Int): IntArray {
        if (size <= 0) return IntArray(0)
        if (size <= max || max < 2) return IntArray(size) { it }
        return IntArray(max) { i -> ((i.toLong() * (size - 1)) / (max - 1)).toInt() }
    }

    /** Index of the last point at or before [utcMs] (binary search; points are time-ordered). */
    fun indexAt(points: List<TrackPoint>, utcMs: Long): Int {
        if (points.isEmpty()) return 0
        var lo = 0; var hi = points.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (points[mid].utcMs <= utcMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** One chart sample: time fraction 0..1, altitude ft and ground speed kt (null when not recorded). */
    data class Sample(val t: Float, val altFt: Double?, val gsKt: Double?)

    fun profile(points: List<TrackPoint>, max: Int = 600): List<Sample> {
        if (points.isEmpty()) return emptyList()
        val t0 = points.first().utcMs
        val span = max(1L, points.last().utcMs - t0).toFloat()
        return decimate(points.size, max).map { i ->
            val p = points[i]
            Sample((p.utcMs - t0) / span, p.altM?.let { it * M_TO_FT }, p.speedMps?.let { it * MPS_TO_KT })
        }
    }

    /**
     * Best climb and descent rates sustained over [windowS] seconds, ft/min, from recorded altitude.
     * Null when the recording has no altitude spanning a full window.
     */
    fun sustainedRatesFpm(points: List<TrackPoint>, windowS: Int = 60): Pair<Double, Double>? {
        val alt = points.filter { it.altM != null }
        if (alt.size < 2) return null
        var best = 0.0; var worst = 0.0; var j = 0; var found = false
        for (i in alt.indices) {
            while (j < alt.size && alt[j].utcMs - alt[i].utcMs < windowS * 1000L) j++
            if (j >= alt.size) break
            val dt = (alt[j].utcMs - alt[i].utcMs) / 60_000.0
            if (dt <= 0 || dt > windowS * 3 / 60.0) continue // skip across GPS gaps
            val r = (alt[j].altM!! - alt[i].altM!!) * M_TO_FT / dt
            best = max(best, r); worst = minOf(worst, r); found = true
        }
        return if (found) best to -worst else null
    }

    /** One share-card stat: only real recorded values make it in. */
    data class Stat(val label: String, val value: String)

    /**
     * The share card's stat grid, in display order. Missing values are dropped rather than shown as
     * dashes or made up, so a short recording simply has fewer tiles.
     */
    fun cardStats(
        stats: TrackStats?,
        phases: List<FlightTrack.PhaseSpan>,
        points: List<TrackPoint>,
        touchdownG: String? = null,
        turbulenceMin: Int? = null,
    ): List<Stat> {
        val out = mutableListOf<Stat>()
        stats?.let { s ->
            if (s.distanceNm > 0.5) out += Stat("DISTANCE", "${"%,d".format(s.distanceNm.roundToInt())} NM")
            out += Stat(if (s.airborneS != null) "AIRBORNE" else "RECORDED", hm(s.airborneS ?: s.durationS))
            s.maxAltFt?.takeIf { it > 0 }?.let { out += Stat("MAX ALT", if (it >= 10_000) "FL%03d".format((it / 100).roundToInt()) else "%,d FT".format((it / 10).roundToInt() * 10)) }
            s.maxGsKt?.takeIf { it > 0 }?.let { out += Stat("MAX GS", "${it.roundToInt()} KT") }
        }
        cruiseFl(phases)?.let { out += Stat("CRUISE", it) }
        sustainedRatesFpm(points)?.let { (up, down) ->
            if (up >= 300) out += Stat("BEST CLIMB", "%,d FPM".format((up / 50).roundToInt() * 50))
            if (down >= 300) out += Stat("BEST DESCENT", "%,d FPM".format((down / 50).roundToInt() * 50))
        }
        touchdownG?.takeIf { it.isNotBlank() }?.let { out += Stat("TOUCHDOWN", "$it G") }
        turbulenceMin?.let { out += Stat("TURBULENCE", "$it MIN MOD+") }
        return out
    }

    /** Longest cruise span's level, e.g. FL350; null without a cruise phase. */
    fun cruiseFl(phases: List<FlightTrack.PhaseSpan>): String? =
        phases.filter { it.phase == FlightTrack.Phase.CRUISE }.maxByOrNull { it.durationS }?.altFt
            ?.let { "FL%03d".format(((it / 100) / 10).roundToInt() * 10) }

    /** Altitude sparkline as (x, y) in 0..1 (y up), [n] points; empty when altitude is never recorded. */
    fun sparkline(points: List<TrackPoint>, n: Int = 160): List<Pair<Float, Float>> {
        val s = profile(points, n).filter { it.altFt != null }
        if (s.size < 2) return emptyList()
        val lo = s.minOf { it.altFt!! }; val hi = s.maxOf { it.altFt!! }
        val range = max(1.0, hi - lo)
        return s.map { it.t to ((it.altFt!! - lo) / range).toFloat() }
    }

    /** Equirectangular fit of a track into a w x h box (north up), with [pad]. Returns x/y pairs. */
    fun project(points: List<Pair<Double, Double>>, w: Float, h: Float, pad: Float): List<Pair<Float, Float>> {
        if (points.isEmpty()) return emptyList()
        val n = points.maxOf { it.first }; val s = points.minOf { it.first }
        val lons = unwrap(points.map { it.second })
        val e = lons.max(); val wl = lons.min()
        val k = kotlin.math.cos(Math.toRadians((n + s) / 2))
        val sx = max((e - wl) * k, 1e-6); val sy = max(n - s, 1e-6)
        val scale = minOf((w - 2 * pad) / sx, (h - 2 * pad) / sy)
        val ox = (w - sx * scale) / 2; val oy = (h - sy * scale) / 2
        return points.indices.map { i -> (ox + (lons[i] - wl) * k * scale).toFloat() to (oy + (n - points[i].first) * scale).toFloat() }
    }

    /** Longitudes made continuous across the antimeridian (179 → -179 becomes 179 → 181). */
    fun unwrap(lons: List<Double>): List<Double> {
        if (lons.isEmpty()) return lons
        val out = ArrayList<Double>(lons.size); var off = 0.0; out += lons[0]
        for (i in 1 until lons.size) {
            val d = lons[i] - lons[i - 1]
            if (d > 180) off -= 360 else if (d < -180) off += 360
            out += lons[i] + off
        }
        return out
    }

    fun hm(s: Long) = "%d:%02d".format(s / 3600, (s % 3600) / 60)

    /** Readout for the profile cursor: "FL350" above 10,000 ft, else "8,420 ft". */
    fun altLabel(ft: Double?): String = when {
        ft == null -> "—"
        abs(ft) >= 10_000 -> "FL%03d".format((ft / 100).roundToInt())
        else -> "%,d ft".format((ft / 10).roundToInt() * 10)
    }
}
