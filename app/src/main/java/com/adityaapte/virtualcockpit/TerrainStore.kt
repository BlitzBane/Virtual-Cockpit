package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.Terrain
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Terrain along a flight, saved in the Flight Pack: elevations sampled every 2 NM on the route and
 * 4 and 8 NM either side, from the Open-Meteo elevation API (Copernicus DEM GLO-90, free).
 * Stores the corridor profile and 1x1 degree MORA-style values. Not for navigation.
 */
object TerrainStore {
    data class Data(val profile: List<Pair<Double, Double>>, val gridMora: Map<Pair<Int, Int>, Int>, val routeKey: String,
                    /** Every corridor sample: lat, lon, elevation ft (TAWS map layer and HSI inset). Empty in files from before 2.14. */
                    val points: List<Triple<Double, Double, Int>> = emptyList())

    private fun file(ctx: Context, planId: String) = File(File(ctx.filesDir, "terrain").apply { mkdirs() }, "$planId.json")
    fun routeKey(p: FlightPlan) = (listOf(p.from) + p.activeVia + p.to).joinToString("-") { it.ident }

    fun has(ctx: Context, p: FlightPlan) = load(ctx, p.id)?.let { it.routeKey == routeKey(p) && it.points.isNotEmpty() } == true

    fun fetch(ctx: Context, p: FlightPlan, progress: (String) -> Unit): String {
        val pts = (listOf(p.from) + p.activeVia + p.to).map { it.lat to it.lon }
        val samples = Terrain.samples(pts, 2.0, listOf(-8.0, -4.0, 0.0, 4.0, 8.0))
        // Elevations already fetched (any plan) are cached by position, so a retry after an error or
        // Open-Meteo's rate limit (HTTP 429) only asks for what is missing.
        val cacheFile = File(ctx.filesDir, "terrain_cache.json")
        val cache = runCatching { JSONObject(cacheFile.readText()) }.getOrDefault(JSONObject())
        fun key(lat: Double, lon: Double) = "%.3f,%.3f".format(java.util.Locale.US, lat, lon)
        val missing = samples.filter { !cache.has(key(it.lat, it.lon)) }.distinctBy { key(it.lat, it.lon) }
        missing.chunked(100).forEachIndexed { i, chunk ->
            progress("Terrain ${i * 100 * 100 / missing.size.coerceAtLeast(1)}%")
            val url = "https://api.open-meteo.com/v1/elevation?latitude=" + chunk.joinToString(",") { "%.4f".format(java.util.Locale.US, it.lat) } +
                "&longitude=" + chunk.joinToString(",") { "%.4f".format(java.util.Locale.US, it.lon) }
            var body: String? = null
            for (attempt in 0 until 6) {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 30000; setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
                }
                val code = try { conn.responseCode } catch (e: java.io.IOException) { -1 }
                try {
                    if (code in 200..299) { body = conn.inputStream.bufferedReader().readText(); break }
                    if (code != 429 && code !in 500..599 && code != -1) error("Open-Meteo HTTP $code")
                } finally { conn.disconnect() }
                if (attempt == 5) { cacheFile.writeText(cache.toString()); error("Open-Meteo busy (HTTP $code); tap the step again later, finished parts are kept") }
                val waitS = listOf(10, 20, 40, 60, 60)[attempt]
                progress("Open-Meteo rate limit, waiting $waitS s…")
                Thread.sleep(waitS * 1000L)
            }
            val a = JSONObject(body!!).getJSONArray("elevation")
            if (a.length() != chunk.size) error("elevation count mismatch")
            for (k in 0 until a.length()) cache.put(key(chunk[k].lat, chunk[k].lon), a.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it })
            if ((i + 1) % 5 == 0) cacheFile.writeText(cache.toString())
            Thread.sleep(700)
        }
        if (missing.isNotEmpty()) {
            // Keep the cache bounded (about 20k points, a few long routes).
            if (cache.length() > 20_000) cacheFile.delete() else cacheFile.writeText(cache.toString())
        }
        val elev = samples.map { cache.optDouble(key(it.lat, it.lon), 0.0) / 0.3048 }
        val prof = Terrain.profile(samples, elev)
        val grid = Terrain.gridMora(samples, elev)
        file(ctx, p.id).writeText(JSONObject()
            .put("route", routeKey(p))
            .put("along", JSONArray(prof.map { Math.round(it.first * 10) / 10.0 }))
            .put("elev", JSONArray(prof.map { it.second.toInt() }))
            .put("grid", JSONArray(grid.map { (k, v) -> JSONArray().put(k.first).put(k.second).put(v) }))
            .put("pts", JSONArray().apply { samples.forEachIndexed { i, sm ->
                put(Math.round(sm.lat * 1e4)); put(Math.round(sm.lon * 1e4)); put(elev[i].toInt()) } })
            .toString())
        val top = prof.maxOfOrNull { it.second } ?: 0.0
        return "highest ${top.toInt()} ft · MORA up to ${grid.values.maxOrNull() ?: 0} ft"
    }

    fun load(ctx: Context, planId: String): Data? = runCatching {
        val o = JSONObject(file(ctx, planId).readText())
        val al = o.getJSONArray("along"); val el = o.getJSONArray("elev"); val g = o.getJSONArray("grid")
        Data(List(al.length()) { al.getDouble(it) to el.getDouble(it) },
            (0 until g.length()).associate { val r = g.getJSONArray(it); (r.getInt(0) to r.getInt(1)) to r.getInt(2) },
            o.getString("route"),
            o.optJSONArray("pts")?.let { a -> (0 until a.length() / 3).map { i -> Triple(a.getInt(3 * i) / 1e4, a.getInt(3 * i + 1) / 1e4, a.getInt(3 * i + 2)) } }.orEmpty())
    }.getOrNull()

    fun deletePlan(ctx: Context, planId: String) { file(ctx, planId).delete() }
}
