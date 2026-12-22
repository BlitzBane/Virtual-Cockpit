package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.AirportMesh
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * Landmarks for the 3D view from OpenStreetMap (© OpenStreetMap contributors, ODbL), drawn with Grok's assets2
 * landmark kit: wind turbines (spinning rotors), lighthouses, chimneys, cooling and water towers, observation
 * towers, oil tanks, container cranes, stadiums, power plants, large places of worship, dams and big bridges.
 * Fetched per half-degree tile from Overpass when the 3D view is near, saved in files/landmarks; offline = cache.
 */
object LandmarkStore {
    private const val TILE = 0.5
    private val SERVERS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
    )
    private val busy = AtomicBoolean(false)
    private val failedAt = HashMap<String, Long>()

    private fun key(lat: Double, lon: Double) = "%d_%d".format(java.util.Locale.US, floor(lat / TILE).toInt(), floor(lon / TILE).toInt())
    private fun file(ctx: Context, k: String) = File(File(ctx.filesDir, "landmarks").apply { mkdirs() }, "${k}_r2.json")   // _r2: the query gained radar domes

    private fun tilesAround(lat: Double, lon: Double, radiusKm: Double): List<Pair<Double, Double>> {
        val dLat = radiusKm / 111.0; val dLon = radiusKm / (111.0 * max(0.2, cos(Math.toRadians(lat))))
        val out = ArrayList<Pair<Double, Double>>()
        var la = floor((lat - dLat) / TILE) * TILE
        while (la <= lat + dLat) {
            var lo = floor((lon - dLon) / TILE) * TILE
            while (lo <= lon + dLon) { out += la to lo; lo += TILE }
            la += TILE
        }
        return out
    }

    /** Downloads missing tiles within [radiusKm] (one at a time, in the background); calls [onNew] after each one. */
    fun prefetch(ctx: Context, lat: Double, lon: Double, radiusKm: Double, onNew: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        Thread {
            try {
                // Grok's prebuilt 1-degree tiles (release osm-extras) first; Overpass only for tiles the release
                // could not deliver (no network to GitHub).
                var releaseOk = true
                for (k in degKeys(lat, lon, radiusKm)) {
                    if (OsmExtras.tileState(ctx, k) != 0) continue
                    if ((failedAt["x$k"] ?: 0L) > System.currentTimeMillis() - 5 * 60_000) { releaseOk = false; continue }
                    runCatching { OsmExtras.tile(ctx, k) }.onSuccess { if (it != null) onNew() }
                        .onFailure { failedAt["x$k"] = System.currentTimeMillis(); releaseOk = false }
                }
                if (releaseOk) return@Thread
                for ((la, lo) in tilesAround(lat, lon, radiusKm).sortedBy { hypot(it.first + TILE / 2 - lat, it.second + TILE / 2 - lon) }) {
                    val k = key(la + 1e-9, lo + 1e-9)
                    if (file(ctx, k).isFile) continue
                    if ((failedAt[k] ?: 0L) > System.currentTimeMillis() - 10 * 60_000) continue
                    if (fetch(ctx, k, la, lo)) onNew() else failedAt[k] = System.currentTimeMillis()
                }
            } finally { busy.set(false) }
        }.apply { isDaemon = true; name = "landmarks" }.start()
    }

    private fun fetch(ctx: Context, k: String, la: Double, lo: Double): Boolean {
        val bb = "$la,$lo,${la + TILE},${lo + TILE}"
        val q = "[out:json][timeout:40];(" +
            "node[\"power\"=\"generator\"][\"generator:source\"=\"wind\"]($bb);" +
            "nwr[\"man_made\"~\"^(lighthouse|chimney|water_tower|crane)$\"]($bb);" +
            "nwr[\"man_made\"=\"tower\"][\"tower:type\"~\"^(cooling|observation)$\"]($bb);" +
            "nwr[\"man_made\"=\"storage_tank\"][\"content\"=\"oil\"]($bb);" +
            "nwr[\"man_made\"=\"radar\"]($bb);nwr[\"tower:type\"=\"radar\"]($bb);" +
            "nwr[\"leisure\"=\"stadium\"]($bb);" +
            "way[\"power\"=\"plant\"]($bb);" +
            "way[\"amenity\"=\"place_of_worship\"][\"building\"~\"^(cathedral|mosque|temple|church)$\"]($bb);" +
            ");out center bb tags;" +
            "(way[\"waterway\"=\"dam\"]($bb);way[\"bridge\"][\"bridge:structure\"~\"cable-stayed|truss|suspension\"]($bb);" +
            "way[\"bridge\"=\"yes\"][\"highway\"~\"^(motorway|trunk|primary)$\"][\"layer\"~\"^[2-9]$\"]($bb););out geom tags;"
        for (server in SERVERS) {
            val conn = (URL(server).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 45_000
                setRequestProperty("User-Agent", "VirtualCockpit/2 (Android flight companion)")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            try {
                conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader().readText()
                    JSONObject(body).getJSONArray("elements")
                    file(ctx, k).writeTextAtomic(body)
                    return true
                }
            } catch (_: Exception) {
            } finally { conn.disconnect() }
        }
        return false
    }

    /**
     * Saved landmarks within [radiusKm] as kit props in the local frame of ([lat0], [lon0]) (x east, z south,
     * metres), standing on [ground]. Capped at [max] props, nearest first.
     */
    fun props(ctx: Context, lat0: Double, lon0: Double, radiusKm: Double, ground: (Double, Double) -> Double?, max: Int = 600): List<AirportMesh.Prop> {
        val mx = 111_320.0 * cos(Math.toRadians(lat0)); val mz = 110_574.0
        fun x(lon: Double) = (lon - lon0) * mx
        fun z(lat: Double) = -(lat - lat0) * mz
        fun gy(la: Double, lo: Double) = ground(la, lo) ?: 0.0
        val out = ArrayList<AirportMesh.Prop>()
        val have = HashSet<String>()
        for (k in degKeys(lat0, lon0, radiusKm)) {
            if (OsmExtras.tileState(ctx, k) != 0) have += k
            val gj = OsmExtras.parse(runCatching { OsmExtras.tile(ctx, k, fetch = false) }.getOrNull()) ?: continue
            val fs = gj.optJSONArray("features") ?: continue
            for (i in 0 until fs.length()) runCatching { toElement(fs.getJSONObject(i))?.let { place(it, out, ::x, ::z, ::gy, mx, mz) } }
        }
        for ((la, lo) in tilesAround(lat0, lon0, radiusKm)) {
            // Overpass tiles only where the prebuilt tile is missing.
            if (OsmExtras.tileKey(la + 1e-9, lo + 1e-9) in have) continue
            val f = file(ctx, key(la + 1e-9, lo + 1e-9)).takeIf { it.isFile } ?: continue
            val els = runCatching { JSONObject(f.readText()).getJSONArray("elements") }.getOrNull() ?: continue
            for (i in 0 until els.length()) runCatching { place(els.getJSONObject(i), out, ::x, ::z, ::gy, mx, mz) }
        }
        return out.sortedBy { hypot(it.x, it.z) }.take(max)
    }

    private fun place(e: JSONObject, out: MutableList<AirportMesh.Prop>, x: (Double) -> Double, z: (Double) -> Double,
                      gy: (Double, Double) -> Double, mx: Double, mz: Double) {
        val t = e.optJSONObject("tags") ?: return
        fun tag(k: String) = t.optString(k)
        val c = e.optJSONObject("center")
        val lat = c?.optDouble("lat") ?: e.optDouble("lat", Double.NaN)
        val lon = c?.optDouble("lon") ?: e.optDouble("lon", Double.NaN)
        // Footprint from the bounds (metres), for sizing the generic model to the mapped object.
        val b = e.optJSONObject("bounds")
        val span = b?.let { max((it.getDouble("maxlon") - it.getDouble("minlon")) * mx, (it.getDouble("maxlat") - it.getDouble("minlat")) * mz) } ?: 0.0
        val hTag = Regex("""[0-9]+(\.[0-9]+)?""").find(tag("height"))?.value?.toDoubleOrNull()
        fun put(id: String, ref: Double, scale: Double = 1.0, yaw: Double = 0.0) {
            if (lat.isNaN() || lon.isNaN()) return
            out += AirportMesh.Prop(id, x(lon), gy(lat, lon), z(lat), yaw, scale = scale.coerceIn(0.4, 2.5))
        }
        val geom = e.optJSONArray("geometry")
        when {
            tag("power") == "generator" -> {
                if (lat.isNaN()) return
                val px = x(lon); val pz = z(lat); val g = gy(lat, lon)
                val s = (hTag?.let { it / 89.5 } ?: 1.0).coerceIn(0.5, 1.6)
                out += AirportMesh.Prop("wind_turbine_tower_nacelle", px, g, pz, 0.0, scale = s)
                // Rotor origin = tower rotor_hub (0, 89.5, 3.5) - rotor hub_centre (0, 30.433, 0), scaled with the tower.
                out += AirportMesh.Prop("wind_turbine_rotor", px, g + (89.5 - 30.433) * s, pz + 3.5 * s, 0.0, scale = s, spinRpm = 12.0)
            }
            tag("man_made") == "lighthouse" -> put("lighthouse", 0.0, (hTag ?: 35.8) / 35.8)
            tag("man_made") == "chimney" -> put("chimney", 0.0, (hTag ?: 150.0) / 150.0)
            tag("man_made") == "water_tower" -> put("water_tower", 0.0, (hTag ?: 42.6) / 42.6)
            tag("man_made") == "crane" -> {
                if (lat.isNaN()) return
                val px = x(lon); val pz = z(lat); val g = gy(lat, lon)
                out += AirportMesh.Prop("container_crane", px, g, pz, 0.0)
                out += AirportMesh.Prop("container_crane_boom", px, g + 48.0, pz + 25.5, 0.0)
                out += AirportMesh.Prop("container_stack", px + 40, g, pz - 60, 0.0)
            }
            tag("man_made") == "radar" || tag("tower:type") == "radar" -> put("atc_radar_dome", 0.0)
            tag("tower:type") == "cooling" -> put("cooling_tower", 0.0, if (span > 20) span / 90 else 1.0)
            tag("tower:type") == "observation" -> put("monument_tower", 0.0, (hTag ?: 205.4) / 205.4)
            tag("vc_kind") == "fuel_farm_tank" -> put("fuel_farm_tank", 0.0, if (span > 6) span / 28 else 0.6)
            tag("man_made") == "storage_tank" -> put("oil_tank", 0.0, if (span > 8) span / 42 else 1.0)
            tag("leisure") == "stadium" -> if (span > 150) put(if (span > 230) "stadium_large" else "stadium_small", 0.0, span / (if (span > 230) 260.0 else 176.0))
            tag("power") == "plant" -> if (span > 80) put("power_plant_hall", 0.0, (span / 113).coerceAtMost(1.5))
            tag("amenity") == "place_of_worship" -> if (span > 30) {
                val id = when {
                    tag("religion") == "muslim" || tag("roof:shape") == "dome" -> "worship_dome"
                    tag("religion") in setOf("hindu", "buddhist", "jain", "shinto") -> "worship_tiered_roof"
                    else -> "worship_spire"
                }
                put(id, 0.0, span / 45)
            }
            geom != null && (tag("waterway") == "dam" || tag("bridge").isNotBlank()) -> {
                val dam = tag("waterway") == "dam"
                val id = when { dam -> "dam_wall_segment"; tag("bridge:structure") == "truss" -> "bridge_truss_span"; else -> "bridge_cable_stay_span" }
                val step = when (id) { "dam_wall_segment" -> 38.0; "bridge_truss_span" -> 60.0; else -> 120.0 }
                val pts = (0 until geom.length()).map { geom.getJSONObject(it).let { p -> x(p.getDouble("lon")) to z(p.getDouble("lat")) } }
                // Only long structures: a short motorway overpass is not a landmark.
                val len = pts.zipWithNext().sumOf { (a, b2) -> hypot(b2.first - a.first, b2.second - a.second) }
                if (len < (if (dam) 80.0 else 240.0)) return
                var carry = step / 2
                for ((a, b2) in pts.zipWithNext()) {
                    val l = hypot(b2.first - a.first, b2.second - a.second); if (l < 1) continue
                    val dx = (b2.first - a.first) / l; val dz = (b2.second - a.second) / l
                    var s = carry
                    while (s < l) {
                        val px = a.first + dx * s; val pz = a.second + dz * s
                        out += AirportMesh.Prop(id, px, gyAt(px, pz, x, z, gy, mx, mz), pz, Math.toDegrees(atan2(dx, dz)))
                        s += step
                    }
                    carry = s - l
                }
            }
        }
    }

    private fun gyAt(px: Double, pz: Double, x: (Double) -> Double, z: (Double) -> Double, gy: (Double, Double) -> Double, mx: Double, mz: Double): Double {
        // Back from local metres to lat/lon: z = -(lat - lat0) * mz, x = (lon - lon0) * mx.
        val lat0 = z(0.0) / mz; val lon0 = -x(0.0) / mx
        return gy(lat0 - pz / mz, lon0 + px / mx)
    }

    /** Model heights (m, assets2 manifest) of the landmarks that carry lights on top. */
    private val TOP_M = mapOf("chimney" to 150.0, "wind_turbine_tower_nacelle" to 92.8, "cooling_tower" to 121.0,
        "monument_tower" to 205.4, "container_crane" to 81.8, "worship_spire" to 58.0, "water_tower" to 42.6, "lighthouse" to 35.8)

    /**
     * Lights on top of tall landmarks, in the airport light format (x, y, z, r, g, b, 1, size m): red obstacle lights
     * on anything 45 m or taller (ICAO Annex 14), white on lighthouses. They make landmarks findable at night,
     * when the models themselves are dark (Fold test build 286: 382 loaded, one seen).
     */
    fun lights(props: List<AirportMesh.Prop>): FloatArray {
        val out = ArrayList<Float>()
        for (p in props) {
            val h = (TOP_M[p.id] ?: continue) * p.scale
            val lighthouse = p.id == "lighthouse"
            if (!lighthouse && h < 45.0) continue
            out += p.x.toFloat(); out += (p.y + h + 1.0).toFloat(); out += p.z.toFloat()
            if (lighthouse) { out += 1f; out += 0.95f; out += 0.8f } else { out += 1f; out += 0.08f; out += 0.05f }
            out += 1f; out += if (lighthouse) 10f else 6f
        }
        return out.toFloatArray()
    }

    /** Ids worth flying past in the scenic demo (tall or large), best first. */
    private val SHOWCASE = listOf("wind_turbine_tower_nacelle", "cooling_tower", "chimney", "monument_tower", "stadium_large",
        "lighthouse", "container_crane", "stadium_small", "power_plant_hall", "water_tower", "worship_spire", "worship_dome")

    /** A saved landmark 4-25 km from an airport for the scenic demo to pass (lat, lon), or null. */
    fun showcase(ctx: Context, lat: Double, lon: Double): Pair<Double, Double>? {
        val ps = props(ctx, lat, lon, 25.0, { _, _ -> 0.0 }, max = 2000).filter { hypot(it.x, it.z) in 4000.0..25_000.0 }
        val p = ps.minByOrNull { SHOWCASE.indexOf(it.id).let { i -> if (i < 0) 99 else i } * 1e6 + hypot(it.x, it.z) }
            ?.takeIf { it.id in SHOWCASE } ?: return null
        val mx = 111_320.0 * cos(Math.toRadians(lat))
        return (lat - p.z / 110_574.0) to (lon + p.x / mx)
    }

    /** 1-degree tile keys within [radiusKm]. */
    private fun degKeys(lat: Double, lon: Double, radiusKm: Double): List<String> {
        val dLat = radiusKm / 111.0; val dLon = radiusKm / (111.0 * max(0.2, cos(Math.toRadians(lat))))
        val out = ArrayList<String>()
        var la = floor(lat - dLat)
        while (la <= lat + dLat) { var lo = floor(lon - dLon); while (lo <= lon + dLon) { out += OsmExtras.tileKey(la + 1e-9, lo + 1e-9); lo += 1.0 }; la += 1.0 }
        return out.sortedBy { k -> val (a, b) = k.split('_').map { it.toDouble() + 0.5 }; hypot(a - lat, b - lon) }
    }

    /** An osm-extras feature (kind = kit asset id) as the Overpass-style element [place] reads. */
    private fun toElement(f: JSONObject): JSONObject? {
        val p = f.optJSONObject("properties") ?: return null
        val kind = p.optString("kind")
        val tags = JSONObject()
        when (kind) {
            "wind_turbine_tower_nacelle" -> tags.put("power", "generator")
            "lighthouse", "chimney", "water_tower" -> tags.put("man_made", kind)
            "container_crane" -> tags.put("man_made", "crane")
            "atc_radar_dome" -> tags.put("man_made", "radar")
            "cooling_tower" -> tags.put("tower:type", "cooling")
            "monument_tower" -> tags.put("tower:type", "observation")
            "oil_tank" -> tags.put("man_made", "storage_tank")
            "fuel_farm_tank" -> tags.put("vc_kind", kind)
            "stadium_small", "stadium_large" -> tags.put("leisure", "stadium")
            "power_plant_hall" -> tags.put("power", "plant")
            "worship_dome" -> tags.put("amenity", "place_of_worship").put("roof:shape", "dome")
            "worship_tiered_roof" -> tags.put("amenity", "place_of_worship").put("religion", "hindu")
            "worship_spire" -> tags.put("amenity", "place_of_worship")
            "dam_wall_segment" -> tags.put("waterway", "dam")
            "bridge_truss_span" -> tags.put("bridge", "yes").put("bridge:structure", "truss")
            "bridge_cable_stay_span" -> tags.put("bridge", "yes").put("bridge:structure", "cable-stayed")
            else -> return null   // hangars come from the airport ground data; container stacks come with cranes
        }
        if (p.has("height_m")) tags.put("height", p.getDouble("height_m").toString())
        val e = JSONObject().put("tags", tags)
        val g = f.optJSONObject("geometry") ?: return null
        val co = g.getJSONArray("coordinates")
        when (g.getString("type")) {
            "Point" -> e.put("lat", co.getDouble(1)).put("lon", co.getDouble(0))
            "LineString" -> {
                val geo = org.json.JSONArray()
                for (i in 0 until co.length()) co.getJSONArray(i).let { geo.put(JSONObject().put("lat", it.getDouble(1)).put("lon", it.getDouble(0))) }
                e.put("geometry", geo)
            }
            else -> return null
        }
        // Footprint bounds, for sizing the model to the mapped object.
        p.optJSONObject("footprint")?.let { fp ->
            var a = Double.MAX_VALUE; var b = -Double.MAX_VALUE; var c = Double.MAX_VALUE; var d = -Double.MAX_VALUE
            fun walk(x: Any) {
                if (x is org.json.JSONArray) {
                    if (x.length() >= 2 && x.opt(0) is Number) { val lo = x.getDouble(0); val la = x.getDouble(1); a = minOf(a, la); b = maxOf(b, la); c = minOf(c, lo); d = maxOf(d, lo) }
                    else for (i in 0 until x.length()) walk(x.get(i))
                }
            }
            walk(fp.getJSONArray("coordinates"))
            if (a <= b) e.put("bounds", JSONObject().put("minlat", a).put("maxlat", b).put("minlon", c).put("maxlon", d))
        }
        return e
    }
}
