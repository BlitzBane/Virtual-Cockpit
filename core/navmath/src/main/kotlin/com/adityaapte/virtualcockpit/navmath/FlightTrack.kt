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
