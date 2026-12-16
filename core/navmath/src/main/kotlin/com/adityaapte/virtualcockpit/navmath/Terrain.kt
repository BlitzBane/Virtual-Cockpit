package com.adityaapte.virtualcockpit.navmath

import kotlin.math.ceil
import kotlin.math.floor

/** Terrain along a route from sampled elevations: profile, MORA-style clearances, TAWS colours. */
object Terrain {
    /** A sample point: distance along the route, perpendicular offset (NM, + right), position. */
    data class Sample(val alongNm: Double, val offsetNm: Double, val lat: Double, val lon: Double)

    /** Points along a polyline every [stepNm], at each of [offsetsNm] to the side of track. */
    fun samples(pts: List<Pair<Double, Double>>, stepNm: Double = 2.0, offsetsNm: List<Double> = listOf(-10.0, -5.0, 0.0, 5.0, 10.0)): List<Sample> {
        val out = mutableListOf<Sample>()
        var base = 0.0
        for (i in 0 until pts.size - 1) {
            val (la1, lo1) = pts[i]; val (la2, lo2) = pts[i + 1]
            val len = distanceNm(la1, lo1, la2, lo2)
            val n = kotlin.math.max(1, ceil(len / stepNm).toInt())
            for (k in (if (i == 0) 0 else 1)..n) {
                val f = k.toDouble() / n
                val (la, lo) = intermediatePoint(la1, lo1, la2, lo2, f)
                val trk = initialBearingDeg(la, lo, la2, lo2).takeIf { f < 1.0 } ?: initialBearingDeg(la1, lo1, la2, lo2)
                for (o in offsetsNm) {
                    if (o == 0.0) out += Sample(base + f * len, 0.0, la, lo)
                    else {
                        val p = destinationPoint(la, lo, trk + if (o > 0) 90.0 else -90.0, kotlin.math.abs(o) * 1852.0)
                        out += Sample(base + f * len, o, p.lat, p.lon)
                    }
                }
            }
            base += len
        }
        return out
    }

    /** Highest elevation (ft) across the corridor at each along-track distance. */
    fun profile(samples: List<Sample>, elevFt: List<Double>): List<Pair<Double, Double>> =
        samples.indices.groupBy { samples[it].alongNm }.map { (a, idx) -> a to idx.maxOf { elevFt[it].coerceAtLeast(0.0) } }.sortedBy { it.first }

    /** MORA rule: 1,000 ft above terrain up to 5,000 ft, else 2,000 ft; rounded up to 100 ft. */
    fun mora(maxElevFt: Double): Int {
        val m = maxElevFt.coerceAtLeast(0.0)
        return (ceil((m + if (m <= 5000) 1000 else 2000) / 100.0) * 100).toInt()
    }

    /** Grid-MORA style: one value per 1x1 degree cell containing samples. Key = "lat,lon" of SW corner. */
    fun gridMora(samples: List<Sample>, elevFt: List<Double>): Map<Pair<Int, Int>, Int> {
        val mx = HashMap<Pair<Int, Int>, Double>()
        samples.forEachIndexed { i, s ->
            val k = floor(s.lat).toInt() to floor(s.lon).toInt()
            mx[k] = maxOf(mx[k] ?: 0.0, elevFt[i])
        }
        return mx.mapValues { mora(it.value) }
    }

    enum class Taws { NONE, CAUTION, WARNING }
    /** TAWS-style colour of terrain relative to the aircraft: red within 500 ft below or above, amber within 2,000 ft below. */
    fun taws(terrainFt: Double, aircraftFt: Double): Taws = when {
        terrainFt >= aircraftFt - 500 -> Taws.WARNING
        terrainFt >= aircraftFt - 2000 -> Taws.CAUTION
        else -> Taws.NONE
    }
}
