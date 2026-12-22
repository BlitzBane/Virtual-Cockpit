package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.Weather
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.intermediatePoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Weather saved into the Flight Pack so it can be read in airplane mode:
 * METAR/TAF from aviationweather.gov (NOAA, public domain) per airport, and forecast winds and
 * temperatures aloft along the route from Open-Meteo (CC BY 4.0). Both are free, no key.
 * Forecasts, not observations in flight: shown with their age.
 */
object WeatherStore {
    private const val UA = "VirtualCockpit/2 (Android flight companion)"
    private const val AWC = "https://aviationweather.gov/api/data"
    private const val OPEN_METEO = "https://api.open-meteo.com/v1/forecast"
    /** Pseudo pressure level for the surface values; Weather.flightLevel maps it to FL000. */
    const val SURFACE = 1013
    val LEVELS = listOf(500, 300, 250, 200)          // ~FL180, FL300, FL340, FL390
    const val FRESH_MS = 45 * 60_000L

    data class AirportWx(val icao: String, val metar: String?, val taf: String?, val fetchedMs: Long)
    data class LevelSeries(val hPa: Int, val dir: List<Double>, val kt: List<Double>, val tempC: List<Double>)
    data class WindPoint(val fraction: Double, val lat: Double, val lon: Double, val levels: List<LevelSeries>)
    data class RouteWinds(val fetchedMs: Long, val courseDeg: Double, val times: List<Long>, val points: List<WindPoint>)

    private fun dir(ctx: Context) = File(ctx.filesDir, "wx").apply { mkdirs() }
    private fun airportFile(ctx: Context, icao: String) = File(dir(ctx), "${icao.uppercase()}.json")
    private fun routeFile(ctx: Context, planId: String) = File(dir(ctx), "route_$planId.json")

    fun isFresh(ctx: Context, p: FlightPlan): Boolean {
        val now = System.currentTimeMillis()
        val a = listOf(p.from.ident, p.to.ident).all { (airport(ctx, it)?.fetchedMs ?: 0) > now - FRESH_MS }
        return a && (route(ctx, p.id)?.fetchedMs ?: 0) > now - FRESH_MS
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 30000
            setRequestProperty("User-Agent", UA)
        }
        try {
            if (conn.responseCode == 204) return ""
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().readText()
        } finally { conn.disconnect() }
    }

    /** Fetches METAR/TAF for both airports and winds aloft along the route. Returns a summary. */
    fun fetch(ctx: Context, p: FlightPlan): String {
        val ids = listOf(p.from.ident, p.to.ident).distinct()
        val q = URLEncoder.encode(ids.joinToString(","), "UTF-8")
        val metars = Weather.latestByStation(get("$AWC/metar?ids=$q&format=raw&hours=3"), ids)
        val tafs = Weather.latestByStation(get("$AWC/taf?ids=$q&format=raw"), ids)
        val now = System.currentTimeMillis()
        for (id in ids) {
            val old = airport(ctx, id)
            // An empty answer must not wipe the report already saved (its age keeps showing).
            if (metars[id] == null && tafs[id] == null && old != null) continue
            airportFile(ctx, id).writeTextAtomic(JSONObject().put("icao", id).put("metar", metars[id]).put("taf", tafs[id] ?: old?.taf)
                .put("fetchedMs", now).toString())
        }
        val winds = fetchWinds(ctx, p)
        val n = metars.size + tafs.size
        return "$n of ${ids.size * 2} reports" + (if (winds) " · winds aloft" else "")
    }

    private fun fetchWinds(ctx: Context, p: FlightPlan): Boolean {
        val fr = listOf(0.0, 0.25, 0.5, 0.75, 1.0)
        val pts = fr.map { intermediatePoint(p.from.lat, p.from.lon, p.to.lat, p.to.lon, it) }
        // Plus the surface (10 m wind, 2 m temperature), stored as level SURFACE = FL000, so air data near the ground is right.
        val vars = LEVELS.flatMap { l -> listOf("wind_speed_${l}hPa", "wind_direction_${l}hPa", "temperature_${l}hPa") } +
            listOf("wind_speed_10m", "wind_direction_10m", "temperature_2m")
        val url = OPEN_METEO + "?latitude=" + pts.joinToString(",") { "%.3f".format(java.util.Locale.US, it.first) } +
            "&longitude=" + pts.joinToString(",") { "%.3f".format(java.util.Locale.US, it.second) } +
            "&hourly=" + vars.joinToString(",") + "&wind_speed_unit=kn&forecast_days=3&timeformat=unixtime&timezone=GMT"
        val body = get(url).trim()
        val arr = if (body.startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
        var times = emptyList<Long>()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val h = arr.getJSONObject(i).getJSONObject("hourly")
            if (i == 0) times = h.getJSONArray("time").let { t -> List(t.length()) { t.getLong(it) * 1000 } }
            val lv = JSONObject()
            for (l in LEVELS) lv.put("$l", JSONObject()
                .put("dir", h.optJSONArray("wind_direction_${l}hPa"))
                .put("kt", h.optJSONArray("wind_speed_${l}hPa"))
                .put("t", h.optJSONArray("temperature_${l}hPa")))
            lv.put("$SURFACE", JSONObject().put("dir", h.optJSONArray("wind_direction_10m")).put("kt", h.optJSONArray("wind_speed_10m"))
                .put("t", h.optJSONArray("temperature_2m")))
            out.put(JSONObject().put("f", fr.getOrElse(i) { 0.0 }).put("lat", pts.getOrNull(i)?.first ?: 0.0)
                .put("lon", pts.getOrNull(i)?.second ?: 0.0).put("levels", lv))
        }
        if (times.isEmpty()) error("Open-Meteo returned no hours")
        val crs = initialBearingDeg(p.from.lat, p.from.lon, p.to.lat, p.to.lon)
        routeFile(ctx, p.id).writeTextAtomic(JSONObject().put("fetchedMs", System.currentTimeMillis()).put("course", crs)
            .put("times", JSONArray(times)).put("points", out).toString())
        return true
    }

    /**
     * Fetches the latest METAR of one airport (after landing, for the arrival QNH), keeping its saved TAF.
     * Call off the main thread; false when offline or no report.
     */
    fun fetchMetar(ctx: Context, icao: String): Boolean = runCatching {
        val id = icao.uppercase()
        val metar = Weather.latestByStation(get("$AWC/metar?ids=${URLEncoder.encode(id, "UTF-8")}&format=raw&hours=3"), listOf(id))[id]
            ?: return@runCatching false
        val old = airport(ctx, id)
        airportFile(ctx, id).writeTextAtomic(JSONObject().put("icao", id).put("metar", metar).put("taf", old?.taf)
            .put("fetchedMs", System.currentTimeMillis()).toString())
        true
    }.getOrDefault(false)

    fun airport(ctx: Context, icao: String): AirportWx? = runCatching {
        val o = JSONObject(airportFile(ctx, icao).readText())
        AirportWx(o.getString("icao"), o.optString("metar").ifBlank { null }?.takeIf { it != "null" },
            o.optString("taf").ifBlank { null }?.takeIf { it != "null" }, o.getLong("fetchedMs"))
    }.getOrNull()

    fun route(ctx: Context, planId: String): RouteWinds? = runCatching {
        val o = JSONObject(routeFile(ctx, planId).readText())
        fun nums(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { a.optDouble(it, Double.NaN) }
        val t = o.getJSONArray("times")
        val pts = o.getJSONArray("points").let { a ->
            List(a.length()) { i ->
                val p = a.getJSONObject(i); val lv = p.getJSONObject("levels")
                WindPoint(p.getDouble("f"), p.getDouble("lat"), p.getDouble("lon"), (LEVELS + SURFACE).mapNotNull { l ->
                    lv.optJSONObject("$l")?.let { s -> LevelSeries(l, nums(s.optJSONArray("dir")), nums(s.optJSONArray("kt")), nums(s.optJSONArray("t"))) }
                })
            }
        }
        RouteWinds(o.getLong("fetchedMs"), o.getDouble("course"), List(t.length()) { t.getLong(it) }, pts)
    }.getOrNull()

    fun deletePlan(ctx: Context, planId: String) { routeFile(ctx, planId).delete() }

    /** One line per level for the hour nearest [nowMs]: wind at mid-route, mean tail/head component, temperature. */
    data class LevelSummary(val fl: Int, val wind: String, val tailKt: Int, val tempC: Int?)
    fun summary(r: RouteWinds, nowMs: Long): Pair<Long, List<LevelSummary>>? {
        val i = Weather.nearestHour(r.times, nowMs).takeIf { it >= 0 } ?: return null
        val mid = r.points.minByOrNull { kotlin.math.abs(it.fraction - 0.5) } ?: return null
        val rows = LEVELS.mapNotNull { l ->
            val m = mid.levels.firstOrNull { it.hPa == l } ?: return@mapNotNull null
            val d = m.dir.getOrNull(i) ?: return@mapNotNull null
            val k = m.kt.getOrNull(i) ?: return@mapNotNull null
            if (d.isNaN() || k.isNaN()) return@mapNotNull null
            val tails = r.points.mapNotNull { p ->
                val s = p.levels.firstOrNull { it.hPa == l } ?: return@mapNotNull null
                val pd = s.dir.getOrNull(i); val pk = s.kt.getOrNull(i)
                if (pd == null || pk == null || pd.isNaN() || pk.isNaN()) null else Weather.tailwindKt(pd, pk, r.courseDeg)
            }
            LevelSummary(Weather.flightLevel(l), Weather.formatWind(d, k), tails.average().let { if (it.isNaN()) 0 else kotlin.math.round(it).toInt() },
                m.tempC.getOrNull(i)?.takeIf { !it.isNaN() }?.let { kotlin.math.round(it).toInt() })
        }
        return r.times[i] to rows
    }
}
