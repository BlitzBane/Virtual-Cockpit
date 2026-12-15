package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.distanceNm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos

/** One OpenStreetMap aeroway feature. */
class AeroFeature(
    val kind: String,
    val ref: String?,
    val closed: Boolean,
    val pts: List<Pair<Double, Double>>,
    val name: String? = null,
    /** Pavement width in metres from the OSM width tag, when mapped. */
    val widthM: Double? = null,
)

class GroundData(val icao: String, val lat: Double, val lon: Double, val features: List<AeroFeature>)

/**
 * Airport ground layout (runways, taxiways, aprons, gates, terminals) from OpenStreetMap via the
 * public Overpass API, fetched on the ground and saved as files/ground/<ICAO>.json.
 * © OpenStreetMap contributors, ODbL.
 */
object GroundStore {
    private val SERVERS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )
    private const val DEADLINE_S = 50L
    private val DEADLINE = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "overpass-deadline").apply { isDaemon = true }
    }
    private fun file(ctx: Context, icao: String) = File(File(ctx.filesDir, "ground").apply { mkdirs() }, "${icao.uppercase()}.json")

    fun has(ctx: Context, icao: String) = file(ctx, icao).isFile
    fun sizeBytes(ctx: Context, icao: String) = file(ctx, icao).takeIf { it.isFile }?.length() ?: 0L

    /** Downloads the aeroway data within about 4 km of the airport reference point. */
    fun fetch(ctx: Context, icao: String, lat: Double, lon: Double) {
        val d = 0.04
        val bbox = "${lat - d},${lon - d * 1.2},${lat + d},${lon + d * 1.2}"
        val q = "[out:json][timeout:30];(way[\"aeroway\"]($bbox);relation[\"aeroway\"]($bbox);way[\"building\"=\"terminal\"]($bbox);" +
            "node[\"aeroway\"~\"gate|parking_position|holding_position|windsock|navigationaid\"]($bbox););out geom;"
        // The main Overpass server often answers 429/502/504 when busy: retry with backoff and
        // alternate between public instances (same OSM data).
        var last: Exception? = null
        // One short try per public instance (a slow one held the pack at "Fetching from OpenStreetMap…" for
        // minutes, Fold test build 237); the pack step itself retries the round with backoff.
        for (attempt in 0 until SERVERS.size) {
            val server = SERVERS[attempt % SERVERS.size]
            val conn = (URL(server).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10000
                readTimeout = 40000
                setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            // readTimeout is per read: a server that trickles bytes kept the VOMD step at "Fetching from
            // OpenStreetMap…" for good (Fold test build 240). A hard deadline per server ends it.
            val kill = DEADLINE.schedule({ conn.disconnect() }, DEADLINE_S, java.util.concurrent.TimeUnit.SECONDS)
            try {
                conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().readText()
                    val n = JSONObject(body).getJSONArray("elements").length()
                    if (n == 0) error("OpenStreetMap has no taxiway data here")
                    val wrapped = JSONObject().put("icao", icao).put("lat", lat).put("lon", lon).put("osm", JSONObject(body))
                    file(ctx, icao).writeText(wrapped.toString())
                    return
                }
                if (code != 429 && code !in 500..599) error("Overpass HTTP $code")
                last = java.io.IOException("Overpass HTTP $code")
            } catch (e: java.io.IOException) {
                last = e
            } catch (e: org.json.JSONException) {
                last = java.io.IOException("Overpass sent a broken answer")
            } finally { kill.cancel(false); conn.disconnect() }
            if (attempt < SERVERS.size - 1) Thread.sleep(2000L)
        }
        throw last ?: java.io.IOException("Overpass unreachable")
    }

    fun load(ctx: Context, icao: String): GroundData? = runCatching {
        val root = JSONObject(file(ctx, icao).readText())
        val els = root.getJSONObject("osm").getJSONArray("elements")
        val out = ArrayList<AeroFeature>(els.length())
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val kind = tags.optString("aeroway").ifBlank { if (tags.optString("building") == "terminal") "terminal" else "" }
            if (kind.isBlank()) continue
            val name = tags.optString("name").ifBlank { null }
            val ref = tags.optString("ref").ifBlank { null } ?: if (kind == "runway" || kind == "taxiway") null else name
            val width = tags.optString("width").replace(",", ".").let { Regex("""[0-9]+(\.[0-9]+)?""").find(it)?.value?.toDoubleOrNull() }
                ?.let { w -> if (tags.optString("width").contains("ft", true)) w * 0.3048 else w }?.takeIf { it in 3.0..120.0 }
            fun geom(g: JSONArray) = (0 until g.length()).map { g.getJSONObject(it).let { p -> p.getDouble("lat") to p.getDouble("lon") } }
            when (e.optString("type")) {
                "node" -> out += AeroFeature(kind, ref, false, listOf(e.getDouble("lat") to e.getDouble("lon")), name, width)
                "way" -> {
                    val g: JSONArray = e.optJSONArray("geometry") ?: continue
                    val pts = geom(g)
                    if (pts.size < 2) continue
                    out += AeroFeature(kind, ref, pts.first() == pts.last(), pts, name, width)
                }
                "relation" -> {
                    // Multipolygon aprons and terminals: each closed outer ring becomes an area.
                    val mem = e.optJSONArray("members") ?: continue
                    for (k in 0 until mem.length()) {
                        val m = mem.getJSONObject(k)
                        if (m.optString("role") != "outer") continue
                        val pts = geom(m.optJSONArray("geometry") ?: continue)
                        if (pts.size >= 4 && pts.first() == pts.last()) out += AeroFeature(kind, ref, true, pts, name, width)
                    }
                }
            }
        }
        GroundData(root.getString("icao"), root.getDouble("lat"), root.getDouble("lon"), out)
    }.getOrNull()
}

/**
 * TAXI: the airport diagram of the route airport you are at (else the destination, else the
 * departure), following own-ship, track-up while moving. Works offline from saved data.
 */
@Composable
fun GroundPane(nav: NavData, airports: List<Pair<String, Pair<Double, Double>>>, modifier: Modifier = Modifier) {
    Recomp.hit("taxi")
    val ctx = LocalContext.current
    val la = nav.lat
    val lo = nav.lon
    val pick = airports
        .filter { GroundStore.has(ctx, it.first) || AipStore.has(ctx, it.first) }
        .minByOrNull { (_, p) -> if (la != null && lo != null) distanceNm(la, lo, p.first, p.second) else 0.0 }
    var data by remember { mutableStateOf<GroundData?>(null) }
    var aip by remember { mutableStateOf<AipRecord?>(null) }
    var loaded by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pick?.first) {
        val id = pick?.first
        data = id?.let { withContext(Dispatchers.IO) { GroundStore.load(ctx, it) } }
        aip = id?.let { withContext(Dispatchers.IO) { AipStore.ensure(ctx, it) } }
        loaded = id
    }
    val id = loaded
    if (id == null || (data == null && aip == null)) {
        Text(
            if (airports.isEmpty()) "Select a flight in Plan and download its flight pack."
            else "Nothing saved for ${airports.joinToString { it.first }}. Download the flight pack in Plan.",
            color = Av.dim, fontSize = AvType.lg, modifier = modifier.background(Av.bg).padding(14.dp)
        )
        return
    }
    androidx.compose.runtime.key(id) {
        AirportDiagram(id, aip?.data, data, nav, modifier.fillMaxSize(), amendment = aip?.amendment, startFollow = true)
    }
}
