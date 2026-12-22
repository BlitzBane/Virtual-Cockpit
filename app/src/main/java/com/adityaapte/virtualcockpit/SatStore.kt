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
 *
 * RED AND BLUE ARE SWAPPED in every published cell: tools/sat read bands [3, 2, 1] of the composite, whose band 1 is
 * already red. The releases and the cells saved on phones stay as they are (their layout is an API), so whoever shows
 * the colours swaps them back (SpotRenderer's terrain shader). Corrected data would need a new release name.
 */
object SatStore {
    /** True when the phone has a network with internet (imagery is fetched only then). */
    fun online(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    /**
     * A published imagery set. [sub] = tiles per degree: 1 = the worldwide 1-degree cells (~100 m/px),
     * 8 = the 1/8-degree airport detail subtiles (~13.5 m/px, 3 x 3 around every large airport).
     */
    class Product(val sub: Int, val rel: String, val prefix: String, val indexName: String, val dirName: String)
    val BASE_SET = Product(1, "sat-s2-2021", "sat-", "sat-index.json", "sat")
    val DETAIL = Product(8, "sat-s2-2021-hi", "hi-", "hi-index.json", "sat-hi")
    private fun base(p: Product) = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/${p.rel}/"
    private val MAGIC = "VCSAT1".toByteArray()
    const val ATTRIBUTION = "Imagery: modified Copernicus Sentinel data 2021, ESA WorldCover (CC BY 4.0)"
    private const val INDEX_MAX_AGE_MS = 24 * 3_600_000L

    private fun dir(ctx: Context, p: Product = BASE_SET) = File(ctx.filesDir, p.dirName).apply { mkdirs() }
    private fun cellFile(ctx: Context, lat: Int, lon: Int, p: Product = BASE_SET) = File(dir(ctx, p), "${lat}_$lon.jpg")
    /** Marker for a cell the release does not have (open sea, Antarctica, no airport nearby...). */
    private fun noneFile(ctx: Context, lat: Int, lon: Int, p: Product = BASE_SET) = File(dir(ctx, p), "${lat}_$lon.none")

    private class Entry(val offset: Int, val length: Int)
    private val headers = ConcurrentHashMap<String, Map<Pair<Int, Int>, Entry>>()
    /** Cells that failed to download recently (ms), so an offline view does not keep retrying. */
    private val failedAt = ConcurrentHashMap<Triple<Int, Int, Int>, Long>()

    fun has(ctx: Context, lat: Int, lon: Int, p: Product = BASE_SET) = cellFile(ctx, lat, lon, p).isFile || noneFile(ctx, lat, lon, p).isFile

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

    private fun blockName(lat: Int, lon: Int, p: Product) =
        "${Math.floorDiv(Math.floorDiv(lat, p.sub), 10) * 10}_${Math.floorDiv(Math.floorDiv(lon, p.sub), 10) * 10}"

    /** Block names in the release, cached for a day; null when offline with nothing cached. */
    fun index(ctx: Context, p: Product = BASE_SET): Set<String>? {
        val f = File(dir(ctx, p), "index.json")
        if (!f.isFile || System.currentTimeMillis() - f.lastModified() > INDEX_MAX_AGE_MS) {
            runCatching {
                val c = open(base(p) + p.indexName)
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

    private fun header(ctx: Context, block: String, p: Product): Map<Pair<Int, Int>, Entry>? {
        headers[p.prefix + block]?.let { return it }
        val f = File(dir(ctx, p), "h-$block.bin")
        if (!f.isFile) {
            // Up to 100 cells x 12 bytes + 12: one small request.
            // Header: 12 bytes + 12 per entry; the airport detail blocks can hold a few thousand.
            val c = open(base(p) + p.prefix + "$block.bin", if (p.sub == 1) "0-1211" else "0-65535")
            try {
                if (c.responseCode !in listOf(200, 206)) return null
                val buf = ByteArray(if (p.sub == 1) 1212 else 65536)
                var n = 0
                c.inputStream.use { i -> while (n < buf.size) { val r = i.read(buf, n, buf.size - n); if (r < 0) break; n += r } }
                val tmp = File.createTempFile("h-", ".tmp", f.parentFile)
                tmp.writeBytes(buf.copyOf(n))
                if (!tmp.renameTo(f)) tmp.delete()
            } finally { c.disconnect() }
        }
        val m = HashMap<Pair<Int, Int>, Entry>()
        DataInputStream(f.inputStream().buffered()).use { d ->
            val magic = ByteArray(8); d.readFully(magic)
            if (!magic.copyOf(6).contentEquals(MAGIC)) { f.delete(); return null }
            val count = d.readInt()
            if (12 + 12L * count > f.length()) { f.delete(); return null }
            repeat(count) { m[d.readShort().toInt() to d.readShort().toInt()] = Entry(d.readInt(), d.readInt()) }
        }
        headers[p.prefix + block] = m
        return m
    }

    /** Downloads one cell if needed. True when the cell (or a "no imagery here" marker) is on the phone. */
    fun fetch(ctx: Context, lat: Int, lon: Int, p: Product = BASE_SET): Boolean {
        if (has(ctx, lat, lon, p)) return true
        val key = lat to lon
        val fk = Triple(p.sub, lat, lon)
        failedAt[fk]?.let { if (System.currentTimeMillis() - it < 120_000) return false }
        return try {
            val block = blockName(lat, lon, p)
            val idx = index(ctx, p) ?: throw java.io.IOException("offline")
            if (block !in idx) { noneFile(ctx, lat, lon, p).writeText(""); return true }
            val h = header(ctx, block, p) ?: throw java.io.IOException("no header")
            val e = h[key] ?: run { noneFile(ctx, lat, lon, p).writeText(""); return true }
            val c = open(base(p) + p.prefix + "$block.bin", "${e.offset}-${e.offset + e.length - 1}")
            try {
                if (c.responseCode != 206) throw java.io.IOException("HTTP ${c.responseCode}")
                val tmp = File(dir(ctx, p), "${lat}_$lon.tmp")
                c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                if (tmp.length() != e.length.toLong()) { tmp.delete(); throw java.io.IOException("short read") }
                tmp.renameTo(cellFile(ctx, lat, lon, p))
            } finally { c.disconnect() }
            true
        } catch (e: Exception) {
            failedAt[fk] = System.currentTimeMillis(); false
        }
    }

    fun bitmapExists(ctx: Context, lat: Int, lon: Int, p: Product = BASE_SET) = cellFile(ctx, lat, lon, p).isFile

    /** Decoded cell (null = none on the phone or no imagery). [sample] = BitmapFactory inSampleSize. */
    fun bitmap(ctx: Context, lat: Int, lon: Int, sample: Int = 1, p: Product = BASE_SET): Bitmap? {
        val f = cellFile(ctx, lat, lon, p)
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

    fun sizeBytes(ctx: Context, cells: List<Pair<Int, Int>>, p: Product = BASE_SET) = cells.sumOf { cellFile(ctx, it.first, it.second, p).length() }

    /** Airport detail subtiles (1/8 degree) around the route's ends: 3 x 3 = what the release has. */
    fun detailCells(pts: List<Pair<Double, Double>>): List<Pair<Int, Int>> =
        listOfNotNull(pts.firstOrNull(), pts.lastOrNull()).flatMap { (la, lo) ->
            (-1..1).flatMap { a -> (-1..1).map { b -> floor(la * 8).toInt() + a to (Math.floorMod(floor(lo * 8).toInt() + b + 1440, 2880) - 1440) } }
        }.distinct()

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
        // Airport detail (only where the release has it; a missing index is not an error).
        val det = detailCells(pts)
        if (index(ctx, DETAIL) != null) det.forEach { (y, x) -> fetch(ctx, y, x, DETAIL) }
        val withImg = cells.count { cellFile(ctx, it.first, it.second).isFile }
        val nDet = det.count { cellFile(ctx, it.first, it.second, DETAIL).isFile }
        val mb = (sizeBytes(ctx, cells) + sizeBytes(ctx, det, DETAIL)) / 1e6
        return "$withImg cells" + (if (nDet > 0) " + $nDet airport detail" else "") + " · %.0f MB".format(mb) +
            if (failed > 0) " · $failed missing" else ""
    }

    fun hasRoute(ctx: Context, pts: List<Pair<Double, Double>>) = routeCells(pts).all { has(ctx, it.first, it.second) } &&
        detailCells(pts).all { has(ctx, it.first, it.second, DETAIL) }
}
