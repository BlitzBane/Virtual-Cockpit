package com.adityaapte.virtualcockpit

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Grok's prebuilt OSM scenery extras (release "osm-extras", OSM planet 2026-12-07, © OpenStreetMap contributors, ODbL):
 * - landmark tiles extras/<floor(lat)>_<floor(lon)>.json.gz in extras_lat_<band>.zip (band = floor(lat / 10) * 10),
 * - per-airport woods woods/<KEY>.json.gz in woods_<first char lower-case>.zip.
 * The zips are up to 82 MB, so single members are read with HTTP Range requests (the zips are ZIP_STORED: a member's
 * bytes are its .json.gz as is). Cached in files/osmx; a member the zip does not have is remembered as ".none".
 * Live Overpass stays only as the fallback when the release cannot be reached.
 */
object OsmExtras {
    private const val BASE = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/osm-extras/"

    /** Central directory of each zip read this session: member name -> (local header offset, size). */
    private val dirs = ConcurrentHashMap<String, Map<String, LongArray>>()

    private fun dir(ctx: Context) = File(ctx.filesDir, "osmx").apply { mkdirs() }

    /** Landmark tile key for a point. */
    fun tileKey(lat: Double, lon: Double) = "${floor(lat).toInt()}_${floor(lon).toInt()}"

    /**
     * The landmark tile's GeoJSON text: cached, else fetched. Null = no tile (no landmarks there). Throws when the
     * release cannot be reached, so the caller can fall back to Overpass.
     */
    fun tile(ctx: Context, key: String, fetch: Boolean = true): String? {
        val band = floor(key.substringBefore('_').toInt() / 10.0).toInt() * 10
        return member(ctx, "extras_lat_$band.zip", "extras/$key.json.gz", "x_$key", fetch)
    }

    /** 2 = landmark tile on the phone, 1 = known empty, 0 = not fetched yet. */
    fun tileState(ctx: Context, key: String) = when {
        File(dir(ctx), "x_$key.json.gz").isFile -> 2
        File(dir(ctx), "x_$key.none").isFile -> 1
        else -> 0
    }

    /** The airport's woods GeoJSON text (wood/forest polygons, tree rows, trees within 10 km), or null. */
    fun woods(ctx: Context, icao: String, fetch: Boolean = true): String? {
        val k = icao.uppercase()
        return member(ctx, "woods_${k.first().lowercaseChar()}.zip", "woods/$k.json.gz", "w_$k", fetch)
    }

    private fun member(ctx: Context, zip: String, name: String, cacheName: String, fetch: Boolean): String? {
        val f = File(dir(ctx), "$cacheName.json.gz"); val none = File(dir(ctx), "$cacheName.none")
        if (!f.isFile) {
            if (none.isFile || !fetch) return null
            val entry = central(zip)[name]
            if (entry == null) { none.createNewFile(); return null }
            val (off, size) = entry[0] to entry[1]
            // Local header (30 bytes + name + extra) then the data; the local extra field may differ from the central one.
            val head = get(zip, "$off-${off + 29}")
            val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            require(bb.getInt(0) == 0x04034b50) { "bad local header in $zip" }
            val start = off + 30 + (bb.getShort(26).toInt() and 0xffff) + (bb.getShort(28).toInt() and 0xffff)
            val data = get(zip, "$start-${start + size - 1}")
            val tmp = File(f.path + ".part"); tmp.writeBytes(data); tmp.renameTo(f)
        }
        return try {
            java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            f.delete()   // damaged on disk: fetched again next time
            throw e
        }
    }

    /** Member name -> [local header offset, stored size], from the zip's end-of-central-directory record. */
    private fun central(zip: String): Map<String, LongArray> = dirs.getOrPut(zip) {
        // GitHub's storage refuses suffix ranges ("bytes=-N"): read the size from a 1-byte range first.
        val total = getWithTotal(zip, "0-0").second
        require(total > 0) { "no size for $zip" }
        val t = get(zip, "${maxOf(0L, total - 65_558)}-${total - 1}")
        val tb = ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN)
        var e = t.size - 22
        while (e >= 0 && tb.getInt(e) != 0x06054b50) e--
        require(e >= 0) { "no zip directory in $zip" }
        val count = tb.getShort(e + 10).toInt() and 0xffff
        val cdSize = tb.getInt(e + 12).toLong() and 0xffffffffL
        val cdOff = tb.getInt(e + 16).toLong() and 0xffffffffL
        val tailStart = total - t.size
        val cd = if (cdOff >= tailStart) t.copyOfRange((cdOff - tailStart).toInt(), (cdOff - tailStart + cdSize).toInt())
                 else get(zip, "$cdOff-${cdOff + cdSize - 1}")
        val b = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)
        val out = HashMap<String, LongArray>(count * 2)
        var p = 0
        repeat(count) {
            if (p + 46 > cd.size || b.getInt(p) != 0x02014b50) return@repeat
            val size = b.getInt(p + 20).toLong() and 0xffffffffL
            val nl = b.getShort(p + 28).toInt() and 0xffff; val xl = b.getShort(p + 30).toInt() and 0xffff
            val cl = b.getShort(p + 32).toInt() and 0xffff
            val off = b.getInt(p + 42).toLong() and 0xffffffffL
            out[String(cd, p + 46, nl, Charsets.UTF_8)] = longArrayOf(off, size)
            p += 46 + nl + xl + cl
        }
        out
    }

    private fun get(zip: String, range: String): ByteArray = getWithTotal(zip, range).first

    /** Range request on a release asset (redirects followed by hand so the Range header reaches the storage host). */
    private fun getWithTotal(zip: String, range: String): Pair<ByteArray, Long> {
        var u = BASE + zip
        repeat(5) {
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", "VirtualCockpit/2"); setRequestProperty("Range", "bytes=$range")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location") ?: error("redirect without Location")).toString(); return@repeat }
                if (code != 206) error("HTTP $code for $zip")
                val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                return c.inputStream.use { it.readBytes() } to total
            } finally { c.disconnect() }
        }
        error("too many redirects")
    }

    /** Convenience for callers that want parsed JSON. */
    fun parse(text: String?): JSONObject? = text?.let { runCatching { JSONObject(it) }.getOrNull() }
}
