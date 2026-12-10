package com.adityaapte.virtualcockpit.navmath

import java.time.Instant
import kotlin.math.max

/** One recorded position (from the recorder's FIX lines). */
data class TrackPoint(
    val utcMs: Long,
    val lat: Double,
    val lon: Double,
    /** MSL when the phone gave it, else ellipsoid height, metres. */
    val altM: Double?,
    val speedMps: Double?,
    val trackDeg: Double?,
    val accuracyM: Double?
)

data class TrackStats(
    val startUtcMs: Long,
    val endUtcMs: Long,
    val distanceNm: Double,
    val maxGsKt: Double?,
    val maxAltFt: Double?,
    /** First and last moment above [airborneKt], or null when the speed never got there. */
    val takeoffUtcMs: Long?,
    val landingUtcMs: Long?,
    val gapCount: Int,
    val longestGapS: Long
) {
    val durationS: Long get() = (endUtcMs - startUtcMs) / 1000
    val airborneS: Long? get() = if (takeoffUtcMs != null && landingUtcMs != null) (landingUtcMs - takeoffUtcMs) / 1000 else null
}

object FlightTrack {

    /**
     * Parses recorder lines. Uses the GNSS ("gps") fixes when there are any, otherwise the fused ones,
     * and keeps at most one point per [minSpacingMs].
     * FIX,elapsedMs,utcMs,provider,lat,lon,ellipsoidM,mslM,accM,vAccM,speedMps,speedAccMps,bearingDeg,bearingAccDeg
     */
    fun parse(lines: Sequence<String>, minSpacingMs: Long = 1000): List<TrackPoint> {
        val gps = ArrayList<TrackPoint>()
        val other = ArrayList<TrackPoint>()
        for (line in lines) {
            if (!line.startsWith("FIX,")) continue
            val c = line.split(',')
            if (c.size < 13) continue
            val utc = c[2].toLongOrNull() ?: continue
            val lat = c[4].toDoubleOrNull() ?: continue
            val lon = c[5].toDoubleOrNull() ?: continue
            if (kotlin.math.abs(lat) < 1e-4 && kotlin.math.abs(lon) < 1e-4) continue
            val p = TrackPoint(
                utcMs = utc, lat = lat, lon = lon,
                altM = c[7].toDoubleOrNull() ?: c[6].toDoubleOrNull(),
                speedMps = c[10].toDoubleOrNull(),
                trackDeg = c[12].toDoubleOrNull(),
                accuracyM = c[8].toDoubleOrNull()
            )
            if (c[3] == "gps") gps += p else other += p
        }
        val src = (if (gps.isNotEmpty()) gps else other).sortedBy { it.utcMs }
        val out = ArrayList<TrackPoint>(src.size)
        for (p in src) {
            val last = out.lastOrNull()
            if (last == null || p.utcMs - last.utcMs >= minSpacingMs) out += p
        }
        return out
    }

    fun stats(points: List<TrackPoint>, airborneKt: Double = 50.0, gapS: Long = 10): TrackStats? {
        if (points.isEmpty()) return null
        var dist = 0.0
        var maxGs: Double? = null
        var maxAlt: Double? = null
        var takeoff: Long? = null
        var landing: Long? = null
        var gaps = 0
        var longest = 0L
        for (i in points.indices) {
            val p = points[i]
            if (i > 0) {
                val q = points[i - 1]
                dist += distanceNm(q.lat, q.lon, p.lat, p.lon)
                val dt = (p.utcMs - q.utcMs) / 1000
                if (dt > gapS) { gaps++; longest = max(longest, dt) }
            }
            p.speedMps?.let { s ->
                val kt = s * MPS_TO_KT
                maxGs = max(maxGs ?: 0.0, kt)
                if (kt >= airborneKt) { if (takeoff == null) takeoff = p.utcMs; landing = p.utcMs }
            }
            p.altM?.let { a -> maxAlt = max(maxAlt ?: -1e9, a * M_TO_FT) }
        }
        return TrackStats(points.first().utcMs, points.last().utcMs, dist, maxGs, maxAlt, takeoff, landing, gaps, longest)
    }

    enum class Phase { TAXI, TAKEOFF, CLIMB, CRUISE, DESCENT, LANDING }
    data class PhaseSpan(val phase: Phase, val startMs: Long, val endMs: Long, val altFt: Double?) {
        val durationS: Long get() = (endMs - startMs) / 1000
    }

    /**
     * Splits a track into phases from GPS speed and the altitude trend over a 60 s window:
     * TAXI on the ground, TAKEOFF / LANDING for the first / last 60 s above [airborneKt],
     * CLIMB / DESCENT when the trend exceeds [trendFpm], CRUISE otherwise. Short blips
     * (< 90 s) merge into the previous span.
     */
    fun phases(points: List<TrackPoint>, airborneKt: Double = 50.0, trendFpm: Double = 300.0): List<PhaseSpan> {
        if (points.size < 2) return emptyList()
        val st = stats(points, airborneKt) ?: return emptyList()
        val to = st.takeoffUtcMs; val ld = st.landingUtcMs
        fun altFt(p: TrackPoint) = p.altM?.let { it * M_TO_FT }
        val raw = ArrayList<Pair<Phase, TrackPoint>>(points.size)
        var j = 0
        for (i in points.indices) {
            val p = points[i]
            while (j < i && p.utcMs - points[j].utcMs > 60_000) j++
            val a0 = altFt(points[j]); val a1 = altFt(p)
            val dtMin = (p.utcMs - points[j].utcMs) / 60_000.0
            val trend = if (a0 != null && a1 != null && dtMin > 0.25) (a1 - a0) / dtMin else 0.0
            val airborne = to != null && ld != null && p.utcMs in to..ld
            val ph = when {
                !airborne -> Phase.TAXI
                p.utcMs - to!! < 60_000 -> Phase.TAKEOFF
                ld!! - p.utcMs < 60_000 -> Phase.LANDING
                trend > trendFpm -> Phase.CLIMB
                trend < -trendFpm -> Phase.DESCENT
                else -> Phase.CRUISE
            }
            raw += ph to p
        }
        val spans = ArrayList<PhaseSpan>()
        for ((ph, p) in raw) {
            val last = spans.lastOrNull()
            if (last != null && last.phase == ph) spans[spans.size - 1] = last.copy(endMs = p.utcMs, altFt = maxOf(last.altFt ?: -1e9, altFt(p) ?: -1e9).takeIf { it > -1e8 })
            else spans += PhaseSpan(ph, last?.endMs ?: p.utcMs, p.utcMs, altFt(p))
        }
        // Merge blips into the previous span, then join neighbours of the same phase.
        val merged = ArrayList<PhaseSpan>()
        for (s in spans) {
            val last = merged.lastOrNull()
            if (last != null && (s.durationS < 90 && s.phase != Phase.TAKEOFF && s.phase != Phase.LANDING || last.phase == s.phase))
                merged[merged.size - 1] = last.copy(endMs = s.endMs, altFt = listOfNotNull(last.altFt, s.altFt).maxOrNull())
            else merged += s
        }
        return merged
    }

    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun toGpx(points: List<TrackPoint>, name: String): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<gpx version="1.1" creator="Virtual Cockpit" xmlns="http://www.topografix.com/GPX/1/1">""").append('\n')
        append("<trk><name>").append(esc(name)).append("</name><trkseg>\n")
        for (p in points) {
            append("""<trkpt lat="%.7f" lon="%.7f">""".format(java.util.Locale.US, p.lat, p.lon))
            p.altM?.let { append("<ele>%.1f</ele>".format(java.util.Locale.US, it)) }
            append("<time>").append(iso(p.utcMs)).append("</time></trkpt>\n")
        }
        append("</trkseg></trk></gpx>\n")
    }

    /** KML with absolute altitude, so Google Earth draws the flight in 3D. */
    fun toKml(points: List<TrackPoint>, name: String): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>""").append(esc(name)).append("</name>\n")
        append("""<Style id="t"><LineStyle><color>ffd95aff</color><width>3</width></LineStyle></Style>""").append('\n')
        append("<Placemark><name>").append(esc(name)).append("</name><styleUrl>#t</styleUrl>")
        append("<LineString><extrude>0</extrude><altitudeMode>absolute</altitudeMode><coordinates>\n")
        for (p in points) {
            append("%.7f,%.7f,%.1f\n".format(java.util.Locale.US, p.lon, p.lat, p.altM ?: 0.0))
        }
        append("</coordinates></LineString></Placemark></Document></kml>\n")
    }
}
