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
import androidx.compose.ui.unit.sp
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
class AeroFeature(val kind: String, val ref: String?, val closed: Boolean, val pts: List<Pair<Double, Double>>)

class GroundData(val icao: String, val lat: Double, val lon: Double, val features: List<AeroFeature>)

/**
 * Airport ground layout (runways, taxiways, aprons, gates, terminals) from OpenStreetMap via the
 * public Overpass API, fetched on the ground and saved as files/ground/<ICAO>.json.
 * © OpenStreetMap contributors, ODbL.
 */
object GroundStore {
    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    private fun file(ctx: Context, icao: String) = File(File(ctx.filesDir, "ground").apply { mkdirs() }, "${icao.uppercase()}.json")

    fun has(ctx: Context, icao: String) = file(ctx, icao).isFile
    fun sizeBytes(ctx: Context, icao: String) = file(ctx, icao).takeIf { it.isFile }?.length() ?: 0L

    /** Downloads the aeroway data within about 4 km of the airport reference point. */
    fun fetch(ctx: Context, icao: String, lat: Double, lon: Double) {
        val d = 0.04
        val bbox = "${lat - d},${lon - d * 1.2},${lat + d},${lon + d * 1.2}"
        val q = "[out:json][timeout:60];(way[\"aeroway\"]($bbox);node[\"aeroway\"~\"gate|parking_position|holding_position\"]($bbox););out geom;"
        val conn = (URL(OVERPASS).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 90000
            setRequestProperty("User-Agent", "VirtualCockpit/1.x (Android flight companion)")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
            if (conn.responseCode !in 200..299) error("Overpass HTTP ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().readText()
            val n = JSONObject(body).getJSONArray("elements").length()
            if (n == 0) error("OpenStreetMap has no taxiway data here")
            val wrapped = JSONObject().put("icao", icao).put("lat", lat).put("lon", lon).put("osm", JSONObject(body))
            file(ctx, icao).writeText(wrapped.toString())
        } finally { conn.disconnect() }
    }

    fun load(ctx: Context, icao: String): GroundData? = runCatching {
        val root = JSONObject(file(ctx, icao).readText())
        val els = root.getJSONObject("osm").getJSONArray("elements")
        val out = ArrayList<AeroFeature>(els.length())
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val kind = tags.optString("aeroway")
            if (kind.isBlank()) continue
            val ref = tags.optString("ref").ifBlank { tags.optString("name").ifBlank { null } }
            when (e.optString("type")) {
                "node" -> out += AeroFeature(kind, ref, false, listOf(e.getDouble("lat") to e.getDouble("lon")))
                "way" -> {
                    val g: JSONArray = e.optJSONArray("geometry") ?: continue
                    val pts = (0 until g.length()).map { g.getJSONObject(it).let { p -> p.getDouble("lat") to p.getDouble("lon") } }
                    if (pts.size < 2) continue
                    out += AeroFeature(kind, ref, pts.first() == pts.last(), pts)
                }
            }
        }
        GroundData(root.getString("icao"), root.getDouble("lat"), root.getDouble("lon"), out)
    }.getOrNull()
}

/**
 * GROUND: taxi map for the airport you are at, from the saved OSM data. Track-up when moving,
 * north-up when stopped; pinch to zoom, drag to pan. Works offline.
 */
@Composable
fun GroundPane(nav: NavData, airports: List<Pair<String, Pair<Double, Double>>>, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val la = nav.lat
    val lo = nav.lon
    // The saved airport closest to us, else the destination, else the departure.
    val pick = airports
        .filter { GroundStore.has(ctx, it.first) }
        .minByOrNull { (_, p) -> if (la != null && lo != null) distanceNm(la, lo, p.first, p.second) else 0.0 }
    var data by remember { mutableStateOf<GroundData?>(null) }
    LaunchedEffect(pick?.first) {
        data = pick?.first?.let { id -> withContext(Dispatchers.IO) { GroundStore.load(ctx, id) } }
    }
    var scale by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var follow by remember { mutableStateOf(true) }
    val tState = rememberTransformableState { z, p, _ ->
        scale = (scale * z).coerceIn(0.3f, 12f)
        pan += p
        follow = false
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD) } }

    Column(modifier.fillMaxSize().background(Color(0xFF0A0C0F))) {
        Row(Modifier.fillMaxWidth().background(Av.panel).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(data?.icao?.let { "$it · TAXI" } ?: "TAXI MAP", color = Av.text, fontSize = 14.sp, fontFamily = Av.mono)
            Box(Modifier.weight(1f))
            AvButton("−") { scale = (scale / 1.5f).coerceAtLeast(0.3f) }
            AvButton("+") { scale = (scale * 1.5f).coerceAtMost(12f) }
            AvButton("CENTRE", selected = follow) { follow = true; pan = Offset.Zero }
        }
        val d = data
        if (d == null) {
            Text(
                if (airports.isEmpty()) "Set From and To in Plan, then tap TAXI MAP for each airport while you have internet."
                else "No taxi map saved for ${airports.joinToString { it.first }}. In Plan › CHARTS tap TAXI MAP.",
                color = Av.dim, fontSize = 13.sp, modifier = Modifier.padding(14.dp)
            )
            return@Column
        }
        Canvas(Modifier.weight(1f).fillMaxWidth().clipToBounds().transformable(tState)) {
            val k = cos(Math.toRadians(d.lat))
            val mPerDeg = 111_320.0
            // Base scale: 3 km across the shorter side, then the user's zoom.
            val ppm = (minOf(size.width, size.height) / 3000f) * scale
            val moving = (nav.groundSpeedKt ?: 0.0) > 3.0 && nav.validTrackDeg != null
            val centreLat = if (follow && la != null) la else d.lat
            val centreLon = if (follow && lo != null) lo else d.lon
            val c = Offset(size.width / 2, size.height * (if (follow && moving) 0.65f else 0.5f)) + if (follow) Offset.Zero else pan
            fun xy(lat: Double, lon: Double) = Offset(
                c.x + ((lon - centreLon) * k * mPerDeg).toFloat() * ppm,
                c.y - ((lat - centreLat) * mPerDeg).toFloat() * ppm
            )
            val rot = if (follow && moving) -(nav.validTrackDeg ?: 0.0).toFloat() else 0f
            rotate(rot, c) {
                fun path(f: AeroFeature) = Path().apply {
                    f.pts.forEachIndexed { i, (a, b) -> val o = xy(a, b); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
                    if (f.closed) close()
                }
                // Areas first, then lines, then points.
                d.features.filter { it.closed && it.kind in setOf("apron", "terminal", "hangar") }.forEach { f ->
                    drawPath(path(f), when (f.kind) { "terminal" -> Color(0xFF2B3A55); "hangar" -> Color(0xFF2A2F38); else -> Color(0xFF1A1F27) })
                }
                d.features.filter { it.kind == "runway" }.forEach { f ->
                    drawPath(path(f), Color(0xFF5A6270), style = Stroke(45f * ppm, cap = StrokeCap.Butt))
                    drawPath(path(f), Color.White, style = Stroke(1.2f * ppm.coerceAtLeast(1f)))
                }
                d.features.filter { it.kind == "taxiway" || it.kind == "taxilane" }.forEach { f ->
                    drawPath(path(f), Color(0xFF3A3420), style = Stroke(maxOf(18f * ppm, 3f), cap = StrokeCap.Round))
                    drawPath(path(f), Color(0xFFFFD23F), style = Stroke(2.5f, cap = StrokeCap.Round))
                }
                d.features.filter { it.kind == "holding_position" }.forEach { f ->
                    drawCircle(Color(0xFFFF4A4A), 5f, xy(f.pts[0].first, f.pts[0].second))
                }
                d.features.filter { it.kind == "gate" || it.kind == "parking_position" }.forEach { f ->
                    drawCircle(Av.cyan, 4f, xy(f.pts[0].first, f.pts[0].second))
                }
            }
            // Labels are drawn unrotated so they stay upright.
            fun rotPt(o: Offset): Offset {
                val r = Math.toRadians(rot.toDouble())
                val dx = o.x - c.x; val dy = o.y - c.y
                return Offset((c.x + dx * cos(r) - dy * kotlin.math.sin(r)).toFloat(), (c.y + dx * kotlin.math.sin(r) + dy * cos(r)).toFloat())
            }
            fun label(t: String, o: Offset, col: Color, sz: Float) {
                paint.textSize = sz; paint.color = col.toArgb(); paint.textAlign = Paint.Align.CENTER
                drawContext.canvas.nativeCanvas.drawText(t, o.x, o.y, paint)
            }
            d.features.forEach { f ->
                val ref = f.ref ?: return@forEach
                val mid = f.pts[f.pts.size / 2]
                val o = rotPt(xy(mid.first, mid.second))
                if (o.x < -50 || o.y < -50 || o.x > size.width + 50 || o.y > size.height + 50) return@forEach
                when (f.kind) {
                    "runway" -> label("RWY $ref", o, Color.White, 34f)
                    "taxiway" -> if (scale > 0.7f) label(ref, o, Color(0xFFFFD23F), 30f)
                    "gate", "parking_position" -> if (scale > 2.5f) label(ref, o + Offset(0f, -8f), Av.cyan, 24f)
                    "terminal" -> if (scale > 0.8f) label(ref, o, Color(0xFF9FB0C4), 28f)
                }
            }
            // Own position.
            if (la != null && lo != null && nav.gpsValid) {
                val o = rotPt(xy(la, lo))
                val trk = (nav.validTrackDeg ?: 0.0).toFloat() + rot
                rotate(if (moving) trk else 0f, o) {
                    val p = Path().apply { moveTo(o.x, o.y - 22f); lineTo(o.x + 14f, o.y + 16f); lineTo(o.x, o.y + 8f); lineTo(o.x - 14f, o.y + 16f); close() }
                    drawPath(p, Color.Black, style = Stroke(6f))
                    drawPath(p, Color.White)
                }
            }
        }
        Text(
            "Taxi map © OpenStreetMap contributors (ODbL). May be incomplete; not for navigation.",
            color = Av.dim, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(6.dp)
        )
    }
}
