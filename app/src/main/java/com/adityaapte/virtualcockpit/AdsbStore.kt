package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.distanceNm
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Data derived in CI from the adsb.lol globe history (ODbL 1.0), published on this app's
 * "adsb-india" release:
 *  - typical as-flown departure/arrival tracks per Indian airport, runway and direction
 *    (NOT published SIDs/STARs; India publishes those only as chart images),
 *  - daily traffic over India (30 s points) for Relive replay, available the day after a flight.
 */
object AdsbStore {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/adsb-india/"
    const val ATTRIBUTION = "Traffic and typical tracks: adsb.lol (ODbL 1.0)"

    data class Typical(val airport: String, val kind: String, val rwy: String, val dir: Int, val n: Int, val spreadNm: Double,
                       val pts: List<Triple<Double, Double, Int>>) {
        val label get() = "${if (kind == "DEP") "DEP" else "ARR"} RWY $rwy · ${if (kind == "DEP") "towards" else "from"} ${dirName(dir)}"
    }

    /** Typical track shown on the map (FMS › PROC). */
    val selected = MutableStateFlow<Typical?>(null)

    private fun dir(ctx: Context) = File(ctx.filesDir, "adsb").apply { mkdirs() }
    private fun typicalFile(ctx: Context) = File(dir(ctx), "india-typical.json")
    fun hasTypical(ctx: Context) = typicalFile(ctx).isFile

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "VirtualCockpit/2")
    }

    /** Downloads the typical-tracks file (a few MB). Returns a short summary. */
    fun fetchTypical(ctx: Context): String {
        val c = open(BASE + "india-typical.json.gz")
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val tmp = File(dir(ctx), "india-typical.json.tmp")
            GZIPInputStream(c.inputStream).use { ins -> tmp.outputStream().use { ins.copyTo(it) } }
            val doc = JSONObject(tmp.readText())
            val n = doc.optJSONObject("airports")?.length() ?: 0
            tmp.renameTo(typicalFile(ctx))
            cache = null
            return "$n Indian airports"
        } finally { c.disconnect() }
    }

    @Volatile private var cache: JSONObject? = null

    fun typical(ctx: Context, icao: String): List<Typical> {
        val doc = cache ?: runCatching { JSONObject(typicalFile(ctx).readText()) }.getOrNull()?.also { cache = it } ?: return emptyList()
        val arr = doc.optJSONObject("airports")?.optJSONArray(icao.uppercase()) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val p = o.optJSONArray("pts") ?: return@mapNotNull null
            Typical(icao.uppercase(), o.optString("kind"), o.optString("rwy"), o.optInt("dir"), o.optInt("n"), o.optDouble("spreadNm"),
                (0 until p.length()).map { j -> p.getJSONArray(j).let { Triple(it.getDouble(0), it.getDouble(1), it.getInt(2)) } })
        }
    }

    // ---------------- traffic for Relive ----------------

    data class Traffic(val hex: String, val callsign: String?, val type: String?, val reg: String?,
                       /** (utcMs, lat, lon, altFt or null on ground) */
                       val pts: List<TrafficPoint>)
    data class TrafficPoint(val utcMs: Long, val lat: Double, val lon: Double, val altFt: Int?, val gsKt: Int, val trk: Int)

    private fun trafficFile(ctx: Context, day: String) = File(dir(ctx), "traffic-india-$day.bin")
    fun hasTraffic(ctx: Context, day: String) = trafficFile(ctx, day).isFile

    /** UTC days ("YYYY-MM-DD") that a time span touches. */
    fun days(t0: Long, t1: Long): List<String> {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        return generateSequence(t0 - t0 % 86_400_000L) { it + 86_400_000L }.takeWhile { it <= t1 }.map { f.format(java.util.Date(it)) }.toList()
    }

    /** Downloads one day's India traffic (tens of MB). Returns false if adsb.lol has not been processed for that day yet. */
    fun fetchTraffic(ctx: Context, day: String): Boolean {
        val c = open(BASE + "traffic-india-$day.bin")
        try {
            if (c.responseCode == 404) return false
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val tmp = File(dir(ctx), "traffic-$day.tmp")
            c.inputStream.use { ins -> tmp.outputStream().use { ins.copyTo(it) } }
            tmp.renameTo(trafficFile(ctx, day))
            return true
        } finally { c.disconnect() }
    }

    /**
     * Other aircraft that came within [radiusNm] of the own track at about the same time.
     * [own] = (utcMs, lat, lon) points of the recorded flight.
     */
    fun near(ctx: Context, own: List<Triple<Long, Double, Double>>, radiusNm: Double = 40.0, maxAircraft: Int = 150): List<Traffic> {
        if (own.size < 2) return emptyList()
        val t0 = own.first().first; val t1 = own.last().first
        // Own position looked up by minute.
        val byMin = own.groupBy { it.first / 60_000 }.mapValues { it.value.first() }
        val out = ArrayList<Traffic>()
        for (day in days(t0, t1)) {
            val f = trafficFile(ctx, day).takeIf { it.isFile } ?: continue
            val dayMs = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(day)!!.time
            GZIPInputStream(f.inputStream(), 1 shl 16).bufferedReader().useLines { lines ->
                for (l in lines) {
                    val o = runCatching { JSONObject(l) }.getOrNull() ?: continue
                    val p = o.optJSONArray("p") ?: continue
                    val pts = ArrayList<TrafficPoint>(p.length())
                    var close = false
                    for (i in 0 until p.length()) {
                        val a = p.getJSONArray(i)
                        val t = dayMs + a.getLong(0) * 1000
                        if (t < t0 - 600_000 || t > t1 + 600_000) continue
                        val lat = a.getInt(1) / 1e4; val lon = a.getInt(2) / 1e4
                        val alt = a.getInt(3).let { if (it < 0) null else it * 100 }
                        pts += TrafficPoint(t, lat, lon, alt, a.getInt(4), a.getInt(5))
                        if (!close) {
                            val me = byMin[t / 60_000] ?: byMin[t / 60_000 - 1] ?: byMin[t / 60_000 + 1]
                            if (me != null && distanceNm(me.second, me.third, lat, lon) < radiusNm) close = true
                        }
                    }
                    if (close && pts.size >= 2) out += Traffic(o.optString("h"), o.optString("c").ifBlank { null }, o.optString("t").ifBlank { null },
                        o.optString("r").ifBlank { null }, pts)
                }
            }
        }
        return out.sortedBy { tr -> tr.pts.minOf { pt -> byMin[pt.utcMs / 60_000]?.let { distanceNm(it.second, it.third, pt.lat, pt.lon) } ?: 999.0 } }
            .take(maxAircraft)
    }

    private fun dirName(d: Int) = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((d % 360) + 22) / 45) % 8]
}
