package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.distanceNm
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import kotlin.math.floor

/**
 * Worldwide data derived in CI from the adsb.lol globe history (ODbL 1.0), published as release
 * assets of this app's repository (tools/adsb, .github/workflows/adsb.yml):
 *  - "adsb-global": typical as-flown departure/arrival tracks for every large and medium airport
 *    with enough flights (typical-<first ICAO letter>), and the latest as-flown path of each airline
 *    flight (routes-<first callsign letter>). These are NOT published SIDs/STARs or filed flight
 *    plans; no free worldwide source of those exists.
 *  - "adsb-YYYY-MM-DD": that day's traffic in 20 x 20 degree cells (30 s points) for Relive replay,
 *    published the day after.
 */
object AdsbStore {
    private const val REPO = "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/"
    private const val GLOBAL = REPO + "adsb-global/"
    private const val CELL = 20
    const val ATTRIBUTION = "Traffic, typical tracks and as-flown routes: adsb.lol (ODbL 1.0)"

    data class Typical(val airport: String, val kind: String, val rwy: String, val dir: Int, val n: Int, val spreadNm: Double,
                       val pts: List<Triple<Double, Double, Int>>) {
        val label get() = "${if (kind == "DEP") "DEP" else "ARR"} RWY $rwy · ${if (kind == "DEP") "towards" else "from"} ${dirName(dir)}"
    }

    /** Typical track shown on the map (FMS › PROC). */
    val selected = MutableStateFlow<Typical?>(null)

    private fun dir(ctx: Context) = File(ctx.filesDir, "adsb").apply { mkdirs() }
    private fun shardKey(icao: String) = icao.trim().uppercase().take(1)
    private fun typicalFile(ctx: Context, icao: String) = File(dir(ctx), "typical-${shardKey(icao)}.json")
    // Real shards carry "generated"; build 145 could leave a 15-byte empty placeholder, which counts as missing.
    fun hasTypical(ctx: Context, icao: String) = icao.isNotBlank() && typicalFile(ctx, icao).let { it.isFile && it.length() > 40 }
    /** Downloaded within [maxAgeMs] for every airport given. */
    fun typicalFresh(ctx: Context, icaos: List<String>, maxAgeMs: Long = 7 * 86_400_000L) =
        icaos.all { hasTypical(ctx, it) && System.currentTimeMillis() - typicalFile(ctx, it).lastModified() < maxAgeMs }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "VirtualCockpit/2")
    }

    /** Downloads a gzip asset unpacked to [dest]. False on 404. */
    private fun download(url: String, dest: File, gz: Boolean): Boolean {
        val c = open(url)
        try {
            if (c.responseCode == 404) return false
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            (if (gz) GZIPInputStream(c.inputStream, 1 shl 16) else c.inputStream).use { ins -> tmp.outputStream().use { ins.copyTo(it) } }
            if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
            return true
        } finally { c.disconnect() }
    }

    /** Downloads the typical-track shards for these airports. Returns a short summary. */
    fun fetchTypical(ctx: Context, icaos: List<String>): String {
        val keys = icaos.filter { it.isNotBlank() }.map { shardKey(it) }.distinct()
        // A letter with no file (404) is simply not written, so the next pack run asks again.
        val absent = keys.filterNot { k -> download(GLOBAL + "typical-$k.json.gz", File(dir(ctx), "typical-$k.json"), gz = true).also { cache.remove(k) } }
        return typicalSummary(ctx, icaos, absent.toSet())
    }

    /** "VOMM 31 tracks · VICG 11 tracks" from what is on the phone. */
    fun typicalSummary(ctx: Context, icaos: List<String>, absent: Set<String> = emptySet()): String =
        icaos.filter { it.isNotBlank() }.distinct().joinToString(" · ") { ap ->
            val n = typical(ctx, ap).size
            when {
                shardKey(ap) in absent -> "$ap not published yet"
                !hasTypical(ctx, ap) -> "$ap not downloaded"
                n == 0 -> "$ap none (fewer than 3 flights seen)"
                else -> "$ap $n tracks"
            }
        }.ifBlank { "No airports" }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    fun typical(ctx: Context, icao: String): List<Typical> {
        val k = shardKey(icao)
        if (k.isEmpty()) return emptyList()
        val doc = cache[k] ?: runCatching { JSONObject(typicalFile(ctx, icao).readText()) }.getOrNull()?.also { cache[k] = it } ?: return emptyList()
        val arr = doc.optJSONObject("airports")?.optJSONArray(icao.uppercase()) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val p = o.optJSONArray("pts") ?: return@mapNotNull null
            Typical(icao.uppercase(), o.optString("kind"), o.optString("rwy"), o.optInt("dir"), o.optInt("n"), o.optDouble("spreadNm"),
                (0 until p.length()).map { j -> p.getJSONArray(j).let { Triple(it.getDouble(0), it.getDouble(1), it.getInt(2)) } })
        }
    }

    // ---------------- as-flown routes ----------------

    data class FlownRoute(val callsign: String, val from: String, val to: String, val t0Ms: Long,
                          /** (lat, lon, altFt) */
                          val pts: List<Triple<Double, Double, Int>>)

    /**
     * Latest path flown by any of [callsigns] between [from] and [to], from the last few days of
     * adsb.lol data. Null when none was seen (new flight, no feeder coverage, or flight crossing
     * midnight UTC, which the daily files split).
     */
    fun fetchFlownRoute(ctx: Context, callsigns: List<String>, from: String, to: String): FlownRoute? {
        var best: FlownRoute? = null
        for (k in callsigns.map { it.take(1).uppercase() }.filter { it.isNotEmpty() }.distinct()) {
            val f = File(dir(ctx), "routes-$k.json")
            val fresh = f.isFile && System.currentTimeMillis() - f.lastModified() < 86_400_000L
            if (!fresh && !download(GLOBAL + "routes-$k.json.gz", f, gz = true)) continue
            val flights = runCatching { JSONObject(f.readText()).optJSONObject("flights") }.getOrNull() ?: continue
            for (cs in callsigns) {
                val arr = flights.optJSONArray(cs.uppercase()) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (!o.optString("d").equals(from, true) || !o.optString("a").equals(to, true)) continue
                    val t0 = o.optLong("t0") * 1000
                    if (best != null && best.t0Ms >= t0) continue
                    val p = o.getJSONArray("p")
                    best = FlownRoute(cs.uppercase(), from.uppercase(), to.uppercase(), t0,
                        (0 until p.length()).map { j -> p.getJSONArray(j).let { Triple(it.getDouble(0), it.getDouble(1), it.getInt(2) * 100) } })
                }
            }
        }
        return best
    }

    /** Latest path any airline flew from [from] to [to] (fallback when the flight number can't be matched). */
    fun fetchPairRoute(ctx: Context, from: String, to: String): FlownRoute? {
        val k = from.take(1).uppercase()
        if (k.isEmpty()) return null
        val f = File(dir(ctx), "pairs-$k.json")
        val fresh = f.isFile && System.currentTimeMillis() - f.lastModified() < 86_400_000L
        if (!fresh && !download(GLOBAL + "pairs-$k.json.gz", f, gz = true)) return null
        val o = runCatching { JSONObject(f.readText()).optJSONObject("pairs")?.optJSONObject("${from.uppercase()}-${to.uppercase()}") }.getOrNull() ?: return null
        val p = o.getJSONArray("p")
        return FlownRoute(o.optString("c"), from.uppercase(), to.uppercase(), o.optLong("t0") * 1000,
            (0 until p.length()).map { j -> p.getJSONArray(j).let { Triple(it.getDouble(0), it.getDouble(1), it.getInt(2) * 100) } })
    }

    // ---------------- traffic for Relive ----------------

    data class Traffic(val hex: String, val callsign: String?, val type: String?, val reg: String?,
                       val pts: List<TrafficPoint>)
    data class TrafficPoint(val utcMs: Long, val lat: Double, val lon: Double, val altFt: Int?, val gsKt: Int, val trk: Int)

    private fun cellName(lat: Double, lon: Double): String {
        val la = floor(lat.coerceIn(-90.0, 89.999) / CELL).toInt() * CELL
        val lo = floor((((lon + 540) % 360) - 180) / CELL).toInt() * CELL
        return "${la}_$lo"
    }

    /** 20-degree cells within about 40 NM of the own track. */
    fun cellsFor(own: List<Triple<Long, Double, Double>>): Set<String> = buildSet {
        for ((_, lat, lon) in own) for (dl in doubleArrayOf(-0.7, 0.0, 0.7)) for (dn in doubleArrayOf(-0.9, 0.0, 0.9)) add(cellName(lat + dl, lon + dn))
    }

    private fun dayDir(ctx: Context, day: String) = File(dir(ctx), "traffic-$day").apply { mkdirs() }
    private fun cellFile(ctx: Context, day: String, cell: String) = File(dayDir(ctx, day), "$cell.bin")
    private fun indexFile(ctx: Context, day: String) = File(dayDir(ctx, day), "cells.json")

    /** UTC days ("YYYY-MM-DD") that a time span touches. */
    fun days(t0: Long, t1: Long): List<String> {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        return generateSequence(t0 - t0 % 86_400_000L) { it + 86_400_000L }.takeWhile { it <= t1 }.map { f.format(java.util.Date(it)) }.toList()
    }

    /**
     * Downloads one day's traffic for the cells given (a few MB each; busy regions more).
     * Returns false if adsb.lol has not been processed for that day yet.
     */
    fun fetchTraffic(ctx: Context, day: String, cells: Set<String>): Boolean {
        val idx = indexFile(ctx, day)
        if (!idx.isFile && !download(REPO + "adsb-$day/cells-$day.json", idx, gz = false)) return false
        val have = runCatching { JSONObject(idx.readText()).getJSONArray("cells").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }
            .getOrDefault(emptySet())
        for (c in cells.filter { it in have }) {
            val f = cellFile(ctx, day, c)
            if (!f.isFile) download(REPO + "adsb-$day/traffic-$day-$c.bin", f, gz = false)
        }
        return true
    }

    /**
     * Other aircraft that came within [radiusNm] of the own track at about the same time.
     * [own] = (utcMs, lat, lon) points of the recorded flight.
     */
    fun near(ctx: Context, own: List<Triple<Long, Double, Double>>, radiusNm: Double = 40.0, maxAircraft: Int = 150): List<Traffic> {
        if (own.size < 2) return emptyList()
        val t0 = own.first().first; val t1 = own.last().first
        val byMin = own.groupBy { it.first / 60_000 }.mapValues { it.value.first() }
        val cells = cellsFor(own)
        // An aircraft crossing a cell edge appears in each cell: collect its pieces by hex first.
        class Acc(val callsign: String?, val type: String?, val reg: String?) { val pts = ArrayList<TrafficPoint>(); var close = false }
        val acc = HashMap<String, Acc>()
        for (day in days(t0, t1)) {
            val dayMs = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(day)!!.time
            for (cell in cells) {
                val f = cellFile(ctx, day, cell).takeIf { it.isFile } ?: continue
                // A damaged cell file must not break the replay: drop it, the next fetch downloads it again.
                try { GZIPInputStream(f.inputStream(), 1 shl 16).bufferedReader().useLines { lines ->
                    for (l in lines) {
                        val o = runCatching { JSONObject(l) }.getOrNull() ?: continue
                        val p = o.optJSONArray("p") ?: continue
                        var a: Acc? = null
                        for (i in 0 until p.length()) {
                            val e = p.getJSONArray(i)
                            val t = dayMs + e.getLong(0) * 1000
                            if (t < t0 - 600_000 || t > t1 + 600_000) continue
                            if (a == null) a = acc.getOrPut(o.optString("h")) {
                                Acc(o.optString("c").ifBlank { null }, o.optString("t").ifBlank { null }, o.optString("r").ifBlank { null }) }
                            val lat = e.getInt(1) / 1e4; val lon = e.getInt(2) / 1e4
                            val alt = e.getInt(3).let { if (it < 0) null else it * 100 }
                            a.pts += TrafficPoint(t, lat, lon, alt, e.getInt(4), e.getInt(5))
                            if (!a.close) {
                                val me = byMin[t / 60_000] ?: byMin[t / 60_000 - 1] ?: byMin[t / 60_000 + 1]
                                if (me != null && distanceNm(me.second, me.third, lat, lon) < radiusNm) a.close = true
                            }
                        }
                    }
                } } catch (e: java.io.IOException) { f.delete() }
            }
        }
        return acc.filter { it.value.close && it.value.pts.size >= 2 }
            .map { (hex, a) -> Traffic(hex, a.callsign, a.type, a.reg, a.pts.sortedBy { it.utcMs }) }
            .sortedBy { tr -> tr.pts.minOf { pt -> byMin[pt.utcMs / 60_000]?.let { distanceNm(it.second, it.third, pt.lat, pt.lon) } ?: 999.0 } }
            .take(maxAircraft)
    }

    private fun dirName(d: Int) = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((d % 360) + 22) / 45) % 8]
}
