package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.AirwayNetwork
import com.adityaapte.virtualcockpit.navmath.Enr44Parser
import com.adityaapte.virtualcockpit.navmath.RoutePoint
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * India ATS routes for airway routing. The AAI eAIP ENR 4.4 list (significant points, their
 * coordinates and the routes through each) is fetched on the phone, parsed, and only the parsed
 * facts are kept (files/aip/ENR44.json); the PDF is deleted. VORs from OurAirports that lie on a
 * route segment are added to it. Not for navigation.
 */
object AirwayStore {
    private fun file(ctx: Context) = File(File(ctx.filesDir, "aip").apply { mkdirs() }, "ENR44.json")
    @Volatile private var cached: Pair<Long, AirwayNetwork>? = null

    fun has(ctx: Context) = file(ctx).isFile
    fun amendment(ctx: Context): String? = runCatching { JSONObject(file(ctx).readText()).optString("amendment").ifBlank { null } }.getOrNull()

    /** Downloads and parses ENR 4.4. Returns a short summary. Call off the main thread. */
    fun fetch(ctx: Context): String {
        val amdt = ChartStore.aaiCurrentAmendment(ctx) ?: error("could not find the current AAI eAIP amendment")
        val pdf = File(ctx.cacheDir, "enr44.pdf")
        val conn = (URL("https://aim-india.aai.aero.in/eaip/$amdt/pdf/eAIP/ENR%204.4.pdf").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 90000; instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) error("AAI HTTP ${conn.responseCode}")
            conn.inputStream.use { i -> pdf.outputStream().use { o -> i.copyTo(o) } }
        } finally { conn.disconnect() }
        try {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            val text = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }
            val pts = Enr44Parser.parse(text)
            if (pts.size < 200) error("ENR 4.4 could not be read (${pts.size} points)")
            val arr = JSONArray()
            pts.forEach { p -> arr.put(JSONObject().put("i", p.ident).put("lat", p.lat).put("lon", p.lon).put("a", JSONArray(p.airways.sorted()))) }
            file(ctx).writeText(JSONObject().put("amendment", amdt).put("fetchedMs", System.currentTimeMillis()).put("points", arr).toString())
            cached = null
            return "${pts.size} points · ${pts.flatMap { it.airways }.toSet().size} routes · $amdt"
        } finally { pdf.delete() }
    }

    private fun points(ctx: Context): List<RoutePoint> = runCatching {
        val a = JSONObject(file(ctx).readText()).getJSONArray("points")
        List(a.length()) { i ->
            val o = a.getJSONObject(i); val aw = o.getJSONArray("a")
            RoutePoint(o.getString("i"), o.getDouble("lat"), o.getDouble("lon"), List(aw.length()) { aw.getString(it) }.toSet())
        }
    }.getOrDefault(emptyList())

    private suspend fun network(ctx: Context): AirwayNetwork? {
        val f = file(ctx)
        if (!f.isFile) return null
        cached?.let { (t, n) -> if (t == f.lastModified()) return n }
        val pts = points(ctx)
        if (pts.isEmpty()) return null
        val vors = runCatching {
            AirportDatabase.get(ctx).airportDao().vorsInBox(
                pts.minOf { it.lat } - 1, pts.maxOf { it.lat } + 1, pts.minOf { it.lon } - 1, pts.maxOf { it.lon } + 1)
        }.getOrDefault(emptyList()).mapNotNull { v ->
            val id = v.ident ?: return@mapNotNull null
            RoutePoint(id, v.latitude_deg ?: return@mapNotNull null, v.longitude_deg ?: return@mapNotNull null, emptySet())
        }
        return AirwayNetwork(pts, vors).also { cached = f.lastModified() to it }
    }

    /** Airway fixes between two airports (Waypoint.name = airway to the fix), or empty if none. */
    suspend fun route(ctx: Context, from: Waypoint, to: Waypoint): List<Waypoint> {
        val net = network(ctx) ?: return emptyList()
        val r = net.route(from.lat, from.lon, to.lat, to.lon) ?: return emptyList()
        return r.map { Waypoint(it.ident, it.airway ?: "DCT", it.lat, it.lon) }
    }
}
