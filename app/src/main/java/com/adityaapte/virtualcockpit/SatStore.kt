package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.adityaapte.virtualcockpit.navmath.Terrain
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Satellite imagery for the 3D spot view: 1 x 1 degree true-colour JPEG cells (1024 px, north up)
 * from this app's "sat-s2-2021" release (tools/sat, ESA WorldCover Sentinel-2 2021 composite,
 * CC BY 4.0). Cells live in 10 x 10 degree block files; the phone reads a block's header once and
 * then fetches single cells with HTTP Range requests, so a route only costs the cells it touches.
 * Cached in files/sat and shared by every plan. Black pixels = no data (sea, masked cloud/snow):
 * the renderer shows its own terrain colours there.
 */
object SatStore {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/sat-s2-2021/"
    private val MAGIC = "VCSAT1".toByteArray()
    const val ATTRIBUTION = "Imagery: modified Copernicus Sentinel data 2021, ESA WorldCover (CC BY 4.0)"
    private const val INDEX_MAX_AGE_MS = 24 * 3_600_000L

    private fun dir(ctx: Context) = File(ctx.filesDir, "sat").apply { mkdirs() }
    private fun cellFile(ctx: Context, lat: Int, lon: Int) = File(dir(ctx), "${lat}_$lon.jpg")
    /** Marker for a cell the release does not have (open sea, Antarctica...). */
    private fun noneFile(ctx: Context, lat: Int, lon: Int) = File(dir(ctx), "${lat}_$lon.none")

    private class Entry(val offset: Int, val length: Int)
    private val headers = ConcurrentHashMap<String, Map<Pair<Int, Int>, Entry>>()
    /** Cells that failed to download recently (ms), so an offline view does not keep retrying. */
    private val failedAt = ConcurrentHashMap<Pair<Int, Int>, Long>()

    fun has(ctx: Context, lat: Int, lon: Int) = cellFile(ctx, lat, lon).isFile || noneFile(ctx, lat, lon).isFile

    private fun open(url: String, range: String? = null): HttpURLConnection {
        // Redirects are followed by hand so the Range header reaches the storage host too.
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

    private fun blockName(lat: Int, lon: Int) = "${Math.floorDiv(lat, 10) * 10}_${Math.floorDiv(lon, 10) * 10}"

    /** Block names in the release, cached for a day; null when offline with nothing cached. */
    fun index(ctx: Context): Set<String>? {
        val f = File(dir(ctx), "index.json")
        if (!f.isFile || System.currentTimeMillis() - f.lastModified() > INDEX_MAX_AGE_MS) {
            runCatching {
                val c = open(BASE + "sat-index.json")
                try {
                    if (c.responseCode == 200) {
                        val txt = c.inputStream.bufferedReader().readText()
                        JSONObject(txt).getJSONObject("blocks")
                        f.writeText(txt)
                    }
                } finally { c.disconnect() }
            }
        }
        return runCatching { JSONObject(f.readText()).getJSONObject("blocks").keys().asSequence().toSet() }.getOrNull()
    }

    private fun header(ctx: Context, block: String): Map<Pair<Int, Int>, Entry>? {
        headers[block]?.let { return it }
        val f = File(dir(ctx), "h-$block.bin")
        if (!f.isFile) {
            // Up to 100 cells x 12 bytes + 12: one small request.
            val c = open(BASE + "sat-$block.bin", "0-1211")
            try {
                if (c.responseCode !in listOf(200, 206)) return null
                val buf = ByteArray(1212)
                var n = 0
                c.inputStream.use { i -> while (n < buf.size) { val r = i.read(buf, n, buf.size - n); if (r < 0) break; n += r } }
                f.writeBytes(buf.copyOf(n))
            } finally { c.disconnect() }
        }
        val m = HashMap<Pair<Int, Int>, Entry>()
        DataInputStream(f.inputStream().buffered()).use { d ->
            val magic = ByteArray(8); d.readFully(magic)
            if (!magic.copyOf(6).contentEquals(MAGIC)) { f.delete(); return null }
            val count = d.readInt()
            repeat(count) { m[d.readShort().toInt() to d.readShort().toInt()] = Entry(d.readInt(), d.readInt()) }
        }
        headers[block] = m
        return m
    }

    /** Downloads one cell if needed. True when the cell (or a "no imagery here" marker) is on the phone. */
    fun fetch(ctx: Context, lat: Int, lon: Int): Boolean {
        if (has(ctx, lat, lon)) return true
        val key = lat to lon
        failedAt[key]?.let { if (System.currentTimeMillis() - it < 120_000) return false }
        return try {
            val block = blockName(lat, lon)
            val idx = index(ctx) ?: throw java.io.IOException("offline")
            if (block !in idx) { noneFile(ctx, lat, lon).writeText(""); return true }
            val h = header(ctx, block) ?: throw java.io.IOException("no header")
            val e = h[key] ?: run { noneFile(ctx, lat, lon).writeText(""); return true }
            val c = open(BASE + "sat-$block.bin", "${e.offset}-${e.offset + e.length - 1}")
            try {
                if (c.responseCode != 206) throw java.io.IOException("HTTP ${c.responseCode}")
                val tmp = File(dir(ctx), "${lat}_$lon.tmp")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                if (tmp.length() != e.length.toLong()) { tmp.delete(); throw java.io.IOException("short read") }
                tmp.renameTo(cellFile(ctx, lat, lon))
            } finally { c.disconnect() }
            true
        } catch (e: Exception) {
            failedAt[key] = System.currentTimeMillis(); false
        }
    }

    /** Decoded cell (null = none on the phone or no imagery). [sample] = BitmapFactory inSampleSize. */
    fun bitmap(ctx: Context, lat: Int, lon: Int, sample: Int = 1): Bitmap? {
        val f = cellFile(ctx, lat, lon)
        if (!f.isFile) return null
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
    }

    /** 1-degree cells along a route: every 10 NM, on the track and 30 NM either side, plus 3 x 3 around each end. */
    fun routeCells(pts: List<Pair<Double, Double>>): List<Pair<Int, Int>> {
        val s = Terrain.samples(pts, 10.0, listOf(-30.0, 0.0, 30.0)).map { floor(it.lat).toInt() to floor(it.lon).toInt() }
        val ends = listOfNotNull(pts.firstOrNull(), pts.lastOrNull()).flatMap { (la, lo) ->
            (-1..1).flatMap { a -> (-1..1).map { b -> floor(la).toInt() + a to floor(lo).toInt() + b } }
        }
        return (s + ends).map { (la, lo) -> la to (Math.floorMod(lo + 180, 360) - 180) }.filter { it.first in -90..89 }.distinct()
    }

    fun sizeBytes(ctx: Context, cells: List<Pair<Int, Int>>) = cells.sumOf { cellFile(ctx, it.first, it.second).length() }

    /** Flight Pack step: every cell of the corridor. */
    fun fetchRoute(ctx: Context, pts: List<Pair<Double, Double>>, progress: (String) -> Unit): String {
        val cells = routeCells(pts)
        if (index(ctx) == null) error("satellite index unreachable")
        var failed = 0
        cells.forEachIndexed { i, (la, lo) ->
            if (i % 3 == 0) progress("Satellite ${i * 100 / cells.size.coerceAtLeast(1)}% (${"%.0f".format(sizeBytes(ctx, cells) / 1e6)} MB)")
            if (!fetch(ctx, la, lo)) failed++
        }
        if (failed > cells.size / 4) error("$failed of ${cells.size} cells failed")
        val withImg = cells.count { cellFile(ctx, it.first, it.second).isFile }
        return "$withImg cells · %.0f MB".format(sizeBytes(ctx, cells) / 1e6) + if (failed > 0) " · $failed missing" else ""
    }

    fun hasRoute(ctx: Context, pts: List<Pair<Double, Double>>) = routeCells(pts).all { has(ctx, it.first, it.second) }
}
