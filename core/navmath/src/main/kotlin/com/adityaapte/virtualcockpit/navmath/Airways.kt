package com.adityaapte.virtualcockpit.navmath

import java.util.PriorityQueue

/** A significant point (5-letter name code) or navaid on one or more ATS routes. */
data class RoutePoint(val ident: String, val lat: Double, val lon: Double, val airways: Set<String>)

/** One fix of a computed route; [airway] is the route flown TO this fix (null = direct). */
data class RouteFix(val ident: String, val lat: Double, val lon: Double, val airway: String?)

/**
 * Parser for AIP ENR 4.4 "Name-code designators for significant points" text (as extracted from
 * the AAI eAIP PDF): one point per row, NAME DDMMSSN DDDMMSSE then the ATS routes through it,
 * which may wrap onto the next line. Only parsed facts leave this function.
 */
object Enr44Parser {
    private val ROW = Regex("""^\s*([A-Z]{5})\s+(\d{6}(?:\.\d+)?\s?[NS])\s+(\d{7}(?:\.\d+)?\s?[EW])\s*(.*)$""")
    private val AWY = Regex("""\b([A-Z]{1,2}\d{1,4}[A-Z]?)\b""")
    private val CONT = Regex("""^\s*([A-Z]{1,2}\d{1,4}[A-Z]?)(\s*,\s*[A-Z]{1,2}\d{1,4}[A-Z]?)*\s*,?\s*$""")

    fun parse(text: String): List<RoutePoint> {
        val out = LinkedHashMap<String, RoutePoint>()
        var last: String? = null
        var lastOpen = false            // previous row's route list ended with a comma
        for (raw in text.lines()) {
            val line = raw.replace(' ', ' ')
            val m = ROW.find(line)
            if (m != null) {
                val lat = Ad2Parser.parseLat(m.groupValues[2].replace(" ", "")) ?: continue
                val lon = Ad2Parser.parseLon(m.groupValues[3].replace(" ", "")) ?: continue
                val rest = m.groupValues[4]
                val awys = AWY.findAll(rest).map { it.groupValues[1] }.toSet()
                out[m.groupValues[1]] = RoutePoint(m.groupValues[1], lat, lon, awys)
                last = m.groupValues[1]; lastOpen = rest.trimEnd().endsWith(",")
                continue
            }
            val l = last
            if (l != null && lastOpen && CONT.matches(line)) {
                val p = out.getValue(l)
                out[l] = p.copy(airways = p.airways + AWY.findAll(line).map { it.groupValues[1] })
                lastOpen = line.trimEnd().endsWith(",")
            } else lastOpen = false
        }
        return out.values.toList()
    }
}

/**
 * ATS route network rebuilt from point lists. ENR 4.4 says which routes pass each point but not
 * their order, so each route's points are ordered by cheapest insertion between its two most
 * distant points (airways are near-straight polylines). Optional navaids that sit on a segment
 * (within [onSegmentNm]) are inserted into it.
 */
class AirwayNetwork(points: List<RoutePoint>, navaids: List<RoutePoint> = emptyList(), private val onSegmentNm: Double = 3.0) {
    val points: Map<String, RoutePoint>
    /** airway -> ordered fix idents */
    val airways: Map<String, List<String>>
    private val adj = HashMap<String, MutableList<Pair<String, String>>>()   // ident -> (neighbour, airway)

    init {
        val pts = LinkedHashMap<String, RoutePoint>()
        points.forEach { pts[it.ident] = it }
        val byAwy = HashMap<String, MutableList<RoutePoint>>()
        points.forEach { p -> p.airways.forEach { a -> byAwy.getOrPut(a) { mutableListOf() }.add(p) } }
        val seqs = HashMap<String, List<String>>()
        for ((a, list) in byAwy) {
            if (list.size < 2) continue
            var seq = order(list)
            // Insert navaids lying on a segment of this route.
            for (n in navaids) {
                if (seq.any { it.ident == n.ident }) continue
                for (i in 0 until seq.size - 1) {
                    val s = seq[i]; val e = seq[i + 1]
                    val leg = distanceNm(s.lat, s.lon, e.lat, e.lon)
                    val along = alongTrackNm(n.lat, n.lon, s.lat, s.lon, e.lat, e.lon)
                    if (along <= 1.0 || along >= leg - 1.0) continue
                    if (kotlin.math.abs(crossTrackNm(n.lat, n.lon, s.lat, s.lon, e.lat, e.lon)) <= onSegmentNm) {
                        val np = pts[n.ident]?.let { it.copy(airways = it.airways + a) } ?: n.copy(airways = setOf(a))
                        pts[n.ident] = np
                        seq = seq.subList(0, i + 1) + np + seq.subList(i + 1, seq.size)
                        break
                    }
                }
            }
            seqs[a] = seq.map { it.ident }
            for (i in 0 until seq.size - 1) {
                adj.getOrPut(seq[i].ident) { mutableListOf() }.add(seq[i + 1].ident to a)
                adj.getOrPut(seq[i + 1].ident) { mutableListOf() }.add(seq[i].ident to a)
            }
        }
        this.points = pts
        this.airways = seqs
    }

    private fun order(list: List<RoutePoint>): List<RoutePoint> {
        if (list.size <= 2) return list
        var a = 0; var b = 1; var best = -1.0
        for (i in list.indices) for (j in i + 1 until list.size) {
            val d = distanceNm(list[i].lat, list[i].lon, list[j].lat, list[j].lon)
            if (d > best) { best = d; a = i; b = j }
        }
        val seq = mutableListOf(list[a], list[b])
        for ((k, p) in list.withIndex()) {
            if (k == a || k == b) continue
            var at = 1; var cost = Double.MAX_VALUE
            for (i in 0 until seq.size - 1) {
                val s = seq[i]; val e = seq[i + 1]
                val c = distanceNm(s.lat, s.lon, p.lat, p.lon) + distanceNm(p.lat, p.lon, e.lat, e.lon) - distanceNm(s.lat, s.lon, e.lat, e.lon)
                if (c < cost) { cost = c; at = i + 1 }
            }
            seq.add(at, p)
        }
        return seq
    }

    /**
     * Shortest airway route between two airports: direct to an airway point within [joinNm] of the
     * departure, along airways (a small penalty per airway change), direct from a point within
     * [joinNm] of the destination. Returns the fixes between the airports, or null if none is
     * found or it is implausible (longer than [maxDetour] times the direct distance).
     */
    fun route(
        fromLat: Double, fromLon: Double, toLat: Double, toLon: Double,
        joinNm: Double = 90.0, changePenaltyNm: Double = 15.0, maxDetour: Double = 1.35
    ): List<RouteFix>? {
        val direct = distanceNm(fromLat, fromLon, toLat, toLon)
        if (direct < 60.0) return null
        // State = (point, airway arrived on). Dijkstra over states so airway changes can be penalised.
        data class St(val id: String, val awy: String?)
        val dist = HashMap<St, Double>()
        val prev = HashMap<St, St?>()
        val pq = PriorityQueue<Pair<Double, St>>(compareBy { it.first })
        for (p in points.values) {
            if (adj[p.ident].isNullOrEmpty()) continue
            val d = distanceNm(fromLat, fromLon, p.lat, p.lon)
            if (d > joinNm) continue
            // Joining points that are behind the departure (away from the destination) cost double.
            val behind = distanceNm(p.lat, p.lon, toLat, toLon) > direct
            val s = St(p.ident, null)
            val c = if (behind) d * 2 else d
            if (c < (dist[s] ?: Double.MAX_VALUE)) { dist[s] = c; prev[s] = null; pq.add(c to s) }
        }
        var bestEnd: St? = null; var bestCost = Double.MAX_VALUE
        while (pq.isNotEmpty()) {
            val (c, s) = pq.poll()
            if (c > (dist[s] ?: Double.MAX_VALUE)) continue
            if (c >= bestCost) break
            val p = points.getValue(s.id)
            val toDest = distanceNm(p.lat, p.lon, toLat, toLon)
            if (s.awy != null && toDest <= joinNm) {
                val total = c + toDest
                if (total < bestCost) { bestCost = total; bestEnd = s }
            }
            for ((n, a) in adj[s.id].orEmpty()) {
                val q = points.getValue(n)
                val step = distanceNm(p.lat, p.lon, q.lat, q.lon) + if (s.awy != null && s.awy != a) changePenaltyNm else 0.0
                val ns = St(n, a)
                val nc = c + step
                if (nc < (dist[ns] ?: Double.MAX_VALUE)) { dist[ns] = nc; prev[ns] = s; pq.add(nc to ns) }
            }
        }
        val end = bestEnd ?: return null
        val chain = generateSequence(end) { prev[it] }.toList().reversed()
        val fixes = chain.map { s -> points.getValue(s.id).let { RouteFix(it.ident, it.lat, it.lon, s.awy) } }
        var len = distanceNm(fromLat, fromLon, fixes.first().lat, fixes.first().lon) +
            distanceNm(fixes.last().lat, fixes.last().lon, toLat, toLon)
        for (i in 0 until fixes.size - 1) len += distanceNm(fixes[i].lat, fixes[i].lon, fixes[i + 1].lat, fixes[i + 1].lon)
        if (len > direct * maxDetour) return null
        return fixes
    }

    companion object {
        /** ICAO-style route string: "DCT ABCDE W15 FGHIJ DCT". */
        fun routeString(fixes: List<RouteFix>): String = buildString {
            append("DCT")
            var i = 0
            while (i < fixes.size) {
                val f = fixes[i]
                if (i > 0 && f.airway != null) {
                    // Collapse consecutive fixes on the same airway to its exit fix.
                    var j = i
                    while (j + 1 < fixes.size && fixes[j + 1].airway == f.airway) j++
                    append(' ').append(f.airway).append(' ').append(fixes[j].ident)
                    i = j + 1
                    continue
                }
                append(' ').append(f.ident)
                i++
            }
            append(" DCT")
        }
    }
}

/** Leg sequencing for a multi-fix route (points = departure, fixes..., destination). */
object RouteLegs {
    /** Next leg once the current leg's TO fix is within [captureNm] or has been passed abeam. */
    fun advance(points: List<Pair<Double, Double>>, leg: Int, lat: Double, lon: Double, captureNm: Double = 2.0): Int {
        var l = leg.coerceIn(0, (points.size - 2).coerceAtLeast(0))
        while (l < points.size - 2) {
            val (fa, fo) = points[l]; val (ta, to) = points[l + 1]
            val legLen = distanceNm(fa, fo, ta, to)
            val passed = alongTrackNm(lat, lon, fa, fo, ta, to) >= legLen
            if (distanceNm(lat, lon, ta, to) <= captureNm || passed) l++ else break
        }
        return l
    }

    /** Leg nearest to a position (for activation mid-route): smallest distance to the segment. */
    fun nearest(points: List<Pair<Double, Double>>, lat: Double, lon: Double): Pair<Int, Double> {
        var best = 0; var bestD = Double.MAX_VALUE
        for (i in 0 until points.size - 1) {
            val (fa, fo) = points[i]; val (ta, to) = points[i + 1]
            val len = distanceNm(fa, fo, ta, to)
            val at = alongTrackNm(lat, lon, fa, fo, ta, to)
            val d = when {
                at < 0 -> distanceNm(lat, lon, fa, fo)
                at > len -> distanceNm(lat, lon, ta, to)
                else -> kotlin.math.abs(crossTrackNm(lat, lon, fa, fo, ta, to))
            }
            if (d < bestD - 0.01) { bestD = d; best = i }
        }
        return best to bestD
    }
}
