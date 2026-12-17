package com.adityaapte.virtualcockpit

import android.content.Context
import com.adityaapte.virtualcockpit.navmath.SatPasses
import com.adityaapte.virtualcockpit.navmath.Sgp4
import com.adityaapte.virtualcockpit.navmath.Sky
import com.adityaapte.virtualcockpit.navmath.Tle
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Window Planetarium data: the bundled bright-star list (108 named stars, PyEphem / Hipparcos) and
 * satellite orbits (two-line elements) from CelesTrak, free and keyless, saved with the Flight Pack so
 * passes work in airplane mode. Orbits drift: ISS pass times are good to about a minute for 2-3 days.
 */
object SkyStore {
    @Volatile private var stars: List<Sky.Star>? = null

    fun stars(ctx: Context): List<Sky.Star> = stars ?: synchronized(this) {
        stars ?: runCatching {
            ctx.assets.open("data/bright_stars.csv").bufferedReader().useLines { Sky.parseStars(it) }
        }.getOrDefault(emptyList()).also { stars = it }
    }

    // ---------------- orbits ----------------

    /** CelesTrak groups: the crewed stations, the ~150 brightest satellites, and Starlink (trains only are kept). */
    private val GROUPS = listOf("stations", "visual", "starlink")
    private const val BASE = "https://celestrak.org/NORAD/elements/gp.php?FORMAT=tle&GROUP="
    /** Older than this, the Flight Pack fetches the orbits again. */
    const val FRESH_MS = 24 * 3_600_000L
    /** Older than this, pass times are shown as rough. */
    const val STALE_MS = 3 * 24 * 3_600_000L

    private fun dir(ctx: Context) = File(ctx.filesDir, "orbits").apply { mkdirs() }
    private fun file(ctx: Context, g: String) = File(dir(ctx), "$g.tle")

    /** Time the orbits were saved (ms), or null when there are none. */
    fun savedAt(ctx: Context): Long? = file(ctx, "stations").takeIf { it.isFile }?.lastModified()
    fun fresh(ctx: Context): Boolean = savedAt(ctx)?.let { System.currentTimeMillis() - it < FRESH_MS } == true

    /** Downloads all groups (call off the main thread). Returns a summary line for the Flight Pack row. */
    fun fetch(ctx: Context): String {
        var n = 0
        for (g in GROUPS) {
            val c = (URL(BASE + g).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 60_000; setRequestProperty("User-Agent", "VirtualCockpit/2")
            }
            val body = try { if (c.responseCode != 200) null else c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
            if (body == null) { if (g == "stations") error("CelesTrak did not answer"); continue }
            val sets = Tle.parseAll(body)
            if (sets.isEmpty()) { if (g == "stations") error("CelesTrak sent no orbits"); continue }
            // Starlink: keep only sets still low in their orbit raising (bright trains), so thousands of faint
            // operational satellites do not flood the list and the phone.
            val keep = if (g == "starlink") trainsOnly(body) else body
            File(dir(ctx), "$g.tmp").apply { writeText(keep) }.renameTo(file(ctx, g))
            n += Tle.parseAll(keep).size
            cache = null
        }
        return "$n satellites (ISS, Tiangong, brightest, Starlink trains) · CelesTrak"
    }

    /** Keeps the three-line sets whose satellite is still low after launch (a bright train). */
    private fun trainsOnly(body: String): String {
        val lines = body.lines().map { it.trimEnd() }
        val out = StringBuilder()
        var i = 0
        while (i + 2 < lines.size) {
            if (lines[i + 1].startsWith("1 ") && lines[i + 2].startsWith("2 ")) {
                val t = runCatching { Tle.parse(lines[i].trim(), lines[i + 1], lines[i + 2]) }.getOrNull()
                if (t != null && SatPasses.starlinkTrain(t)) out.append(lines[i]).append('\n').append(lines[i + 1]).append('\n').append(lines[i + 2]).append('\n')
                i += 3
            } else i++
        }
        return out.toString()
    }

    @Volatile private var cache: Pair<Long, List<Sgp4>>? = null

    /** Saved satellites ready to propagate, deduplicated (the ISS is in two groups). */
    fun satellites(ctx: Context): List<Sgp4> {
        val at = savedAt(ctx) ?: return emptyList()
        cache?.let { if (it.first == at) return it.second }
        val sets = GROUPS.flatMap { g -> runCatching { Tle.parseAll(file(ctx, g).readText()) }.getOrDefault(emptyList()) }
            .distinctBy { it.noradId }
        return sets.map { Sgp4(it) }.filter { it.ok }.also { cache = at to it }
    }

    /** "orbits 5 h old", for the pass list. */
    fun ageText(ctx: Context): String? = savedAt(ctx)?.let { ms ->
        val h = (System.currentTimeMillis() - ms) / 3_600_000
        "orbits " + when { h < 1 -> "under 1 h old"; h < 48 -> "$h h old"; else -> "${h / 24} days old" }
    }

    // ---------------- what is up now ----------------

    /** The sky for the 3D view and the Around list. */
    class Scene(
        val bodies: List<Sky.Body>,
        /** 0 day .. 1 night at the observer. */
        val night: Double,
        val sunAltDeg: Double,
        /** Satellites above the horizon right now (the ISS always; others only sunlit in a dark sky). */
        val satNow: List<SatNow>,
        val passes: List<SatPasses.Pass>,
        val atMs: Long,
    )

    class SatNow(val name: String, val altDeg: Double, val azDeg: Double, val sunlit: Boolean)

    /** Bright satellites: the ISS and the Chinese station always; everything else only when sunlit in a dark sky. */
    private fun interesting(name: String) = name.contains("ISS", true) || name.contains("ZARYA", true) ||
        name.contains("TIANHE", true) || name.contains("CSS", true)

    /**
     * Sky for an observer at [lat]/[lon], [hM] metres up, moving along [trackDeg] at [gsMps] (passes are
     * dead-reckoned along the track for the next [aheadMin] minutes). Call off the main thread.
     */
    fun scene(ctx: Context, nowMs: Long, lat: Double, lon: Double, hM: Double, trackDeg: Double?, gsMps: Double?,
              withSats: Boolean, withPasses: Boolean, aheadMin: Int = 180): Scene {
        val dip = Sky.horizonDipDeg(hM.coerceAtLeast(0.0))
        val sunAlt = Sky.toHorizontal(Sky.sun(nowMs), lat, lon, nowMs).altDeg
        val bodies = Sky.bodies(nowMs, lat, lon, stars(ctx), maxMag = 3.5, minAltDeg = -dip - 0.5)
        val sats = if (withSats || withPasses) satellites(ctx) else emptyList()
        val now = ArrayList<SatNow>()
        val passes = ArrayList<SatPasses.Pass>()
        if (sats.isNotEmpty()) {
            val obs = if (trackDeg != null && (gsMps ?: 0.0) > 30) SatPasses.deadReckoned(lat, lon, hM, trackDeg, gsMps!!, nowMs)
            else SatPasses.Observer { Triple(lat, lon, hM) }
            for (s in sats) {
                SatPasses.look(s, lat, lon, hM, nowMs)?.let { l ->
                    if (l.elDeg > -dip && (l.sunlit && sunAlt < -4 || interesting(s.tle.name))) now += SatNow(s.tle.name, l.elDeg, l.azDeg, l.sunlit)
                }
            }
            // Pass search is the costly part (30 s steps over 3 h): stations and visible ones only.
            if (withPasses) for (s in sats) {
                val ps = SatPasses.find(s, obs, nowMs - 10 * 60_000, nowMs + aheadMin * 60_000L, minElDeg = -dip, darkSunDeg = -4.0, stepMs = 30_000)
                passes += ps.filter { it.endMs > nowMs && (it.visible || interesting(it.name)) }
            }
            passes.sortBy { it.startMs }
            if (!withSats) now.clear()
        }
        return Scene(bodies, Sky.nightFactor(sunAlt), sunAlt, now, passes, nowMs)
    }
}
