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
    /** Building height in metres from the OSM height / building:levels tags, when mapped. */
    val heightM: Double? = null,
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

    /**
     * Grok's assets2 airport ground files (OSM planet 7 Dec 2026, clipped to the aerodrome, 6,338 airports) from the
     * release assets2-data: ground_<first char>.zip holds ground/<c>/<KEY>.geojson.gz. The zip is cached; the
     * airport's GeoJSON is converted to the Overpass layout [load] reads. False when the airport is not in it.
     */
    private fun fetchPack(ctx: Context, icao: String, lat: Double, lon: Double): Boolean = runCatching {
        val key = icao.uppercase(); val c = key.first()   // release assets are ground_V.zip, entries ground/V/…
        val zip = File(ctx.filesDir, "assets2/ground_$c.zip")
        if (!zip.isFile) {
            zip.parentFile?.mkdirs()
            val conn = URL("https://github.com/BlitzBane/Virtual-Cockpit/releases/download/assets2-data/ground_$c.zip").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000; conn.readTimeout = 30_000
            try {
                if (conn.responseCode != 200) return false
                val tmp = File(zip.path + ".part")
                conn.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(zip)
            } finally { conn.disconnect() }
        }
        val gj = java.util.zip.ZipFile(zip).use { z ->
            val e = z.getEntry("ground/$c/$key.geojson.gz") ?: return false
            java.util.zip.GZIPInputStream(z.getInputStream(e)).bufferedReader().use { it.readText() }
        }
        val feats = JSONObject(gj).getJSONArray("features")
        val els = JSONArray()
        fun pts(a: JSONArray) = JSONArray().also { g -> for (i in 0 until a.length()) a.getJSONArray(i).let { p -> g.put(JSONObject().put("lon", p.getDouble(0)).put("lat", p.getDouble(1))) } }
        for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val tags = JSONObject(f.getJSONObject("properties").toString()).apply { remove("id") }
            val g = f.optJSONObject("geometry") ?: continue
            val co = g.getJSONArray("coordinates")
            when (g.getString("type")) {
                "Point" -> els.put(JSONObject().put("type", "node").put("lon", co.getDouble(0)).put("lat", co.getDouble(1)).put("tags", tags))
                "LineString" -> els.put(JSONObject().put("type", "way").put("geometry", pts(co)).put("tags", tags))
                "Polygon" -> els.put(JSONObject().put("type", "way").put("geometry", pts(co.getJSONArray(0))).put("tags", tags))
                "MultiPolygon" -> for (k in 0 until co.length()) els.put(JSONObject().put("type", "way").put("geometry", pts(co.getJSONArray(k).getJSONArray(0))).put("tags", tags))
            }
        }
        if (els.length() == 0) return false
        val wrapped = JSONObject().put("icao", icao).put("lat", lat).put("lon", lon).put("src", "assets2")
            .put("osm", JSONObject().put("elements", els))
        file(ctx, icao).writeTextAtomic(wrapped.toString())
        true
    }.getOrElse { android.util.Log.w("GroundStore", "assets2 ground $icao", it); false }

    /** Downloads the aeroway data: Grok's prepared OSM file first, else Overpass within about 4 km of the airport. */
    fun fetch(ctx: Context, icao: String, lat: Double, lon: Double) {
        if (!fetchPack(ctx, icao, lat, lon)) fetchOverpass(ctx, icao, lat, lon)
        runCatching { android.util.Log.i("VCSmoke", "ground extras $icao: " + fetchExtras(ctx, icao)) }
        // The airport's landmark tile (osm-extras) goes in the Flight Pack too, for offline use.
        runCatching { OsmExtras.tile(ctx, OsmExtras.tileKey(lat, lon)) }
    }

    /** True once [fetchExtras] has run for this airport (trees, radar domes, tanks merged into its file). */
    fun hasExtras(ctx: Context, icao: String) = runCatching {
        file(ctx, icao).bufferedReader().use { r -> CharArray(512).let { b -> String(b, 0, maxOf(0, r.read(b))) } }.contains("\"extras2\":true")   // 2: woods from osm-extras
    }.getOrDefault(true)

    /**
     * Scenery extras around a saved airport (trees, woods, radar domes, storage tanks) from Overpass, merged into
     * its file; the prepared ground files hold only aeroways and buildings. One short try per server, best effort:
     * the file is marked done either way unless every server failed.
     */
    fun fetchExtras(ctx: Context, icao: String): String {
        val f = file(ctx, icao); if (!f.isFile) return "no file"
        val root = JSONObject(f.readText())
        val lat = root.getDouble("lat"); val lon = root.getDouble("lon")
        fun save() {
            // "extras" up front, where hasExtras reads the header.
            val out = JSONObject().put("icao", root.getString("icao")).put("lat", lat).put("lon", lon).put("extras2", true)
            for (k in root.keys()) if (k !in setOf("icao", "lat", "lon", "extras", "extras2")) out.put(k, root.get(k))
            f.writeTextAtomic(out.toString())
        }
        // Grok's prebuilt woods (release osm-extras) first; live Overpass only when the release cannot be reached.
        val pre = runCatching { OsmExtras.woods(ctx, icao) }
        if (pre.isSuccess) {
            val els = root.getJSONObject("osm").getJSONArray("elements")
            val n = pre.getOrNull()?.let { woodsToElements(JSONObject(it), els) } ?: 0
            save()
            return "+$n woods (osm-extras)"
        }
        val d = 0.04
        val bb = "${lat - d},${lon - d * 1.2},${lat + d},${lon + d * 1.2}"
        val q = "[out:json][timeout:25];(node[\"natural\"=\"tree\"]($bb);way[\"natural\"=\"wood\"]($bb);" +
            "way[\"landuse\"~\"^(forest|orchard)$\"]($bb);nwr[\"man_made\"~\"^(radar|storage_tank)$\"]($bb);" +
            "nwr[\"tower:type\"=\"radar\"]($bb););out geom;"
        var why = ""
        for (server in SERVERS) {
            val conn = (URL(server).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 15_000; readTimeout = 60_000
                setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            val kill = DEADLINE.schedule({ conn.disconnect() }, 70L, java.util.concurrent.TimeUnit.SECONDS)
            try {
                conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                val code = conn.responseCode
                if (code !in 200..299) { why += " ${URL(server).host}:$code"; continue }
                val add = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("elements")
                val els = root.getJSONObject("osm").getJSONArray("elements")
                for (i in 0 until add.length()) {
                    // Way geometry stays inline (out geom); relations (rare for woods) are skipped.
                    val e = add.getJSONObject(i)
                    if (e.optString("type") != "relation") els.put(e)
                }
                save()
                return "+${add.length()} elements (Overpass)"
            } catch (e: Exception) { why += " ${URL(server).host}:${e.javaClass.simpleName}"
            } finally { kill.cancel(false); conn.disconnect() }
        }
        return "failed (${pre.exceptionOrNull()?.javaClass?.simpleName})$why"
    }

    /** Woods GeoJSON (kind wood|forest|tree_row|tree) as Overpass-style elements that [load] reads. */
    private fun woodsToElements(gj: JSONObject, els: JSONArray): Int {
        val feats = gj.optJSONArray("features") ?: return 0
        fun pts(a: JSONArray) = JSONArray().also { g -> for (i in 0 until a.length()) a.getJSONArray(i).let { p -> g.put(JSONObject().put("lon", p.getDouble(0)).put("lat", p.getDouble(1))) } }
        var n = 0
        for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val kind = f.optJSONObject("properties")?.optString("kind") ?: continue
            val g = f.optJSONObject("geometry") ?: continue
            val co = g.getJSONArray("coordinates")
            val tags = JSONObject().put("natural", if (kind == "forest") "wood" else kind)
            when (g.getString("type")) {
                "Point" -> els.put(JSONObject().put("type", "node").put("lon", co.getDouble(0)).put("lat", co.getDouble(1)).put("tags", tags))
                "LineString" -> els.put(JSONObject().put("type", "way").put("geometry", pts(co)).put("tags", tags))
                "Polygon" -> els.put(JSONObject().put("type", "way").put("geometry", pts(co.getJSONArray(0))).put("tags", tags))
                "MultiPolygon" -> for (k in 0 until co.length()) els.put(JSONObject().put("type", "way").put("geometry", pts(co.getJSONArray(k).getJSONArray(0))).put("tags", tags))
                else -> continue
            }
            n++
        }
        return n
    }

    private val extrasBusy = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Background [fetchExtras] for saved airports that lack them (files saved before build 285); [onDone] after each. */
    fun ensureExtras(ctx: Context, ids: List<String>, onDone: () -> Unit) {
        val todo = ids.filter { !hasExtras(ctx, it) && extrasBusy.add(it) }
        if (todo.isEmpty()) return
        Thread {
            for (id in todo) {
                val r = runCatching { fetchExtras(ctx, id) }.getOrElse { "error ${it.javaClass.simpleName}" }
                android.util.Log.i("VCSmoke", "ground extras $id: $r")
                // A failed fetch may try again in 3 minutes (servers busy), not only after a restart.
                if (r.startsWith("failed") || r.startsWith("error")) Thread.sleep(180_000)
                extrasBusy.remove(id)
                onDone()
            }
        }.apply { isDaemon = true; name = "ground-extras" }.start()
    }

    private fun fetchOverpass(ctx: Context, icao: String, lat: Double, lon: Double) {
        val d = 0.04
        val bbox = "${lat - d},${lon - d * 1.2},${lat + d},${lon + d * 1.2}"
        val base = "[out:json][timeout:30];(way[\"aeroway\"]($bbox);relation[\"aeroway\"]($bbox);way[\"building\"=\"terminal\"]($bbox);" +
            "node[\"aeroway\"~\"gate|parking_position|holding_position|windsock|navigationaid\"]($bbox);"
        // Plus every building inside the aerodrome boundary, for the 3D airport (heights when mapped).
        // If a server rejects that part (HTTP 400), the plain aeroway query is used.
        val full = base + "(way[\"aeroway\"=\"aerodrome\"]($bbox);relation[\"aeroway\"=\"aerodrome\"]($bbox);)->.ad;" +
            ".ad map_to_area->.aa;way[\"building\"](area.aa););out geom;"
        var q = full
        // The main Overpass server often answers 429/502/504 when busy: retry with backoff and
        // alternate between public instances (same OSM data).
        var last: Exception? = null
        // One short try per public instance (a slow one held the pack at "Fetching from OpenStreetMap…" for
        // minutes, Fold test build 237); the pack step itself retries the round with backoff.
        for (attempt in 0 until SERVERS.size) {
            val server = SERVERS[attempt % SERVERS.size]
            // The last mirror gets the plain aeroway query: the heavier buildings part must never cost the TAXI data.
            if (attempt == SERVERS.size - 1) q = "$base);out geom;"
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
                    file(ctx, icao).writeTextAtomic(wrapped.toString())
                    return
                }
                if (code == 400 && q == full) { q = "$base);out geom;"; continue }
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

    /** ICAO codes of saved airports whose reference point is within [radiusKm] of a point (header read only). */
    fun savedNear(ctx: Context, lat: Double, lon: Double, radiusKm: Double): List<String> {
        val files = File(ctx.filesDir, "ground").listFiles { f -> f.name.endsWith(".json") } ?: return emptyList()
        val re = Regex(""""lat":(-?[0-9.eE+-]+),"lon":(-?[0-9.eE+-]+)""")
        return files.mapNotNull { f ->
            runCatching {
                val head = f.bufferedReader().use { r -> CharArray(512).let { b -> String(b, 0, maxOf(0, r.read(b))) } }
                val ll = re.find(head)?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
                    ?: JSONObject(f.readText()).let { it.getDouble("lat") to it.getDouble("lon") }
                f.nameWithoutExtension.takeIf { com.adityaapte.virtualcockpit.navmath.distanceNm(lat, lon, ll.first, ll.second) * 1.852 <= radiusKm }
            }.getOrNull()
        }
    }

    fun load(ctx: Context, icao: String): GroundData? = runCatching {
        val root = JSONObject(file(ctx, icao).readText())
        val els = root.getJSONObject("osm").getJSONArray("elements")
        val out = ArrayList<AeroFeature>(els.length())
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            val bld = tags.optString("building")
            val kind = tags.optString("aeroway").ifBlank { when {
                bld == "terminal" -> "terminal"
                bld == "control_tower" || (tags.optString("man_made") == "tower" && tags.optString("service") == "aircraft_control") -> "tower"
                // Kit models for the 3D airport: radar domes, fuel tanks, hangars, cargo sheds, trees.
                tags.optString("man_made") == "radar" || tags.optString("tower:type") == "radar" -> "radar"
                bld == "storage_tank" || tags.optString("man_made") == "storage_tank" -> "storage_tank"
                bld == "hangar" -> "hangar"
                bld == "warehouse" || (bld.isNotBlank() && tags.optString("name").contains("cargo", true)) -> "cargo"
                bld.isNotBlank() && bld != "no" -> "building"
                tags.optString("natural") == "tree" -> "tree"
                tags.optString("natural") == "tree_row" -> "tree_row"
                tags.optString("natural") == "wood" || tags.optString("landuse") in setOf("forest", "orchard") -> "wood"
                else -> ""
            } }
            if (kind.isBlank()) continue
            val name = tags.optString("name").ifBlank { null }
            val ref = tags.optString("ref").ifBlank { null } ?: if (kind == "runway" || kind == "taxiway") null else name
            val width = tags.optString("width").replace(",", ".").let { Regex("""[0-9]+(\.[0-9]+)?""").find(it)?.value?.toDoubleOrNull() }
                ?.let { w -> if (tags.optString("width").contains("ft", true)) w * 0.3048 else w }?.takeIf { it in 3.0..120.0 }
            val heightM = (Regex("""[0-9]+(\.[0-9]+)?""").find(tags.optString("height"))?.value?.toDoubleOrNull()
                ?: tags.optString("building:levels").toDoubleOrNull()?.let { it * 3.5 })?.takeIf { it in 2.0..300.0 }
            fun geom(g: JSONArray) = (0 until g.length()).map { g.getJSONObject(it).let { p -> p.getDouble("lat") to p.getDouble("lon") } }
            when (e.optString("type")) {
                "node" -> out += AeroFeature(kind, ref, false, listOf(e.getDouble("lat") to e.getDouble("lon")), name, width)
                "way" -> {
                    val g: JSONArray = e.optJSONArray("geometry") ?: continue
                    val pts = geom(g)
                    if (pts.size < 2) continue
                    out += AeroFeature(kind, ref, pts.first() == pts.last(), pts, name, width, heightM)
                }
                "relation" -> {
                    // Multipolygon aprons and terminals: each closed outer ring becomes an area.
                    val mem = e.optJSONArray("members") ?: continue
                    for (k in 0 until mem.length()) {
                        val m = mem.getJSONObject(k)
                        if (m.optString("role") != "outer") continue
                        val pts = geom(m.optJSONArray("geometry") ?: continue)
                        if (pts.size >= 4 && pts.first() == pts.last()) out += AeroFeature(kind, ref, true, pts, name, width, heightM)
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
            if (airports.isEmpty()) "No flight set up yet. Set up a flight and download its Flight Pack."
            else "Nothing saved for ${airports.joinToString { it.first }}. Download the flight pack in Plan.",
            color = Av.dim, fontSize = AvType.lg, modifier = modifier.background(Av.bg).padding(14.dp)
        )
        return
    }
    androidx.compose.runtime.key(id) {
        AirportDiagram(id, aip?.data, data, nav, modifier.fillMaxSize(), amendment = aip?.amendment, startFollow = true)
    }
}
