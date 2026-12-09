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
    data class Data(val profile: List<Pair<Double, Double>>, val gridMora: Map<Pair<Int, Int>, Int>, val routeKey: String)

    private fun file(ctx: Context, planId: String) = File(File(ctx.filesDir, "terrain").apply { mkdirs() }, "$planId.json")
    fun routeKey(p: FlightPlan) = (listOf(p.from) + p.activeVia + p.to).joinToString("-") { it.ident }

    fun has(ctx: Context, p: FlightPlan) = load(ctx, p.id)?.routeKey == routeKey(p)

    fun fetch(ctx: Context, p: FlightPlan, progress: (String) -> Unit): String {
        val pts = (listOf(p.from) + p.activeVia + p.to).map { it.lat to it.lon }
        val samples = Terrain.samples(pts, 2.0, listOf(-8.0, -4.0, 0.0, 4.0, 8.0))
        val elev = ArrayList<Double>(samples.size)
        samples.chunked(100).forEachIndexed { i, chunk ->
            progress("Terrain ${i * 100 * 100 / samples.size}%")
            val url = "https://api.open-meteo.com/v1/elevation?latitude=" + chunk.joinToString(",") { "%.4f".format(java.util.Locale.US, it.lat) } +
                "&longitude=" + chunk.joinToString(",") { "%.4f".format(java.util.Locale.US, it.lon) }
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000; setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
            }
            val body = try {
                if (conn.responseCode !in 200..299) error("Open-Meteo HTTP ${conn.responseCode}")
                conn.inputStream.bufferedReader().readText()
            } finally { conn.disconnect() }
            val a = JSONObject(body).getJSONArray("elevation")
            if (a.length() != chunk.size) error("elevation count mismatch")
            for (k in 0 until a.length()) elev += a.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it } / 0.3048
            Thread.sleep(150)
        }
        val prof = Terrain.profile(samples, elev)
        val grid = Terrain.gridMora(samples, elev)
        file(ctx, p.id).writeText(JSONObject()
            .put("route", routeKey(p))
            .put("along", JSONArray(prof.map { Math.round(it.first * 10) / 10.0 }))
            .put("elev", JSONArray(prof.map { it.second.toInt() }))
            .put("grid", JSONArray(grid.map { (k, v) -> JSONArray().put(k.first).put(k.second).put(v) }))
            .toString())
        val top = prof.maxOfOrNull { it.second } ?: 0.0
        return "highest ${top.toInt()} ft · MORA up to ${grid.values.maxOrNull() ?: 0} ft"
    }

    fun load(ctx: Context, planId: String): Data? = runCatching {
        val o = JSONObject(file(ctx, planId).readText())
        val al = o.getJSONArray("along"); val el = o.getJSONArray("elev"); val g = o.getJSONArray("grid")
        Data(List(al.length()) { al.getDouble(it) to el.getDouble(it) },
            (0 until g.length()).associate { val r = g.getJSONArray(it); (r.getInt(0) to r.getInt(1)) to r.getInt(2) },
            o.getString("route"))
    }.getOrNull()

    fun deletePlan(ctx: Context, planId: String) { file(ctx, planId).delete() }
}
