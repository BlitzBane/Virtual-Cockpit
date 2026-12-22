package com.adityaapte.virtualcockpit.navmath

import kotlin.math.cos
import kotlin.math.roundToInt

/** Helpers for METAR/TAF text (aviationweather.gov, raw format) and winds aloft. */
object Weather {
    /**
     * Splits aviationweather.gov raw output into one report per station (the first, i.e. latest,
     * for each). Reports start with "METAR"/"SPECI"/"TAF" or the station code; TAF continuation
     * lines are indented.
     */
    fun latestByStation(raw: String, stations: Collection<String>): Map<String, String> {
        val reports = mutableListOf<StringBuilder>()
        for (line in raw.lines()) {
            if (line.isBlank()) continue
            val continuation = line.first().isWhitespace() && reports.isNotEmpty()
            if (continuation) reports.last().append(' ').append(line.trim())
            else reports += StringBuilder(line.trim())
        }
        val wanted = stations.map { it.uppercase() }.toSet()
        val out = LinkedHashMap<String, String>()
        for (r in reports) {
            val tokens = r.split(' ').filter { it.isNotEmpty() }
            val st = tokens.take(4).firstOrNull { it in wanted } ?: continue
            if (st !in out) out[st] = r.toString().replace(Regex("\\s+"), " ").trim()
        }
        return out
    }

    /** Pressure level to the flight level it sits near in the standard atmosphere. */
    fun flightLevel(hPa: Int): Int = when (hPa) {
        850 -> 50; 700 -> 100; 500 -> 180; 400 -> 240; 300 -> 300; 250 -> 340; 200 -> 390; 150 -> 450
        else -> 0
    }

    /** Component of a wind (FROM dirDeg at kt) along a course: positive = tailwind. */
    fun tailwindKt(windFromDeg: Double, windKt: Double, courseDeg: Double): Double =
        -windKt * cos(Math.toRadians(windFromDeg - courseDeg))

    /** "270/85" style; direction rounded to 10 degrees like aviation forecasts. */
    fun formatWind(dirDeg: Double, kt: Double): String {
        val d = ((dirDeg / 10).roundToInt() * 10).let { if (it == 0) 360 else if (it > 360) it - 360 else it }
        return "%03d/%d".format(java.util.Locale.US, d, kt.roundToInt())
    }

    /** Index of the hourly slot nearest a time (epoch ms), given slot start times (epoch ms). */
    fun nearestHour(times: List<Long>, nowMs: Long): Int =
        if (times.isEmpty()) -1 else times.indices.minByOrNull { kotlin.math.abs(times[it] - nowMs) }!!
}
