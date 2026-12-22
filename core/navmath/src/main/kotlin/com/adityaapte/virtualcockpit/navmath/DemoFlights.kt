package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The three demos (Aditya, 16 Dec): taxi and take-off, a scenic low-level flight over the airport, and
 * landing with taxi to the gate. Built from the airport's OpenStreetMap layout so the aircraft follows the
 * real taxiways. Everything is precomputed into a [DemoTrajectory]; the phone only plays it back.
 *
 * Geometry works in a local flat frame (metres east/north of the airport reference), which is exact enough
 * within the 10 km an airport demo covers.
 */
data class DemoLayout(
    val refLat: Double, val refLon: Double,
    /** Runway centrelines, each from one end to the other. */
    val runways: List<List<Pair<Double, Double>>>,
    /** Taxiway and taxilane centrelines (shared OSM nodes have identical coordinates). */
    val taxiways: List<List<Pair<Double, Double>>>,
    /** Gates and parking positions. */
    val gates: List<Pair<Double, Double>>,
    val holds: List<Pair<Double, Double>> = emptyList(),
    /** Scenic flight: a landmark (lat, lon) to fly past after the circuit. */
    val via: Pair<Double, Double>? = null,
)

/** Wind for the demos: [fromDeg] true, [kt]. Gives a crab angle in the air and drift on the FPM. */
data class DemoWind(val fromDeg: Double, val kt: Double)

data class DemoSample(
    val t: Double, val lat: Double, val lon: Double, val altM: Double, val gsMps: Double,
    val trackDeg: Double, val headingDeg: Double, val vsFpm: Double, val bankDeg: Double, val pitchDeg: Double,
    val onGround: Boolean, val glide: Boolean,
)

class DemoTrajectory(val name: String, val samples: List<DemoSample>, val notes: String) {
    val durationS: Double get() = samples.last().t
    /** State at [t] seconds, linearly interpolated (angles the short way round). */
    fun at(t: Double): DemoSample {
        if (t <= 0) return samples.first()
        if (t >= durationS) return samples.last()
        var lo = 0; var hi = samples.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (samples[m].t <= t) lo = m else hi = m }
        val a = samples[lo]; val b = samples[hi]
        val f = if (b.t > a.t) (t - a.t) / (b.t - a.t) else 0.0
        fun l(x: Double, y: Double) = x + (y - x) * f
        fun ang(x: Double, y: Double) = (x + DemoFlights.wrap180(y - x) * f + 360.0) % 360.0
        return DemoSample(t, l(a.lat, b.lat), l(a.lon, b.lon), l(a.altM, b.altM), l(a.gsMps, b.gsMps),
            ang(a.trackDeg, b.trackDeg), ang(a.headingDeg, b.headingDeg), l(a.vsFpm, b.vsFpm), l(a.bankDeg, b.bankDeg),
            l(a.pitchDeg, b.pitchDeg), if (f < 0.5) a.onGround else b.onGround, a.glide && b.glide)
    }
}

object DemoFlights {
    const val KT = 0.514444
    private const val G = 9.80665
    const val TAXI_KT = 20.0
    const val TAXI_TURN_LAT_MPS2 = 1.0 // a 30 m radius turn is taken at about 10 kt
    const val VR_KT = 150.0
    const val APPROACH_KT = 140.0

    fun wrap180(d: Double) = ((d + 540.0) % 360.0) - 180.0

    // ── local frame ──
    class Frame(val lat0: Double, val lon0: Double) {
        private val kx = 111_320.0 * cos(Math.toRadians(lat0))
        fun xy(p: Pair<Double, Double>) = V((p.second - lon0) * kx, (p.first - lat0) * 111_320.0)
        fun ll(v: V) = (lat0 + v.y / 111_320.0) to (lon0 + v.x / kx)
    }
    data class V(val x: Double, val y: Double) {
        operator fun plus(o: V) = V(x + o.x, y + o.y)
        operator fun minus(o: V) = V(x - o.x, y - o.y)
        operator fun times(k: Double) = V(x * k, y * k)
        fun len() = hypot(x, y)
        /** True bearing of this vector (deg). */
        fun brg() = (Math.toDegrees(atan2(x, y)) + 360.0) % 360.0
    }
    fun unit(brg: Double) = V(sin(Math.toRadians(brg)), cos(Math.toRadians(brg)))

    // ── taxi graph ──
    /** Taxiway graph: nodes are OSM points (merged when within 0.5 m), edges the segments between them. */
    class TaxiGraph(lines: List<List<V>>) {
        val nodes = ArrayList<V>()
        val adj = ArrayList<MutableList<Pair<Int, Double>>>()
        private val index = HashMap<Long, Int>()
        private fun key(v: V) = (Math.round(v.x * 2) shl 32) xor (Math.round(v.y * 2) and 0xffffffffL)
        fun node(v: V): Int = index.getOrPut(key(v)) { nodes.add(v); adj.add(mutableListOf()); nodes.size - 1 }
        init {
            for (l in lines) for (i in 1 until l.size) {
                val a = node(l[i - 1]); val b = node(l[i]); if (a == b) continue
                val d = (l[i] - l[i - 1]).len()
                adj[a] += b to d; adj[b] += a to d
            }
        }
        fun nearest(p: V): Int = nodes.indices.minByOrNull { (nodes[it] - p).len() } ?: -1
        /** Dijkstra from [src]: distances and predecessors for every node. */
        fun dijkstra(src: Int): Pair<DoubleArray, IntArray> {
            val dist = DoubleArray(nodes.size) { Double.MAX_VALUE }; val prev = IntArray(nodes.size) { -1 }
            val pq = java.util.PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
            dist[src] = 0.0; pq += 0.0 to src
            while (pq.isNotEmpty()) {
                val (d, u) = pq.poll()
                if (d > dist[u]) continue
                for ((v, w) in adj[u]) if (d + w < dist[v]) { dist[v] = d + w; prev[v] = u; pq += dist[v] to v }
            }
            return dist to prev
        }
        fun path(prev: IntArray, src: Int, dst: Int): List<V>? {
            val out = ArrayList<V>(); var c = dst
            while (c != -1) { out += nodes[c]; if (c == src) break; c = prev[c] }
            if (c != src) return null
            return out.reversed()
        }
    }

    // ── path with a speed and height profile ──
    /** Height above the field (m) over which the drawn-ground offset fades out after lift-off. */
    const val GROUND_BLEND_M = 300.0

    /**
     * Height (m) to fly at after lift-off. On the ground the demo sits on the drawn terrain, [groundOffsetM] above
     * the field elevation the path was built with; switching straight to the path's own height stepped the
     * altitude about 70 ft at lift-off. The offset fades to nothing by [GROUND_BLEND_M] above the field.
     */
    fun airborneAltM(altM: Double, fieldM: Double, groundOffsetM: Double): Double =
        altM + groundOffsetM * (1.0 - ((altM - fieldM) / GROUND_BLEND_M).coerceIn(0.0, 1.0))

    /** A stretch of the demo path. [altM] null = on the ground (field elevation). */
    class Leg(val pts: List<V>, val vMaxMps: Double, val altStartM: Double?, val altEndM: Double?,
              val accel: Double, val decel: Double, val stopAtEndS: Double = -1.0, val glide: Boolean = false,
              val pitchDeg: Double = 0.0, val curveLimit: Boolean = true)

    private class Pt(val p: V, val vMax: Double, val alt: Double?, val accel: Double, val decel: Double,
                     var dwell: Double, val glide: Boolean, val pitch: Double)

    /**
     * Rounds every corner with a circular arc of radius [r] (smaller where the legs are short), as an aircraft
     * follows a taxiway curve. OSM taxi lines have sharp corners at their nodes.
     */
    fun smooth(pts: List<V>, r: Double = 45.0): List<V> {
        if (pts.size < 3) return pts
        val o = ArrayList<V>(); o += pts.first()
        var prevCut = 0.0
        for (i in 1 until pts.size - 1) {
            val a = pts[i - 1]; val p = pts[i]; val c = pts[i + 1]
            val l1 = (p - a).len(); val l2 = (c - p).len()
            if (l1 < 1e-6 || l2 < 1e-6) continue
            val h1 = (p - a).brg(); val h2 = (c - p).brg()
            val turn = wrap180(h2 - h1)
            if (abs(turn) < 2) { o += p; prevCut = 0.0; continue }
            val half = Math.toRadians(abs(turn) / 2)
            // Tangent length, at most 45 % of each leg (less what the previous corner already used).
            val maxT = min((l1 - prevCut) * 0.9, l2 * 0.45).coerceAtLeast(0.0)
            val tl = min(r * tan(half), maxT)
            val rr = tl / tan(half)
            val t1 = p - unit(h1) * tl
            val side = if (turn > 0) 90.0 else -90.0
            val centre = t1 + unit(h1 + side) * rr
            val startB = (t1 - centre).brg()
            o += arc(centre, rr, startB, turn, 3.0)
            prevCut = tl
        }
        o += pts.last()
        return o
    }

    fun resample(pts: List<V>, step: Double): List<V> {
        val o = ArrayList<V>(); if (pts.isEmpty()) return o
        o += pts.first(); var carry = 0.0
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]; val d = (b - a).len(); if (d < 1e-6) continue
            var s = step - carry
            while (s <= d) { o += a + (b - a) * (s / d); s += step }
            carry = d - (s - step)
        }
        if ((o.last() - pts.last()).len() > 0.01) o += pts.last()
        return o
    }

    fun arc(center: V, r: Double, startBrgFromCenter: Double, sweepDeg: Double, stepDeg: Double = 1.0): List<V> {
        val n = max(2, (abs(sweepDeg) / stepDeg).toInt())
        return (0..n).map { k -> center + unit(startBrgFromCenter + sweepDeg * k / n) * r }
    }

    /** Plays the legs through a forward/backward speed pass and samples the result every [dt] s. */
    fun build(name: String, frame: Frame, fieldM: Double, legs: List<Leg>, v0: Double, vEnd: Double?,
              wind: DemoWind?, notes: String, dt: Double = 0.1): DemoTrajectory {
        val pts = ArrayList<Pt>()
        for (leg in legs) {
            val step = if (leg.altStartM == null) 2.0 else 10.0
            val rs = resample(leg.pts, step)
            val total = rs.zipWithNext { a, b -> (b - a).len() }.sum().coerceAtLeast(1e-6)
            var s = 0.0
            for ((i, p) in rs.withIndex()) {
                if (i > 0) s += (p - rs[i - 1]).len()
                if (pts.isNotEmpty() && i == 0 && (pts.last().p - p).len() < 0.5) continue
                val alt = if (leg.altStartM == null || leg.altEndM == null) null else leg.altStartM + (leg.altEndM - leg.altStartM) * (s / total)
                pts += Pt(p, leg.vMaxMps, alt, leg.accel, leg.decel, 0.0, leg.glide, leg.pitchDeg)
            }
            if (leg.stopAtEndS >= 0) pts.last().dwell = leg.stopAtEndS
        }
        val n = pts.size
        val sd = DoubleArray(n); for (i in 1 until n) sd[i] = sd[i - 1] + (pts[i].p - pts[i - 1].p).len()
        // Curvature limit on the ground (lateral acceleration), from the heading change over +-12 m.
        val vmax = DoubleArray(n) { pts[it].vMax }
        for (i in 0 until n) {
            if (pts[i].alt != null) continue
            var a = i; while (a > 0 && sd[i] - sd[a] < 12) a--
            var b = i; while (b < n - 1 && sd[b] - sd[i] < 12) b++
            if (a == i || b == i) continue
            val h1 = (pts[i].p - pts[a].p).brg(); val h2 = (pts[b].p - pts[i].p).brg()
            val dth = abs(Math.toRadians(wrap180(h2 - h1)))
            if (dth > 1e-3) { val r = (sd[b] - sd[a]) / 2 / dth; // chord-to-chord angle = half-window / radius
                vmax[i] = min(vmax[i], sqrt(TAXI_TURN_LAT_MPS2 * r).coerceAtLeast(2.5)) }
        }
        val v = DoubleArray(n)
        v[0] = min(v0, vmax[0])
        for (i in 1 until n) {
            val ds = sd[i] - sd[i - 1]
            v[i] = if (pts[i - 1].dwell > 0) sqrt(2 * pts[i - 1].accel * ds) else sqrt(v[i - 1] * v[i - 1] + 2 * pts[i - 1].accel * ds)
            v[i] = min(v[i], vmax[i])
            if (pts[i].dwell > 0) v[i] = 0.0
        }
        v[n - 1] = min(v[n - 1], vEnd ?: 0.0)
        for (i in n - 2 downTo 0) {
            val ds = sd[i + 1] - sd[i]
            v[i] = min(v[i], sqrt(v[i + 1] * v[i + 1] + 2 * pts[i].decel * ds))
        }
        // Time at each point (+ dwell).
        val tArr = DoubleArray(n)
        val tLeave = DoubleArray(n)
        for (i in 0 until n) {
            if (i > 0) {
                val ds = sd[i] - sd[i - 1]
                val vm = (v[i] + v[i - 1]) / 2
                tArr[i] = tLeave[i - 1] + if (ds < 1e-6) 0.0 else ds / max(vm, 0.3)
            }
            tLeave[i] = tArr[i] + pts[i].dwell + if (i == 0 && v0 <= 0.0) 6.0 else 0.0 // 6 s parked at a gate start
        }
        // Sample.
        val out = ArrayList<DemoSample>()
        var k = 0; var t = 0.0
        val stopsAtEnd = (vEnd ?: 0.0) <= 0.0
        val end = tLeave[n - 1] + if (stopsAtEnd) 4.0 else 0.0
        var prevTrack = (pts[min(1, n - 1)].p - pts[0].p).brg()
        while (t <= end) {
            while (k < n - 1 && tArr[k + 1] <= t) k++
            val pos: V; val speed: Double; val alt: Double; val seg: Int
            if (t <= tLeave[k] || k == n - 1) {
                pos = pts[k].p; alt = pts[k].alt ?: fieldM; seg = max(0, min(k, n - 2))
                val parked = pts[k].dwell > 0 || (k == 0 && v0 <= 0.0) || (k == n - 1 && stopsAtEnd)
                speed = if (parked) 0.0 else v[k]
            }
            else {
                val f = ((t - tLeave[k]) / (tArr[k + 1] - tLeave[k]).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
                pos = pts[k].p + (pts[k + 1].p - pts[k].p) * f
                speed = v[k] + (v[k + 1] - v[k]) * f
                val a0 = pts[k].alt ?: fieldM; val a1 = pts[k + 1].alt ?: fieldM
                alt = a0 + (a1 - a0) * f; seg = k
            }
            val nxt = min(seg + 1, n - 1)
            val track = if ((pts[nxt].p - pts[seg].p).len() > 0.05) (pts[nxt].p - pts[seg].p).brg() else prevTrack
            val onGround = pts[seg].alt == null && pts[nxt].alt == null
            prevTrack = track
            // Crab into the wind in the air; on the ground the nose follows the taxi line.
            val hdg = if (onGround || wind == null || speed < 30) track else {
                val cross = wind.kt * KT * sin(Math.toRadians(wind.fromDeg - track))
                (track + Math.toDegrees(asin((cross / speed).coerceIn(-0.5, 0.5))) + 360.0) % 360.0
            }
            val (la, lo) = frame.ll(pos)
            out += DemoSample(t, la, lo, alt, speed, track, hdg, 0.0, 0.0, pts[seg].pitch, onGround, pts[seg].glide)
            t += dt
        }
        // Vertical speed from the heights (1 s window) and pitch = flight path angle + the leg's attitude.
        val w = (1.0 / dt).toInt().coerceAtLeast(1)
        var pitchS = out.first().pitchDeg
        var bankS = 0.0
        val res = out.mapIndexed { i, s ->
            val a = out[max(0, i - w)]; val b = out[min(out.size - 1, i + w)]
            val vs = if (b.t > a.t) (b.altM - a.altM) / (b.t - a.t) else 0.0
            val fpa = if (s.gsMps > 20) Math.toDegrees(atan2(vs, s.gsMps)) else 0.0
            // Rotation and flare take a couple of seconds, not one frame.
            pitchS += ((if (s.onGround) s.pitchDeg else fpa + s.pitchDeg) - pitchS) * min(1.0, dt / 1.2)
            // Bank of a coordinated turn from the turn rate over +-1 s, rolled in over about 1.5 s.
            val rate = if (b.t > a.t) wrap180(b.trackDeg - a.trackDeg) / (b.t - a.t) else 0.0
            val bankRaw = if (s.onGround) 0.0 else Math.toDegrees(atan(s.gsMps * Math.toRadians(rate) / G)).coerceIn(-35.0, 35.0)
            bankS += (bankRaw - bankS) * min(1.0, dt / 1.5)
            s.copy(vsFpm = vs / 0.00508, pitchDeg = pitchS, bankDeg = bankS)
        }
        return DemoTrajectory(name, res, notes)
    }

    // ── airport picks ──
    class Airport(layout: DemoLayout) {
        val frame = Frame(layout.refLat, layout.refLon)
        val runways = layout.runways.filter { it.size >= 2 }.map { r -> r.map { frame.xy(it) } }
        val taxi = layout.taxiways.filter { it.size >= 2 }.map { l -> l.map { frame.xy(it) } }
        val gates = layout.gates.map { frame.xy(it) }
        val graph = TaxiGraph(taxi)
        /** Longest runway, as its two ends. */
        val rwy: Pair<V, V>? = runways.maxByOrNull { (it.last() - it.first()).len() }?.let { it.first() to it.last() }
        /** Graph nodes on (within 25 m of) the runway centreline, with their distance from end A. */
        fun junctions(a: V, b: V): List<Pair<Int, Double>> {
            val u = (b - a) * (1.0 / (b - a).len()); val len = (b - a).len()
            return graph.nodes.indices.mapNotNull { i ->
                val d = graph.nodes[i] - a; val along = d.x * u.x + d.y * u.y
                val off = abs(d.x * u.y - d.y * u.x)
                if (along in 0.0..len && off < 25 && graph.adj[i].isNotEmpty()) i to along else null
            }
        }
        /** Off-runway route from [from] to the gate whose route is closest to [wantM] long (1 km+ preferred). */
        fun routeToGate(from: Int, wantM: Double, runwayA: V, runwayB: V): List<V>? {
            if (gates.isEmpty()) return null
            // Stay off the runway: block its other junctions, but not the ones beside [from] (an exit often has two
            // nodes within 25 m of the centreline; blocking them cut the route off, smoke 270 at VOMM).
            val js = junctions(runwayA, runwayB)
            val alongFrom = js.firstOrNull { it.first == from }?.second
            val blocked = js.filter { alongFrom == null || abs(it.second - alongFrom) > 150 }.map { it.first }.toSet() - from
            val (dist, prev) = dijkstraAvoiding(from, blocked)
            val best = gates.mapNotNull { g -> val n = graph.nearest(g); if (n < 0 || dist[n] == Double.MAX_VALUE) null else Triple(g, n, dist[n] + (g - graph.nodes[n]).len()) }
                .filter { (g, n, _) -> (g - graph.nodes[n]).len() < 120 }
                .minByOrNull { abs(it.third - wantM) } ?: return null
            val p = graph.path(prev, from, best.second) ?: return null
            return p + best.first
        }
        private fun dijkstraAvoiding(src: Int, blocked: Set<Int>): Pair<DoubleArray, IntArray> {
            val dist = DoubleArray(graph.nodes.size) { Double.MAX_VALUE }; val prev = IntArray(graph.nodes.size) { -1 }
            val pq = java.util.PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
            dist[src] = 0.0; pq += 0.0 to src
            while (pq.isNotEmpty()) {
                val (d, u) = pq.poll(); if (d > dist[u]) continue
                for ((v, w) in graph.adj[u]) if (v !in blocked && d + w < dist[v]) { dist[v] = d + w; prev[v] = u; pq += dist[v] to v }
            }
            return dist to prev
        }
    }

    private fun approachEntry(ap: Airport, a: V, b: V): Pair<Int, Double>? {
        // Junction nearest end A that still leaves at least 2,000 m of runway (intersection take-off).
        val len = (b - a).len()
        return ap.junctions(a, b).filter { len - it.second >= min(2000.0, len * 0.8) }.minByOrNull { it.second }
    }

    /** Point [back] metres before the end of [path] (hold short of the runway). */
    private fun cutBack(path: List<V>, back: Double): List<V> {
        var rem = back; val p = path.toMutableList()
        while (p.size >= 2) {
            val d = (p[p.size - 1] - p[p.size - 2]).len()
            if (d > rem) { p[p.size - 1] = p[p.size - 1] + (p[p.size - 2] - p[p.size - 1]) * (rem / d); return p }
            rem -= d; p.removeAt(p.size - 1)
        }
        return p
    }

    /** Demo 1: gate, taxi to the hold short, line up, take-off and climb to 3,000 ft above the field. */
    fun departure(layout: DemoLayout, fieldM: Double, wind: DemoWind?): DemoTrajectory? {
        val ap = Airport(layout); val (a, b) = ap.rwy ?: return null
        val hdg = (b - a).brg()
        val entry = approachEntry(ap, a, b) ?: return null
        val j = ap.graph.nodes[entry.first]
        val toGate = ap.routeToGate(entry.first, 1400.0, a, b) ?: return null
        val taxiPath = toGate.reversed() // gate -> runway entry
        val hold = cutBack(taxiPath, 70.0)
        val lineUpEnd = j + unit(hdg) * 60.0
        val lineUp = smooth(listOf(hold.last(), j, lineUpEnd), 30.0)
        val rollStart = lineUpEnd
        val vr = VR_KT * KT
        val accel = 2.0
        val rollM = vr * vr / (2 * accel)
        val lift = rollStart + unit(hdg) * rollM
        val climbM = 900.0 / 0.13 // to 3,000 ft above the field at about 2,400 fpm
        val top = lift + unit(hdg) * climbM
        val legs = listOf(
            Leg(smooth(hold), TAXI_KT * KT, null, null, accel = 0.6, decel = 0.9, stopAtEndS = 12.0),
            Leg(lineUp, 10 * KT, null, null, accel = 0.5, decel = 0.8, stopAtEndS = 6.0),
            Leg(listOf(rollStart, lift), 175 * KT, null, null, accel = accel, decel = 3.0, curveLimit = false),
            Leg(listOf(lift, top), 185 * KT, fieldM, fieldM + 900.0, accel = 0.8, decel = 1.0, pitchDeg = 4.0),
        )
        return build("Taxi and take-off", ap.frame, fieldM, legs, 0.0, 185 * KT, wind,
            "Gate, taxi (%.1f km) to hold short, line up, take-off".format(taxiPath.zipWithNext { p, q -> (q - p).len() }.sum() / 1000))
    }

    /** Demo 2: low-level sightseeing: runway overflight at 1,500 ft, then banked orbits round the airport. */
    fun scenic(layout: DemoLayout, fieldM: Double, wind: DemoWind?): DemoTrajectory? {
        val ap = Airport(layout); val (a, b) = ap.rwy ?: return null
        val hdg = (b - a).brg()
        val v = 200 * KT
        val bank = 25.0
        val r = v * v / (G * tan(Math.toRadians(bank)))
        val alt = fieldM + 1500 * 0.3048
        val start = a - unit(hdg) * 9000.0
        val overEnd = b + unit(hdg) * 1500.0
        // A right-hand circuit: overfly the runway, 180 deg right turn, downwind, 180 deg right turn, overfly again.
        val mid = (a + b) * 0.5
        val c1 = overEnd + unit(hdg + 90) * r
        val turn1 = arc(c1, r, hdg - 90, 180.0)              // 180 right: now flying back, 2r right of the runway
        val back = turn1.last() - unit(hdg) * ((overEnd - a).len() + 2000.0)
        val c2 = back + unit(hdg + 90 + 180) * r            // left of the reciprocal track = toward the runway side
        val turn2 = arc(c2, r, hdg + 90, 180.0)             // 180 right: back on the runway heading, over the field
        val legs = listOf(
            Leg(listOf(start, a, b, overEnd), v, alt + 300 * 0.3048, alt, 1.0, 1.0, pitchDeg = 2.0),
            Leg(turn1, v, alt, alt + 150 * 0.3048, 1.0, 1.0, pitchDeg = 2.5),
            Leg(listOf(turn1.last(), back), v, alt + 150 * 0.3048, alt + 150 * 0.3048, 1.0, 1.0, pitchDeg = 2.0),
            Leg(turn2, v, alt + 150 * 0.3048, alt, 1.0, 1.0, pitchDeg = 2.5),
            Leg(listOf(turn2.last(), mid, overEnd), v, alt, alt, 1.0, 1.0, pitchDeg = 2.0),
        ).toMutableList()
        // Then a turn toward a landmark and a pass beside it (the circuit alone passed none, Fold test build 288).
        val via = layout.via?.let { ap.frame.xy(it) }
        if (via != null && (via - overEnd).len() > 3000) {
            val delta = (((via - overEnd).brg() - hdg) % 360 + 540) % 360 - 180
            val right = delta >= 0
            val c = overEnd + unit(hdg + if (right) 90.0 else -90.0) * r
            val turn = arc(c, r, hdg + if (right) -90.0 else 90.0, delta)
            // Pass 600 m to the side so the landmark stays in view from the chase camera.
            val dir = unit((via - turn.last()).brg()); val side = unit((via - turn.last()).brg() + 90) * 600.0
            legs += Leg(turn, v, alt, alt, 1.0, 1.0, pitchDeg = 2.5)
            legs += Leg(listOf(turn.last(), via + side, via + side + dir * 5000.0), v, alt, alt, 1.0, 1.0, pitchDeg = 2.0)
        }
        return build("Scenic flight", ap.frame, fieldM, legs, v, v, wind,
            "Runway overflight at 1,500 ft, 25 deg turns round the field" + if (via != null) ", then past a landmark" else "")
    }

    /** Demo 3: 3 deg approach from 6 NM, landing, roll-out, runway exit and taxi to a gate. */
    fun arrival(layout: DemoLayout, fieldM: Double, wind: DemoWind?, aimM: Double = 300.0, eyeM: Double = 3.5): DemoTrajectory? {
        val ap = Airport(layout); val (a, b) = ap.rwy ?: return null
        val hdg = (b - a).brg(); val len = (b - a).len()
        val tan3 = tan(Math.toRadians(3.0))
        val v = APPROACH_KT * KT
        val start = a - unit(hdg) * (6 * 1852.0)
        val touch = a + unit(hdg) * aimM
        // Exit: the first junction after a 1.8 m/s2 roll-out to 30 kt, else the far end.
        val decel = 1.8
        val rollM = (v * v - (30 * KT) * (30 * KT)) / (2 * decel)
        val exits = ap.junctions(a, b).filter { it.second > aimM + rollM && it.second < len - 30 }.sortedBy { it.second }
        // The first exit with a route to a gate (some junctions only lead to a hold or another runway).
        val candidates = exits + ap.junctions(a, b).filter { it.second > aimM + 600 }.sortedByDescending { it.second }
        var exitNode: Pair<Int, Double>? = null; var toGate: List<V>? = null
        for (c in candidates) { val r = ap.routeToGate(c.first, 1400.0, a, b); if (r != null) { exitNode = c; toGate = r; break } }
        if (exitNode == null || toGate == null) return null
        val onRwy = a + unit(hdg) * (exitNode.second - 80)
        val taxiIn = smooth(listOf(onRwy) + toGate)
        val legs = listOf(
            Leg(listOf(start, touch), v, fieldM + (6 * 1852.0 + aimM) * tan3 - eyeM, fieldM, 1.0, 1.0, glide = true, pitchDeg = 2.5),
            Leg(listOf(touch, onRwy), v, null, null, accel = 0.0, decel = decel, curveLimit = false),
            Leg(taxiIn, TAXI_KT * KT, null, null, accel = 0.6, decel = 0.9, stopAtEndS = 75.0),
        )
        return build("Landing and taxi in", ap.frame, fieldM, legs, v, 0.0, wind,
            "3 deg approach, roll-out, exit at %.0f m, taxi to gate".format(exitNode.second))
    }

    /** Crosswind for the demos: 15 kt from 50 deg right of the runway, so the crab and FPM drift show. */
    fun windFor(layout: DemoLayout): DemoWind? {
        val ap = Airport(layout); val (a, b) = ap.rwy ?: return null
        return DemoWind(((b - a).brg() + 50.0) % 360.0, 15.0)
    }
}
