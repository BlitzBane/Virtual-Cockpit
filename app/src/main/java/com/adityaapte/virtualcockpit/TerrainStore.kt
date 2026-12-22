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
 * 4 and 8 NM either side, from this app's GLO-90/ETOPO tiles (Open-Meteo API as fallback).
 * Stores the corridor profile, 1x1 degree MORA-style values and every sample. Not for navigation.
 */
object TerrainStore {
    data class Data(val profile: List<Pair<Double, Double>>, val gridMora: Map<Pair<Int, Int>, Int>, val routeKey: String,
                    /** Every corridor sample: lat, lon, elevation ft (TAWS map layer and HSI inset). Empty in files from before 2.14. */
                    val points: List<Triple<Double, Double, Int>> = emptyList(),
                    /** Where the elevations came from and the summary line, for the pack row and FMS TERRAIN. */
                    val source: String = "", val summary: String = "",
                    /** DemTiles.CACHE_VERSION the file was made with; older files are rebuilt by the pack. */
                    val dataVersion: Int = 0)

    private fun file(ctx: Context, planId: String) = File(File(ctx.filesDir, "terrain").apply { mkdirs() }, "$planId.json")
    fun routeKey(p: FlightPlan) = (listOf(p.from) + p.activeVia + p.to).joinToString("-") { it.ident }

    fun has(ctx: Context, p: FlightPlan) = load(ctx, p.id)?.let {
        it.routeKey == routeKey(p) && it.points.isNotEmpty() && it.dataVersion >= DemTiles.CACHE_VERSION
    } == true

    fun fetch(ctx: Context, p: FlightPlan, progress: (String) -> Unit): String {
        val pts = (listOf(p.from) + p.activeVia + p.to).map { it.lat to it.lon }
        val samples = Terrain.samples(pts, 2.0, listOf(-8.0, -4.0, 0.0, 4.0, 8.0))
        // Preferred: the worldwide tiles built in CI (a few MB along any route, seconds to fetch).
        DemTiles.elevationsFt(ctx, samples.map { it.lat to it.lon }, progress)?.let { elevFt ->
            // Grid MORA from the highest point of the WHOLE 1 x 1 degree cell, not just the corridor samples.
            val cells = samples.map { kotlin.math.floor(it.lat).toInt() to kotlin.math.floor(it.lon).toInt() }.distinct()
            val cellMax = cells.associateWith { (la, lo) -> DemTiles.cellMaxFt(ctx, la, lo) ?: 0.0 }
            val nTiles = samples.map { DemTiles.tileName(it.lat, it.lon) }.distinct().count { it in (DemTiles.index(ctx) ?: emptySet()) }
            return save(ctx, p, samples, elevFt, "Copernicus GLO-90 + ETOPO tiles ($nTiles)", cellMax)
        }
        // Fallback: Open-Meteo point elevations (slow on long routes because of its rate limit).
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
                if (attempt == 5) { cacheFile.writeTextAtomic(cache.toString()); error("Open-Meteo busy (HTTP $code); tap the step again later, finished parts are kept") }
                val waitS = listOf(10, 20, 40, 60, 60)[attempt]
                progress("Open-Meteo rate limit, waiting $waitS s…")
                Thread.sleep(waitS * 1000L)
            }
            val a = JSONObject(body!!).getJSONArray("elevation")
            if (a.length() != chunk.size) error("elevation count mismatch")
            for (k in 0 until a.length()) cache.put(key(chunk[k].lat, chunk[k].lon), a.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it })
            if ((i + 1) % 5 == 0) cacheFile.writeTextAtomic(cache.toString())
            Thread.sleep(700)
        }
        if (missing.isNotEmpty()) {
            // Keep the cache bounded (about 20k points, a few long routes).
            if (cache.length() > 20_000) cacheFile.delete() else cacheFile.writeTextAtomic(cache.toString())
        }
        val elev = samples.map { cache.optDouble(key(it.lat, it.lon), 0.0) / 0.3048 }
        return save(ctx, p, samples, elev, "Copernicus DEM via Open-Meteo (tiles unreachable)")
    }

    private fun save(ctx: Context, p: FlightPlan, samples: List<Terrain.Sample>, elev: List<Double>, src: String,
                     cellMaxFt: Map<Pair<Int, Int>, Double>? = null): String {
        val prof = Terrain.profile(samples, elev)
        val grid = Terrain.gridMora(samples, elev).let { g ->
            if (cellMaxFt == null) g else g.mapValues { (k, v) -> cellMaxFt[k]?.let { maxOf(v, Terrain.mora(it)) } ?: v }
        }
        val top = prof.maxOfOrNull { it.second } ?: 0.0
        val summary = "highest ${top.toInt()} ft · MORA up to ${grid.values.maxOrNull() ?: 0} ft · $src"
        file(ctx, p.id).writeTextAtomic(JSONObject()
            .put("route", routeKey(p))
            .put("src", src).put("summary", summary).put("tv", DemTiles.CACHE_VERSION)
            .put("along", JSONArray(prof.map { Math.round(it.first * 10) / 10.0 }))
            .put("elev", JSONArray(prof.map { it.second.toInt() }))
            .put("grid", JSONArray(grid.map { (k, v) -> JSONArray().put(k.first).put(k.second).put(v) }))
            .put("pts", JSONArray().apply { samples.forEachIndexed { i, sm ->
                put(Math.round(sm.lat * 1e4)); put(Math.round(sm.lon * 1e4)); put(elev[i].toInt()) } })
            .toString())
        return summary
    }

    fun load(ctx: Context, planId: String): Data? = runCatching {
        val o = JSONObject(file(ctx, planId).readText())
        val al = o.getJSONArray("along"); val el = o.getJSONArray("elev"); val g = o.getJSONArray("grid")
        Data(List(al.length()) { al.getDouble(it) to el.getDouble(it) },
            (0 until g.length()).associate { val r = g.getJSONArray(it); (r.getInt(0) to r.getInt(1)) to r.getInt(2) },
            o.getString("route"),
            o.optJSONArray("pts")?.let { a -> (0 until a.length() / 3).map { i -> Triple(a.getInt(3 * i) / 1e4, a.getInt(3 * i + 1) / 1e4, a.getInt(3 * i + 2)) } }.orEmpty(),
            o.optString("src", ""), o.optString("summary", ""), o.optInt("tv", 0))
    }.getOrNull()

    fun deletePlan(ctx: Context, planId: String) { file(ctx, planId).delete() }
}

/**
 * Worldwide terrain tiles from this app's "terrain-dem60" release (tools/terrain): 10 x 10 degree
 * tiles of 60 arc-second MAXIMUM elevation: Copernicus GLO-90, gaps from ETOPO 2022 (NOAA NCEI). Kept in
 * files/dem and reused by every plan.
 */
object DemTiles {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/terrain-dem60/"
    private const val TILE = 10
    private const val RES = 60
    const val ATTRIBUTION = "Terrain: Copernicus GLO-90 (DLR/Airbus, EU/ESA) and ETOPO 2022 (NOAA NCEI)"

    private fun dir(ctx: Context) = File(ctx.filesDir, "dem").apply { mkdirs() }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "VirtualCockpit/2")
    }

    /**
     * Bump when the tile format or source changes: every cached tile is then thrown away once.
     * 2 = Copernicus GLO-90 max tiles (build 151+); phones that ran build 163 kept ETOPO-only tiles.
     */
    const val CACHE_VERSION = 2
    private const val INDEX_MAX_AGE_MS = 6 * 3_600_000L

    /** Removes cached tiles from an older cache version (or a different published source). */
    private fun wipeTiles(d: File) {
        d.listFiles()?.forEach { if (it.name.endsWith(".bin") || it.name.endsWith(".tmp")) it.delete() }
        loaded.clear()
    }

    private fun sourceOf(f: File): String? = runCatching { JSONObject(f.readText()).optString("source") }.getOrNull()

    /**
     * Tile list of the release. With [refresh] (the pack step, online) a copy older than 6 h is fetched
     * again; if the published source text changed, the cached tiles are deleted so they are re-fetched.
     */
    fun index(ctx: Context, refresh: Boolean = false): Set<String>? {
        val d = dir(ctx)
        val f = File(d, "index.json")
        val ver = File(d, "cache_version")
        if (runCatching { ver.readText().trim().toInt() }.getOrNull() != CACHE_VERSION) {
            wipeTiles(d); f.delete()
            ver.writeTextAtomic(CACHE_VERSION.toString())
        }
        val stale = f.isFile && refresh && System.currentTimeMillis() - f.lastModified() > INDEX_MAX_AGE_MS
        if (!f.isFile || stale) {
            val tmp = File(d, "index.tmp")
            val ok = try {
                val c = open(BASE + "dem60-index.json")
                try {
                    if (c.responseCode == 200) { c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }; true } else false
                } finally { c.disconnect() }
            } catch (e: java.io.IOException) { false }
            if (ok && runCatching { JSONObject(tmp.readText()).getJSONArray("tiles") }.isSuccess) {
                if (f.isFile && sourceOf(f) != sourceOf(tmp)) wipeTiles(d)
                f.delete(); tmp.renameTo(f)
            } else {
                tmp.delete()
                if (!f.isFile) return null          // offline and nothing cached
                f.setLastModified(System.currentTimeMillis() - INDEX_MAX_AGE_MS + 3_600_000L)  // retry in an hour
            }
        }
        return runCatching { JSONObject(f.readText()).getJSONArray("tiles").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }.getOrNull()
    }

    fun tileName(lat: Double, lon: Double): String {
        val s = (Math.floor(lat.coerceIn(-90.0, 89.9999) / TILE) * TILE).toInt()
        val w = (Math.floor((((lon + 540.0) % 360.0) - 180.0) / TILE) * TILE).toInt()
        return "${s}_$w"
    }

    private val loaded = java.util.concurrent.ConcurrentHashMap<String, ShortArray>()

    private val tileLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** One download per tile at a time: the map, the pack step and the 3D view can ask for the same one together. */
    private fun tile(ctx: Context, name: String): ShortArray? =
        loaded[name] ?: synchronized(tileLocks.getOrPut(name) { Any() }) { loaded[name] ?: readTile(ctx, name) }

    private fun readTile(ctx: Context, name: String): ShortArray? {
        val f = File(dir(ctx), "$name.bin")
        if (!f.isFile) {
            val c = open(BASE + "dem60-$name.bin")
            try {
                if (c.responseCode != 200) return null
                val tmp = File(f.parentFile, "$name.tmp")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(f)
            } finally { c.disconnect() }
        }
        val n = TILE * RES
        // A damaged file is deleted, so the next online use downloads it again.
        val bytes = try { java.util.zip.GZIPInputStream(f.inputStream(), 1 shl 16).use { it.readBytes() } }
            catch (e: java.io.IOException) { f.delete(); return null }
        if (bytes.size != n * n * 2) { f.delete(); return null }
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.BIG_ENDIAN).asShortBuffer()
        val arr = ShortArray(n * n).also { bb.get(it) }
        if (loaded.size > 12) loaded.clear()   // a 10-degree tile is 720 KB in memory
        loaded[name] = arr
        return arr
    }

    /** Highest point (ft) of the 1 x 1 degree cell with south-west corner ([lat], [lon]); null if its tile is unavailable. */
    fun cellMaxFt(ctx: Context, lat: Int, lon: Int): Double? {
        val have = index(ctx) ?: return null
        val n = tileName(lat + 0.5, lon + 0.5)
        if (n !in have) return 0.0
        val t = runCatching { tile(ctx, n) }.getOrNull() ?: return null
        val s = n.substringBefore('_').toInt(); val w = n.substringAfter('_').toInt()
        val size = TILE * RES
        val r0 = (s + TILE - (lat + 1)) * RES
        val c0 = (lon - w) * RES
        var m = 0
        for (r in r0 until r0 + RES) for (c in c0 until c0 + RES) { val v = t[r * size + c].toInt(); if (v > m) m = v }
        return m / 0.3048
    }

    /**
     * Heights in metres on a regular lat/lon grid for the 3D spot view: row 0 is the north edge,
     * [step] degrees apart. Cells of tiles that are not published (open sea) are 0; values below 0 are
     * kept (sea). Null when the tile list cannot be had (offline and never downloaded).
     * Needs a background thread: missing tiles are downloaded (about 0.5 MB each).
     */
    fun gridM(ctx: Context, north: Double, west: Double, rows: Int, cols: Int, step: Double): FloatArray? {
        val have = index(ctx) ?: return null
        val size = TILE * RES
        val out = FloatArray(rows * cols)
        // Each tile is asked for once per grid: a tile that cannot be fetched was tried again for every point
        // (up to 32,000 times for one 3D window).
        val got = HashMap<String, ShortArray?>()
        for (r in 0 until rows) {
            val lat = (north - r * step).coerceIn(-89.99, 89.99)
            for (c in 0 until cols) {
                val lon = west + c * step
                val n = tileName(lat, lon)
                if (n !in have) continue
                if (n !in got) got[n] = runCatching { tile(ctx, n) }.getOrNull()
                val t = got[n] ?: continue
                val s = n.substringBefore('_').toInt(); val w = n.substringAfter('_').toInt()
                val lonN = ((lon + 540.0) % 360.0) - 180.0
                val rr = ((s + TILE - lat) * RES).toInt().coerceIn(0, size - 1)
                val cc = ((lonN - w) * RES).toInt().coerceIn(0, size - 1)
                out[r * cols + c] = t[rr * size + cc].toFloat()
            }
        }
        // Land tiles exist here but none is on the phone: say so, instead of drawing it all as sea.
        return if (got.isNotEmpty() && got.values.all { it == null }) null else out
    }

    /**
     * Elevation in feet for each point (max of the ~1.85 km cell it falls in), or null when the tiles
     * cannot be reached (offline, not published yet): the caller then falls back to Open-Meteo.
     */
    fun elevationsFt(ctx: Context, pts: List<Pair<Double, Double>>, progress: (String) -> Unit = {}): List<Double>? {
        val have = index(ctx, refresh = true) ?: return null
        val names = pts.map { tileName(it.first, it.second) }
        val need = names.distinct().filter { it in have }
        need.forEachIndexed { i, n ->
            progress("Terrain tiles ${i + 1}/${need.size}" + if (File(dir(ctx), "$n.bin").isFile) " (on phone)" else " (downloading)")
            if (!File(dir(ctx), "$n.bin").isFile && runCatching { tile(ctx, n) }.getOrNull() == null) return null
        }
        val size = TILE * RES
        return pts.mapIndexed { i, (lat, lon) ->
            val n = names[i]
            if (n !in have) return@mapIndexed 0.0                       // all-sea tile
            val t = tile(ctx, n) ?: return null
            val s = n.substringBefore('_').toInt(); val w = n.substringAfter('_').toInt()
            val lonN = ((lon + 540.0) % 360.0) - 180.0
            val r = ((s + TILE - lat) * RES).toInt().coerceIn(0, size - 1)
            val c = ((lonN - w) * RES).toInt().coerceIn(0, size - 1)
            t[r * size + c] / 0.3048
        }
    }
}
