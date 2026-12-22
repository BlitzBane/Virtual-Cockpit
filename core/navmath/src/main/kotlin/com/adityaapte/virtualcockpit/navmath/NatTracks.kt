package com.adityaapte.virtualcockpit.navmath

import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * North Atlantic Organised Track System message (as published by the FAA NOTAM site), parsed into
 * tracks. Oceanic points are coordinates ("56/20" = 56N 020W, "5630/20" = 56°30'N 020W); entry and
 * exit fixes are names only (their coordinates are not in the message).
 */
object NatTracks {
    data class Point(val name: String?, val lat: Double?, val lon: Double?) { val hasPos get() = lat != null && lon != null }
    data class Track(val letter: String, val points: List<Point>, val eastLevels: List<Int>, val westLevels: List<Int>) {
        val coords get() = points.filter { it.hasPos }
        val direction get() = when { westLevels.isNotEmpty() && eastLevels.isEmpty() -> "WEST"; eastLevels.isNotEmpty() && westLevels.isEmpty() -> "EAST"; else -> "" }
        val route get() = points.joinToString(" ") { p ->
            p.name ?: run {
                val d = p.lat!!.toInt(); val m = Math.round((p.lat - d) * 60).toInt()
                (if (m == 0) "%02d".format(java.util.Locale.US, d) else "%02d%02d".format(java.util.Locale.US, d, m)) + "/%02d".format(java.util.Locale.US, Math.round(-p.lon!!).toInt())
            }
        }
    }
    data class Message(val tracks: List<Track>, val validFromUtcMs: Long?, val validToUtcMs: Long?, val tmi: String?)

    private val months = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
    private val COORD = Regex("""^(\d{2})(\d{2})?/(\d{2,3})$""")
    private val TRACK = Regex("""^([A-Z])\s+([A-Z0-9/ ]+?)\s*-?$""")
    private val VALID = Regex("""([A-Z]{3})\s+(\d{2})/(\d{2})(\d{2})Z\s+TO\s+([A-Z]{3})\s+(\d{2})/(\d{2})(\d{2})Z""")

    fun point(tok: String): Point {
        val m = COORD.matchEntire(tok) ?: return Point(tok, null, null)
        val lat = m.groupValues[1].toInt() + (m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0) / 60.0
        return Point(null, lat, -m.groupValues[3].toDouble())
    }

    private fun epoch(mon: String, day: String, hh: String, mm: String, nowMs: Long): Long? {
        val mi = months.indexOf(mon).takeIf { it >= 0 } ?: return null
        val now = LocalDateTime.ofEpochSecond(nowMs / 1000, 0, ZoneOffset.UTC)
        var y = now.year
        if (mi == 0 && now.monthValue == 12) y++ else if (mi == 11 && now.monthValue == 1) y--
        return runCatching { LocalDateTime.of(y, mi + 1, day.toInt(), hh.toInt(), mm.toInt()).toEpochSecond(ZoneOffset.UTC) * 1000 }.getOrNull()
    }

    fun parse(raw: String, nowMs: Long = System.currentTimeMillis()): Message {
        // Accepts the FAA NMS JSON (messages in "condition_message" with escaped line breaks) or HTML/plain text.
        val text = raw.replace("\\r\\n", "\n").replace("\\n", "\n").replace(Regex("<[^>]+>"), "\n").replace("&nbsp;", " ")
        val lines = text.lines().map { it.trim() }
        val tracks = LinkedHashMap<String, Track>()
        var from: Long? = null; var to: Long? = null; var tmi: String? = null
        var cur: String? = null
        for (l in lines) {
            if (from == null) VALID.find(l)?.let { v ->
                from = epoch(v.groupValues[1], v.groupValues[2], v.groupValues[3], v.groupValues[4], nowMs)
                to = epoch(v.groupValues[5], v.groupValues[6], v.groupValues[7], v.groupValues[8], nowMs)
            }
            if (tmi == null) Regex("""TMI\s*(?:IS|=)?\s*(\d{3}[A-Z]?)""").find(l)?.let { tmi = it.groupValues[1] }
            val t = TRACK.matchEntire(l)
            if (t != null) {
                val toks = t.groupValues[2].split(Regex("\\s+")).filter { it.isNotBlank() }
                val pts = toks.map { point(it) }
                if (pts.count { it.hasPos } >= 2 && toks.all { it.length in 2..9 }) {
                    cur = t.groupValues[1]
                    if (cur !in tracks) tracks[cur!!] = Track(cur!!, pts, emptyList(), emptyList())
                    continue
                }
            }
            val c = cur ?: continue
            fun levels(s: String) = s.split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }.filter { it in 200..450 }
            when {
                l.startsWith("EAST LVLS") -> tracks[c] = tracks[c]!!.copy(eastLevels = levels(l.removePrefix("EAST LVLS")))
                l.startsWith("WEST LVLS") -> tracks[c] = tracks[c]!!.copy(westLevels = levels(l.removePrefix("WEST LVLS")))
            }
        }
        return Message(tracks.values.toList(), from, to, tmi)
    }

    /** True when a flight between these two points would cross the North Atlantic. */
    fun crossesNat(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Boolean {
        fun na(la: Double, lo: Double) = la > 20 && lo < -45
        fun eu(la: Double, lo: Double) = la > 0 && lo > -20
        return (na(lat1, lon1) && eu(lat2, lon2)) || (na(lat2, lon2) && eu(lat1, lon1))
    }
}
