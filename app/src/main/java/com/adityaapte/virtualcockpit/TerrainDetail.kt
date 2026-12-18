package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.HeightGrid
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.cos

/**
 * Detailed terrain round large airports for the 3D view (the "terrain-hi30" release, tools/terrain/build_hi30.py):
 * Copernicus GLO-30 average heights at 1 arc-second (~30 m) near the field and 3 arc-seconds (~90 m) out to about
 * 14 km. Each airport is one gzip member inside a 10-degree block file, fetched with an HTTP Range request
 * (100 to 250 kB) and cached in files/demhi. The 1' terrain tiles (MORA, TAWS) are not affected.
 */
object TerrainDetail {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/terrain-hi30/"
    const val ATTRIBUTION = "3D terrain detail: Copernicus GLO-30 (DLR/Airbus, EU/ESA)"
    private const val INDEX_MAX_AGE_MS = 7 * 24 * 3_600_000L
    private const val RETRY_MS = 5 * 60_000L

    class Patch(val id: String, val lat: Double, val lon: Double, val near: HeightGrid, val mid: HeightGrid)
    private class Entry(val lat: Double, val lon: Double, val block: String, val offset: Long, val length: Int)

    private fun dir(ctx: Context) = File(ctx.filesDir, "demhi").apply { mkdirs() }
    private fun file(ctx: Context, id: String) = File(dir(ctx), "${id.replace(Regex("[^A-Za-z0-9_-]"), "_")}.gz")

    @Volatile private var entries: Map<String, Entry>? = null
    private val failedAt = ConcurrentHashMap<String, Long>()
    @Volatile private var indexFailedAt = 0L
    @Volatile private var last: Patch? = null

    private fun open(url: String, range: String? = null): HttpURLConnection {
        // Redirects by hand so the Range header reaches the storage host too (as SatStore).
        var u = url
        repeat(5) {
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", "VirtualCockpit/2")
                if (range != null) setRequestProperty("Range", "bytes=$range")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location"); c.disconnect()
                u = URL(URL(u), loc ?: error("redirect without Location")).toString()
            } else return c
        }
        error("too many redirects")
    }

    /** Airports in the release; refreshed weekly when online. Null when it was never fetched and cannot be now. */
    private fun index(ctx: Context, network: Boolean = true): Map<String, Entry>? {
        entries?.let { return it }
        val f = File(dir(ctx), "index.json")
        val stale = !f.isFile || System.currentTimeMillis() - f.lastModified() > INDEX_MAX_AGE_MS
        if (!network && !f.isFile) return null
        if (network && stale && SatStore.online(ctx) && System.currentTimeMillis() - indexFailedAt > RETRY_MS) {
            val tmp = File(dir(ctx), "index.tmp")
            val ok = runCatching {
                val c = open(BASE + "hi30-index.json")
                try {
                    if (c.responseCode == 200) { c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }; true } else false
                } finally { c.disconnect() }
            }.getOrDefault(false) && runCatching { JSONObject(tmp.readText()).getJSONObject("airports") }.isSuccess
            if (ok) {
                // A rebuilt release can move airports inside the blocks: cached patches are then fetched again.
                if (f.isFile && runCatching { JSONObject(f.readText()).optInt("version") }.getOrNull() !=
                    runCatching { JSONObject(tmp.readText()).optInt("version") }.getOrNull()) {
                    dir(ctx).listFiles()?.forEach { if (it.name.endsWith(".gz")) it.delete() }
                }
                f.delete(); tmp.renameTo(f)
            } else { tmp.delete(); indexFailedAt = System.currentTimeMillis() }
        }
        if (!f.isFile) return null
        val map = runCatching {
            val a = JSONObject(f.readText()).getJSONObject("airports")
            val out = HashMap<String, Entry>(a.length() * 2)
            for (k in a.keys()) {
                val v = a.getJSONArray(k)
                out[k] = Entry(v.getDouble(0), v.getDouble(1), v.getString(2), v.getLong(3), v.getInt(4))
            }
            out
        }.getOrNull() ?: return null
        entries = map
        return map
    }

    /** The airport whose patch covers [lat]/[lon] best (within ~13 km of it), or null. */
    fun nearest(ctx: Context, lat: Double, lon: Double, network: Boolean = true): String? {
        val idx = index(ctx, network) ?: return null
        val k = cos(Math.toRadians(lat))
        var best: String? = null; var bestD = Double.MAX_VALUE
        for ((id, e) in idx) {
            val dLat = abs(e.lat - lat); if (dLat > 0.12) continue
            val dLon = abs(e.lon - lon) * k; if (dLon > 0.12) continue
            val d = dLat * dLat + dLon * dLon
            if (d < bestD) { bestD = d; best = id }
        }
        return best
    }

    fun inRelease(ctx: Context, id: String) = index(ctx)?.containsKey(id) == true

    /** The patch for an airport of a flight plan: its own when published, else the published one nearest it. */
    fun idFor(ctx: Context, ident: String, lat: Double, lon: Double, network: Boolean = true): String? =
        if (index(ctx, network)?.containsKey(ident) == true) ident else nearest(ctx, lat, lon, network)

    /** Flight Pack: true when every endpoint with a published patch has it saved (no network). */
    fun saved(ctx: Context, ends: List<Triple<String, Double, Double>>): Boolean {
        if (index(ctx, false) == null) return false
        return ends.all { (i, la, lo) -> idFor(ctx, i, la, lo, false)?.let { has(ctx, it) } ?: true }
    }

    /** Flight Pack step: saves the patches round both ends; returns the line shown under the step. */
    fun fetchFor(ctx: Context, ends: List<Triple<String, Double, Double>>): String {
        if (index(ctx) == null) return "Terrain detail list not reachable: try again online"
        val parts = ends.distinctBy { it.first }.map { (i, la, lo) ->
            val id = idFor(ctx, i, la, lo) ?: return@map "$i: none published (not a large airport)"
            if (fetch(ctx, id)) "$i: saved" + (if (id != i) " ($id)" else "") else "$i: download failed"
        }
        return parts.joinToString(" · ")
    }
    fun has(ctx: Context, id: String) = file(ctx, id).isFile

    /** Downloads one airport's patch (Range request); false when offline, not published or it failed. */
    fun fetch(ctx: Context, id: String): Boolean {
        if (has(ctx, id)) return true
        val e = index(ctx)?.get(id) ?: return false
        if (System.currentTimeMillis() - (failedAt[id] ?: 0L) < RETRY_MS || !SatStore.online(ctx)) return false
        val out = file(ctx, id); val tmp = File(out.path + ".tmp")
        val ok = runCatching {
            val c = open(BASE + e.block, "${e.offset}-${e.offset + e.length - 1}")
            try {
                if (c.responseCode != 206 && c.responseCode != 200) return@runCatching false
                val bytes = c.inputStream.use { it.readBytes() }
                // A 200 is the whole block (no Range support on the way): take our member from it.
                val mine = if (c.responseCode == 200) bytes.copyOfRange(e.offset.toInt(), (e.offset + e.length).toInt()) else bytes
                if (mine.size != e.length) return@runCatching false
                tmp.writeBytes(mine)
                parse(id, e.lat, e.lon, tmp) != null
            } finally { c.disconnect() }
        }.getOrDefault(false)
        if (ok) tmp.renameTo(out) else { tmp.delete(); failedAt[id] = System.currentTimeMillis() }
        return ok
    }

    /** The saved patch for [id] (the last one stays in memory), or null. */
    fun load(ctx: Context, id: String): Patch? {
        last?.takeIf { it.id == id }?.let { return it }
        val e = index(ctx)?.get(id)
        val f = file(ctx, id).takeIf { it.isFile } ?: return null
        return parse(id, e?.lat ?: 0.0, e?.lon ?: 0.0, f)?.also { last = it }
    }

    private fun parse(id: String, lat: Double, lon: Double, f: File): Patch? = runCatching {
        DataInputStream(GZIPInputStream(f.inputStream().buffered()).buffered()).use { d ->
            val magic = ByteArray(4); d.readFully(magic)
            if (String(magic, Charsets.US_ASCII) != "VCH1") return@use null
            d.readShort() // format version
            val count = d.readShort().toInt()
            val grids = ArrayList<HeightGrid>(count)
            repeat(count) {
                val north = d.readDouble(); val west = d.readDouble(); val stepAs = d.readInt(); val n = d.readInt()
                if (n !in 2..2000) return@use null
                val h = FloatArray(n * n)
                val raw = ByteArray(n * n * 2); d.readFully(raw)
                for (i in 0 until n * n) h[i] = ((raw[2 * i].toInt() shl 8) or (raw[2 * i + 1].toInt() and 0xff)).toShort() * 0.25f
                grids += HeightGrid(north, west, stepAs / 3600.0, n, h)
            }
            if (grids.size < 2) null else Patch(id, lat, lon, grids[0], grids[1])
        }
    }.getOrNull()
}
