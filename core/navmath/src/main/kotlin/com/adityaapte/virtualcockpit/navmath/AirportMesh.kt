package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** One airport feature for the 3D scene (an OpenStreetMap aeroway / building way). */
class AirportPart(
    val kind: String,
    val pts: List<Pair<Double, Double>>,
    val closed: Boolean,
    val widthM: Double? = null,
    val heightM: Double? = null,
    val ref: String? = null,
)

/**
 * Synthetic-vision airport geometry from OpenStreetMap ground data: runway and taxiway ribbons, apron
 * polygons and extruded buildings, draped on the terrain mesh, plus runway / taxiway light positions.
 * Markings are not geometry: each vertex carries along/across coordinates so the shader paints ICAO
 * markings (designators, threshold keys, aiming point, touchdown zone, centre lines).
 *
 * Local frame as the spot view: x = east, y = up, z = south (metres) from [lat0]/[lon0].
 * Vertex layout ([STRIDE] floats): x y z, nx ny nz, s t L W, kind, code.
 *  - runway: s = metres right of the centre line (facing +t), t = metres from the first end, L = length,
 *    W = width, code = designators (see [designatorCode]).
 *  - taxiway: s, t as runway, W = width. apron: s = t = 0.
 *  - wall: s = metres along the wall, t = metres above the base, L = building height, W = building class.
 *  - roof: t = building height, L = height, W = class.
 */
object AirportMesh {
    const val STRIDE = 12
    const val K_RUNWAY = 0f
    const val K_TAXI = 1f
    const val K_APRON = 2f
    const val K_WALL = 3f
    const val K_ROOF = 4f

    /** Building classes for the shader. */
    const val B_TERMINAL = 0f
    const val B_HANGAR = 1f
    const val B_OTHER = 2f
    const val B_TOWER = 3f

    /**
     * A kit model placed in the scene ([id] from the asset manifest). Position in local metres (y = ground),
     * [yawDeg] for a rotation about +y (OpenGL sense), applied after moving the asset's design origin to
     * the point. A PAPI unit has its setting angle [papiDeg] (> 0) and faces the approach along [fx]/[fz].
     */
    class Prop(val id: String, val x: Double, val y: Double, val z: Double, val yawDeg: Double,
               val papiDeg: Double = 0.0, val fx: Double = 0.0, val fz: Double = 0.0,
               /** Uniform scale (landmarks sized to their OSM footprint) and spin (wind turbine rotors). */
               val scale: Double = 1.0, val spinRpm: Double = 0.0)

    /** Built scene: [verts] with pavement first ([flatVerts] of them, painter's order), then buildings. */
    /**
     * Text on a sign face, centred at [x],[y],[z] facing [yawDeg] (front, the back carries the same text), [w] x [h]
     * metres. Scheme: "mandatory" (white on red), "location" (yellow on black), "direction" (black on yellow).
     */
    class SignFace(val x: Double, val y: Double, val z: Double, val yawDeg: Double, val w: Double, val h: Double,
                   val scheme: String, val text: String, val inset: Double = 0.165)

    class Built(val verts: FloatArray, val flatVerts: Int, val lights: FloatArray, val runways: Int, val buildings: Int,
                val props: List<Prop> = emptyList(), val signs: List<SignFace> = emptyList(),
                /** Kit trees, drawn instanced (thousands, one draw call per species). */
                val trees: List<Prop> = emptyList()) {
        val vertexCount get() = verts.size / STRIDE
    }

    private const val M_PER_DEG_LAT = 110_574.0
    private const val LIFT_APRON = 0.35f
    private const val LIFT_TAXI = 0.45f
    private const val LIFT_RWY = 0.55f

    /**
     * One approach-light layout (Grok assets2 data/approach_lights): per light x along the extended centre line
     * from the threshold (negative = in the approach), y right of an aircraft on final, z up (metres),
     * colour 0 white / 1 red / 2 green, and [flash] true for sequenced flashers ("rabbit").
     */
    class AlsLight(val x: Double, val y: Double, val z: Double, val colour: Int, val flash: Boolean)

    /**
     * The approach-light system drawn for a runway end. No worldwide per-runway ALS data exists, so it is the
     * typical one for the runway's size and region (FAA systems in the Americas, ICAO elsewhere).
     */
    fun alsFor(lengthM: Double, americas: Boolean): String? = when {
        americas && lengthM >= 2700 -> "alsf_2"
        americas && lengthM >= 1800 -> "malsr"
        americas && lengthM >= 1200 -> "odals"
        lengthM >= 3000 -> "icao_cat_2_3"
        lengthM >= 1800 -> "icao_cat_1"
        lengthM >= 1200 -> "icao_simple"
        else -> null
    }

    fun build(parts: List<AirportPart>, lat0: Double, lon0: Double, als: Map<String, List<AlsLight>> = emptyMap(),
              ground: (Double, Double) -> Double?): Built {
        val mx = 111_320.0 * cos(Math.toRadians(lat0))
        fun x(lon: Double) = (lon - lon0) * mx
        fun z(lat: Double) = -(lat - lat0) * M_PER_DEG_LAT
        fun latOf(zz: Double) = lat0 - zz / M_PER_DEG_LAT
        fun lonOf(xx: Double) = lon0 + xx / mx
        // Field elevation fallback for points outside the terrain grid: median of what is inside.
        val hs = parts.flatMap { p -> p.pts.mapNotNull { ground(it.first, it.second) } }.sorted()
        val field = if (hs.isEmpty()) 0.0 else hs[hs.size / 2]
        fun gy(xx: Double, zz: Double) = ground(latOf(zz), lonOf(xx)) ?: field

        val aprons = FloatList(); val taxis = FloatList(); val rwys = FloatList(); val bldg = FloatList(); val lights = FloatList()
        var nRwy = 0; var nBldg = 0
        val props = ArrayList<Prop>()
        val trees = ArrayList<Prop>(); val woods = ArrayList<List<Pair<Double, Double>>>()
        // Runways first: towers face them, windsocks and PAPIs need them.
        class Rwy(val xz: List<Pair<Double, Double>>, val w: Double, val bearing: Double) {
            val len = hypot(xz.last().first - xz.first().first, xz.last().second - xz.first().second)
        }
        val rwyList = parts.filter { it.kind == "runway" && !it.closed && it.pts.size >= 2 }.map { p ->
            Rwy(p.pts.map { x(it.second) to z(it.first) }, p.widthM ?: 45.0, bearingDeg(p.pts.first(), p.pts.last()))
        }
        val main = rwyList.maxByOrNull { it.len }
        for (r in rwyList) papis(props, r.xz, r.w, ::gy)

        for (p in parts) {
            val k = p.kind
            val xz = p.pts.map { x(it.second) to z(it.first) }
            when {
                k == "runway" && !p.closed && xz.size >= 2 -> {
                    val w = p.widthM ?: 45.0
                    val code = designatorCode(p.ref, bearingDeg(p.pts.first(), p.pts.last()))
                    ribbon(rwys, xz, w, K_RUNWAY, code, LIFT_RWY, ::gy, joints = false)
                    runwayLights(lights, xz, w, ::gy)
                    approachLights(lights, xz, w, ::gy, als, lon0 in -170.0..-50.0, props)
                    nRwy++
                }
                (k == "taxiway" || k == "taxilane") && !p.closed && xz.size >= 2 -> {
                    val w = p.widthM ?: if (k == "taxilane") 12.0 else 18.0
                    ribbon(taxis, xz, w, K_TAXI, 0f, LIFT_TAXI, ::gy, joints = true)
                    taxiLights(lights, xz, ::gy)
                }
                p.closed && xz.size >= 4 && k in AREA_KINDS -> polygon(aprons, xz.dropLast(1), LIFT_APRON, ::gy)
                k in TOWER_KINDS && xz.isNotEmpty() -> {
                    // A kit control tower at the outline's centre (or the node), facing the nearest runway.
                    val ring = if (p.closed && xz.size > 1) xz.dropLast(1) else xz
                    val cx = ring.sumOf { it.first } / ring.size; val cz = ring.sumOf { it.second } / ring.size
                    val tgt = rwyList.minByOrNull { r -> hypot(r.xz.sumOf { it.first } / r.xz.size - cx, r.xz.sumOf { it.second } / r.xz.size - cz) }
                    val b = tgt?.let { r -> Math.toDegrees(atan2(r.xz.sumOf { it.first } / r.xz.size - cx, -(r.xz.sumOf { it.second } / r.xz.size - cz))) } ?: 0.0
                    props += Prop("control_tower_a", cx, ring.minOf { gy(it.first, it.second) }, cz, 180.0 - b)
                }
                k == "windsock" && xz.size == 1 -> {
                    // No live wind in the scene yet: every sock streams along the main runway (from its first end).
                    val w = main?.bearing ?: 0.0
                    props += Prop("windsock", xz[0].first, gy(xz[0].first, xz[0].second), xz[0].second, 90.0 - w)
                }
                k == "radar" && xz.isNotEmpty() -> {
                    val ring = if (p.closed && xz.size > 1) xz.dropLast(1) else xz
                    val cx = ring.sumOf { it.first } / ring.size; val cz = ring.sumOf { it.second } / ring.size
                    props += Prop("atc_radar_dome", cx, gy(cx, cz), cz, 0.0)
                }
                k == "storage_tank" && xz.size == 1 -> props += Prop("fuel_farm_tank", xz[0].first, gy(xz[0].first, xz[0].second), xz[0].second, 0.0, scale = 0.6)
                k == "tree" && xz.size == 1 -> trees += tree(xz[0].first, xz[0].second, lat0, ::gy)
                k == "tree_row" && xz.size >= 2 -> for ((a, b) in xz.zipWithNext()) {
                    val l = hypot(b.first - a.first, b.second - a.second); var t = 4.5
                    while (t < l) { trees += tree(a.first + (b.first - a.first) * t / l, a.second + (b.second - a.second) * t / l, lat0, ::gy); t += 9.0 }
                }
                k == "wood" && p.closed && xz.size >= 4 -> woods += xz.dropLast(1)
                p.closed && xz.size >= 4 && k in MODEL_KINDS && fitModel(props, k, xz.dropLast(1), rwyList.map { it.xz }, ::gy) -> Unit
                p.closed && xz.size >= 4 && k in BUILDING_KINDS -> {
                    val cls = when (k) { "terminal" -> B_TERMINAL; "hangar" -> B_HANGAR; "tower", "control_tower" -> B_TOWER; else -> B_OTHER }
                    val h = p.heightM ?: when (cls) { B_TERMINAL -> 18.0; B_HANGAR -> 16.0; B_TOWER -> 40.0; else -> 9.0 }
                    if (extrude(bldg, xz.dropLast(1), h, cls, (nBldg % 2).toFloat(), ::gy)) nBldg++
                }
            }
        }
        val signs = ArrayList<SignFace>()
        standProps(props, signs, parts, ::x, ::z, ::gy)
        taxiSigns(props, signs, parts, rwyList.map { it.xz }, ::x, ::z, ::gy)
        for (r in rwyList) localizer(props, r.xz, ::gy)
        scatterTrees(trees, woods, rwyList.map { it.xz }, lat0, ::gy)
        val flat = aprons.size + taxis.size + rwys.size
        val all = FloatArray(flat + bldg.size)
        var o = 0
        for (l in listOf(aprons, taxis, rwys, bldg)) { l.copyInto(all, o); o += l.size }
        return Built(all, flat / STRIDE, lights.toArray(), nRwy, nBldg, props, signs,
            if (trees.size > MAX_TREES) trees.sortedBy { hypot(it.x, it.z) }.take(MAX_TREES) else trees)
    }

    /**
     * Footprints (x width, z depth, metres) of the kit models that stand in for OSM outlines (manifest v1):
     * hangars, cargo sheds and fuel tanks are drawn as the model when the outline is close to its shape.
     */
    private val FOOTPRINT = mapOf(
        "hangar_large" to (90.8 to 67.3), "hangar_small" to (25.2 to 20.9), "cargo_shed" to (70.4 to 41.5),
        "fuel_farm_tank" to (28.0 to 29.5),
    )
    private val MODEL_KINDS = setOf("hangar", "cargo", "storage_tank")
    const val MAX_TREES = 12_000

    /**
     * Oriented bounding box of a ring (rotating calipers over its edge directions): centre x/z, long-axis angle
     * (radians, in x/z), long and short extent, and how much of the box the ring fills.
     */
    fun obb(ring: List<Pair<Double, Double>>): DoubleArray? {
        if (ring.size < 3) return null
        var best: DoubleArray? = null
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[(i + 1) % ring.size]
            val t = atan2(b.second - a.second, b.first - a.first)
            val c = cos(t); val s = sin(t)
            var u0 = Double.MAX_VALUE; var u1 = -Double.MAX_VALUE; var v0 = Double.MAX_VALUE; var v1 = -Double.MAX_VALUE
            for (p in ring) {
                val u = p.first * c + p.second * s; val v = -p.first * s + p.second * c
                u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
            }
            val area = (u1 - u0) * (v1 - v0)
            if (best == null || area < best[6]) {
                val um = (u0 + u1) / 2; val vm = (v0 + v1) / 2
                val long = u1 - u0 >= v1 - v0
                best = doubleArrayOf(um * c - vm * s, um * s + vm * c, if (long) t else t + PI / 2,
                    max(u1 - u0, v1 - v0), min(u1 - u0, v1 - v0), 0.0, area)
            }
        }
        val bb = best ?: return null
        if (bb[6] <= 1.0) return null
        bb[5] = abs(signedArea(ring)) / bb[6]
        return bb
    }

    /** A hangar / cargo shed / tank kit model in place of an outline that it fits; false to extrude the outline. */
    private fun fitModel(out: MutableList<Prop>, kind: String, ring: List<Pair<Double, Double>>, rwys: List<List<Pair<Double, Double>>>,
                         gy: (Double, Double) -> Double): Boolean {
        val b = obb(ring) ?: return false
        val cx = b[0]; val cz = b[1]; val t = b[2]; val len = b[3]; val wid = b[4]; val fill = b[5]
        val id = when (kind) {
            "storage_tank" -> "fuel_farm_tank"
            "cargo" -> "cargo_shed"
            else -> if (len * wid > 3000) "hangar_large" else "hangar_small"
        }
        val (fw, fd) = FOOTPRINT.getValue(id)
        val round = id == "fuel_farm_tank"
        if (fill < (if (round) 0.65 else 0.78)) return false
        if (round && len > wid * 1.4) return false
        val sc = if (round) wid / fd else min(len / fw, wid / fd)
        if (sc !in 0.35..2.6) return false
        // Model +X along the long side; the door (+Z) toward the nearest runway.
        var yaw = Math.toDegrees(-t)
        val near = rwys.flatten().minByOrNull { hypot(it.first - cx, it.second - cz) }
        if (near != null) {
            val fz = cos(Math.toRadians(yaw)); val fx = sin(Math.toRadians(yaw))
            if (fx * (near.first - cx) + fz * (near.second - cz) < 0) yaw += 180.0
        }
        out += Prop(id, cx, ring.minOf { gy(it.first, it.second) }, cz, yaw, scale = sc)
        return true
    }

    private fun hash01(a: Double, b: Double, salt: Int): Double {
        var h = (a * 73856093.0).toLong() xor (b * 19349663.0).toLong() xor (salt * 83492791L)
        h = (h xor (h ushr 33)) * -0xae502812aa7333L; h = h xor (h ushr 33)
        return ((h ushr 11).toDouble() / (1L shl 53).toDouble())
    }

    /** A tree of the species mix for the latitude (palms in the tropics, conifers in the north), size jittered. */
    fun tree(x: Double, z: Double, lat: Double, gy: (Double, Double) -> Double): Prop {
        val r = hash01(x, z, 1); val al = abs(lat)
        val id = when {
            al < 24 -> if (r < 0.4) "tree_palm" else if (r < 0.85) "tree_broadleaf" else "tree_shrub"
            al < 50 -> if (r < 0.55) "tree_broadleaf" else if (r < 0.85) "tree_conifer" else "tree_shrub"
            else -> if (r < 0.7) "tree_conifer" else if (r < 0.9) "tree_broadleaf" else "tree_shrub"
        }
        return Prop(id, x, gy(x, z), z, hash01(x, z, 2) * 360.0, scale = 0.8 + 0.45 * hash01(x, z, 3))
    }

    /** Trees on a jittered 14 m grid inside OSM woods, never within 120 m of a runway; capped at [MAX_TREES]. */
    private fun scatterTrees(out: MutableList<Prop>, woods: List<List<Pair<Double, Double>>>, rwys: List<List<Pair<Double, Double>>>,
                             lat: Double, gy: (Double, Double) -> Double) {
        val step = 14.0
        fun inside(r: List<Pair<Double, Double>>, px: Double, pz: Double): Boolean {
            var c = false; var j = r.size - 1
            for (i in r.indices) {
                val (xi, zi) = r[i]; val (xj, zj) = r[j]
                if ((zi > pz) != (zj > pz) && px < (xj - xi) * (pz - zi) / (zj - zi) + xi) c = !c
                j = i
            }
            return c
        }
        fun nearRunway(px: Double, pz: Double) = rwys.any { l -> l.zipWithNext().any { (a, b) -> segDist(px, pz, a, b) < 120.0 } }
        // Smallest woods first, so a huge forest polygon cannot use up the cap before the airport's tree rows.
        for (r in woods.sortedBy { abs(signedArea(it)) }) {
            if (out.size >= MAX_TREES) return
            val x0 = r.minOf { it.first }; val x1 = r.maxOf { it.first }; val z0 = r.minOf { it.second }; val z1 = r.maxOf { it.second }
            var gx = floor(x0 / step) * step
            while (gx <= x1 && out.size < MAX_TREES) {
                var gz = floor(z0 / step) * step
                while (gz <= z1 && out.size < MAX_TREES) {
                    val px = gx + (hash01(gx, gz, 4) - 0.5) * step * 0.8; val pz = gz + (hash01(gx, gz, 5) - 0.5) * step * 0.8
                    if (inside(r, px, pz) && !nearRunway(px, pz)) out += tree(px, pz, lat, gy)
                    gz += step
                }
                gx += step
            }
        }
    }

    private fun segDist(px: Double, pz: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dx = b.first - a.first; val dz = b.second - a.second
        val l2 = dx * dx + dz * dz
        val t = if (l2 == 0.0) 0.0 else (((px - a.first) * dx + (pz - a.second) * dz) / l2).coerceIn(0.0, 1.0)
        return hypot(px - a.first - t * dx, pz - a.second - t * dz)
    }

    private val AREA_KINDS = setOf("apron", "helipad", "taxiway", "taxilane", "runway", "stopway", "blast_pad")
    private val BUILDING_KINDS = setOf("terminal", "hangar", "building", "cargo", "storage_tank")
    private val TOWER_KINDS = setOf("tower", "control_tower")

    /** Initial great-circle-ish bearing (deg true) from a to b; fine over a runway's length. */
    fun bearingDeg(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dy = b.first - a.first
        val dx = (b.second - a.second) * cos(Math.toRadians((a.first + b.first) / 2))
        return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    }

    /**
     * Runway designators packed in one float: (letterA * 4 + letterB) * 10000 + numberA * 100 + numberB,
     * A = the end at t = 0 (the way's first point, landing towards [bearing]), letters 0 none, 1 L, 2 C, 3 R.
     * 0 when the ref cannot be read (then the shader paints no designators).
     */
    fun designatorCode(ref: String?, bearing: Double): Float {
        val ends = Regex("""(\d{1,2})\s*([LCR])?""").findAll(ref?.uppercase() ?: return 0f).map { m ->
            (m.groupValues[1].toInt()) to when (m.groupValues[2]) { "L" -> 1; "C" -> 2; "R" -> 3; else -> 0 }
        }.filter { it.first in 1..36 }.toList()
        if (ends.isEmpty()) return 0f
        var a = ends[0]
        // The second end: from the ref, else the reciprocal (swapped letter).
        var b = ends.getOrNull(1) ?: (((a.first + 17) % 36) + 1) to when (a.second) { 1 -> 3; 3 -> 1; else -> a.second }
        fun diff(n: Int) = abs(((n * 10.0 - bearing + 540.0) % 360.0) - 180.0)
        if (diff(a.first) > diff(b.first)) { val t = a; a = b; b = t }
        return ((a.second * 4 + b.second) * 10000 + a.first * 100 + b.first).toFloat()
    }

    // ---------- geometry ----------

    private class FloatList {
        var a = FloatArray(1024); var size = 0
        fun add(v: Float) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun copyInto(dst: FloatArray, at: Int) = System.arraycopy(a, 0, dst, at, size)
        fun toArray() = a.copyOf(size)
    }

    private fun FloatList.vert(x: Double, y: Double, z: Double, nx: Float, ny: Float, nz: Float,
                               s: Double, t: Double, l: Double, w: Double, kind: Float, code: Float) {
        add(x.toFloat()); add(y.toFloat()); add(z.toFloat()); add(nx); add(ny); add(nz)
        add(s.toFloat()); add(t.toFloat()); add(l.toFloat()); add(w.toFloat()); add(kind); add(code)
    }

    /** Pavement ribbon along a polyline, cut every <= 40 m so it follows the terrain triangles. */
    private fun ribbon(out: FloatList, xz: List<Pair<Double, Double>>, w: Double, kind: Float, code: Float, lift: Float,
                       gy: (Double, Double) -> Double, joints: Boolean) {
        val total = (1 until xz.size).sumOf { hypot(xz[it].first - xz[it - 1].first, xz[it].second - xz[it - 1].second) }
        if (total < 1.0) return
        var t0 = 0.0
        val h = w / 2
        for (i in 1 until xz.size) {
            val (ax, az) = xz[i - 1]; val (bx, bz) = xz[i]
            val len = hypot(bx - ax, bz - az)
            if (len < 0.01) continue
            val dx = (bx - ax) / len; val dz = (bz - az) / len
            val rx = -dz; val rz = dx            // right of travel (x east, z south, y up)
            val n = max(1, (len / 40.0).roundToInt())
            for (j in 0 until n) {
                val f0 = j.toDouble() / n; val f1 = (j + 1.0) / n
                val x0 = ax + dx * len * f0; val z0 = az + dz * len * f0
                val x1 = ax + dx * len * f1; val z1 = az + dz * len * f1
                val ta = t0 + len * f0; val tb = t0 + len * f1
                val lx0 = x0 - rx * h; val lz0 = z0 - rz * h; val rx0 = x0 + rx * h; val rz0 = z0 + rz * h
                val lx1 = x1 - rx * h; val lz1 = z1 - rz * h; val rx1 = x1 + rx * h; val rz1 = z1 + rz * h
                val yl0 = gy(lx0, lz0) + lift; val yr0 = gy(rx0, rz0) + lift
                val yl1 = gy(lx1, lz1) + lift; val yr1 = gy(rx1, rz1) + lift
                out.vert(lx0, yl0, lz0, 0f, 1f, 0f, -h, ta, total, w, kind, code)
                out.vert(rx0, yr0, rz0, 0f, 1f, 0f, h, ta, total, w, kind, code)
                out.vert(rx1, yr1, rz1, 0f, 1f, 0f, h, tb, total, w, kind, code)
                out.vert(lx0, yl0, lz0, 0f, 1f, 0f, -h, ta, total, w, kind, code)
                out.vert(rx1, yr1, rz1, 0f, 1f, 0f, h, tb, total, w, kind, code)
                out.vert(lx1, yl1, lz1, 0f, 1f, 0f, -h, tb, total, w, kind, code)
            }
            t0 += len
            // Round fill at an inner joint, so bends have no notch; centre s = 0 keeps the centre line joined.
            if (joints && i < xz.size - 1) {
                val cy = gy(bx, bz) + lift - 0.02
                val seg = 10
                for (q in 0 until seg) {
                    val a0 = q * 2 * Math.PI / seg; val a1 = (q + 1) * 2 * Math.PI / seg
                    val px0 = bx + cos(a0) * h; val pz0 = bz + sin(a0) * h
                    val px1 = bx + cos(a1) * h; val pz1 = bz + sin(a1) * h
                    out.vert(bx, cy, bz, 0f, 1f, 0f, 0.0, t0, total, w, kind, code)
                    out.vert(px0, gy(px0, pz0) + lift - 0.02, pz0, 0f, 1f, 0f, h, t0, total, w, kind, code)
                    out.vert(px1, gy(px1, pz1) + lift - 0.02, pz1, 0f, 1f, 0f, h, t0, total, w, kind, code)
                }
            }
        }
    }

    /** Flat area (apron, helipad, runway mapped as an area) draped at its corner heights. */
    private fun polygon(out: FloatList, ring: List<Pair<Double, Double>>, lift: Float, gy: (Double, Double) -> Double) {
        val tri = earClip(ring) ?: return
        for (i in tri) {
            val (x, z) = ring[i]
            out.vert(x, gy(x, z) + lift, z, 0f, 1f, 0f, 0.0, 0.0, 0.0, 0.0, K_APRON, 0f)
        }
    }

    /** Extruded building: walls from the lowest ground under it, flat roof at that + [h]. */
    private fun extrude(out: FloatList, ring0: List<Pair<Double, Double>>, h: Double, cls: Float, style: Float,
                        gy: (Double, Double) -> Double): Boolean {
        if (ring0.size < 3) return false
        val ring = if (signedArea(ring0) < 0) ring0.reversed() else ring0   // counter-clockwise seen from above
        val tri = earClip(ring) ?: return false
        val base = ring.minOf { gy(it.first, it.second) }
        val top = base + h
        for (i in tri) out.vert(ring[i].first, top, ring[i].second, 0f, 1f, 0f, 0.0, h, h, cls.toDouble(), K_ROOF, style)
        var along = 0.0
        for (i in ring.indices) {
            val (ax, az) = ring[i]; val (bx, bz) = ring[(i + 1) % ring.size]
            val len = hypot(bx - ax, bz - az)
            if (len < 0.01) continue
            // Ring is counter-clockwise on the map (north up), so the outward normal is to the right of travel.
            val nx = (-(bz - az) / len).toFloat(); val nz = ((bx - ax) / len).toFloat()
            val s0 = along; val s1 = along + len
            out.vert(ax, base - 0.5, az, nx, 0f, nz, s0, -0.5, h, cls.toDouble(), K_WALL, style)
            out.vert(bx, base - 0.5, bz, nx, 0f, nz, s1, -0.5, h, cls.toDouble(), K_WALL, style)
            out.vert(bx, top, bz, nx, 0f, nz, s1, h, h, cls.toDouble(), K_WALL, style)
            out.vert(ax, base - 0.5, az, nx, 0f, nz, s0, -0.5, h, cls.toDouble(), K_WALL, style)
            out.vert(bx, top, bz, nx, 0f, nz, s1, h, h, cls.toDouble(), K_WALL, style)
            out.vert(ax, top, az, nx, 0f, nz, s0, h, h, cls.toDouble(), K_WALL, style)
            along = s1
        }
        return true
    }

    /** Shoelace area on the map (u = x east, v = -z north), positive for counter-clockwise rings. */
    fun signedArea(r: List<Pair<Double, Double>>): Double {
        var a = 0.0
        for (i in r.indices) {
            val (x1, z1) = r[i]; val (x2, z2) = r[(i + 1) % r.size]
            // Map view coordinates: u = x, v = -z (north up).
            a += x1 * (-z2) - x2 * (-z1)
        }
        return a / 2
    }

    /** Ear clipping in map view (u = x, v = -z). Returns triangle indices or null for a broken ring. */
    fun earClip(ring: List<Pair<Double, Double>>): IntArray? {
        val n = ring.size
        if (n < 3) return null
        val u = DoubleArray(n) { ring[it].first }; val v = DoubleArray(n) { -ring[it].second }
        val idx = ArrayList<Int>((0 until n).toList())
        var area = 0.0
        for (i in 0 until n) { val j = (i + 1) % n; area += u[i] * v[j] - u[j] * v[i] }
        if (abs(area) < 1e-6) return null
        if (area < 0) idx.reverse()
        val out = ArrayList<Int>((n - 2) * 3)
        fun cross(a: Int, b: Int, c: Int) = (u[b] - u[a]) * (v[c] - v[a]) - (v[b] - v[a]) * (u[c] - u[a])
        fun inside(p: Int, a: Int, b: Int, c: Int) =
            cross(a, b, p) >= 0 && cross(b, c, p) >= 0 && cross(c, a, p) >= 0
        var guard = 0
        while (idx.size > 3 && guard < n * n) {
            guard++
            var clipped = false
            for (i in idx.indices) {
                val a = idx[(i + idx.size - 1) % idx.size]; val b = idx[i]; val c = idx[(i + 1) % idx.size]
                if (cross(a, b, c) <= 1e-9) continue
                var ok = true
                for (p in idx) if (p != a && p != b && p != c && inside(p, a, b, c)) { ok = false; break }
                if (!ok) continue
                out += a; out += b; out += c
                idx.removeAt(i); clipped = true; break
            }
            if (!clipped) {
                // Self-intersecting or degenerate rest: drop the flattest vertex and go on.
                var worst = 0; var wv = Double.MAX_VALUE
                for (i in idx.indices) {
                    val a = idx[(i + idx.size - 1) % idx.size]; val c = idx[(i + 1) % idx.size]
                    val cr = abs(cross(a, idx[i], c)); if (cr < wv) { wv = cr; worst = i }
                }
                idx.removeAt(worst)
            }
        }
        if (idx.size == 3 && cross(idx[0], idx[1], idx[2]) > 0) { out += idx[0]; out += idx[1]; out += idx[2] }
        return if (out.isEmpty()) null else out.toIntArray()
    }

    // ---------- lights (x y z r g b a size-metres, as the renderer's point sprites) ----------

    private fun FloatList.light(x: Double, y: Double, z: Double, r: Float, g: Float, b: Float, size: Float) {
        add(x.toFloat()); add(y.toFloat()); add(z.toFloat()); add(r); add(g); add(b); add(1f); add(size)
    }

    /** Edge lights every 60 m, centre line every 30 m (runways >= 40 m wide), green thresholds, red ends. */
    private fun runwayLights(out: FloatList, xz: List<Pair<Double, Double>>, w: Double, gy: (Double, Double) -> Double) {
        val (ax, az) = xz.first(); val (bx, bz) = xz.last()
        val len = hypot(bx - ax, bz - az)
        if (len < 200) return
        val dx = (bx - ax) / len; val dz = (bz - az) / len; val rx = -dz; val rz = dx
        val h = w / 2 + 1.5
        fun at(t: Double, s: Double): Triple<Double, Double, Double> {
            val x = ax + dx * t + rx * s; val z = az + dz * t + rz * s
            return Triple(x, gy(x, z) + 1.2, z)
        }
        val nEdge = (len / 60).toInt()
        for (i in 0..nEdge) {
            val t = len * i / nEdge
            for (side in listOf(-h, h)) { val (x, y, z) = at(t, side); out.light(x, y, z, 1f, 0.95f, 0.8f, 2.5f) }
        }
        if (w >= 40) {
            val nC = (len / 30).toInt()
            for (i in 1 until nC) { val t = len * i / nC; val (x, y, z) = at(t, 0.0); out.light(x, y, z, 1f, 1f, 0.95f, 1.6f) }
        }
        var s = -w / 2
        while (s <= w / 2 + 0.1) {
            run { val (x, y, z) = at(-1.0, s); out.light(x, y, z, 0.3f, 1f, 0.45f, 2.2f) }
            run { val (x, y, z) = at(len + 1.0, s); out.light(x, y, z, 0.3f, 1f, 0.45f, 2.2f) }
            s += 3.0
        }
    }

    /**
     * Stands (OSM parking positions; gates where an airport maps none), each with the aircraft's nose at the node
     * facing the nearest terminal within 150 m. Contact stands get a jet bridge to the front left door, a stop board
     * and a stand number sign; remote stands get stairs and a bus. Every stand gets the turnaround: GPU, tug,
     * chocks, belt loader with a baggage train (cart, dolly with an LD3), catering truck, fuel truck and cones.
     * Positions are for an A320-sized aircraft. Stands beyond the first 120 keep only the stop board and cones.
     */
    private fun standProps(out: MutableList<Prop>, signs: MutableList<SignFace>, parts: List<AirportPart>,
                           x: (Double) -> Double, z: (Double) -> Double, gy: (Double, Double) -> Double) {
        val terms = parts.filter { it.closed && it.pts.size >= 4 && it.kind in BUILDING_KINDS }.map { p ->
            val r = p.pts.dropLast(1); r.sumOf { x(it.second) } / r.size to r.sumOf { z(it.first) } / r.size
        }
        val pp = parts.filter { it.kind == "parking_position" && it.pts.size == 1 }
        val stands = pp.ifEmpty { parts.filter { it.kind == "gate" && it.pts.size == 1 } }.take(200)
        stands.forEachIndexed { idx, st ->
            val sx = x(st.pts[0].second); val sz = z(st.pts[0].first)
            val t = terms.minByOrNull { hypot(it.first - sx, it.second - sz) }?.takeIf { hypot(it.first - sx, it.second - sz) < 150 }
            var fx = 0.0; var fz = -1.0
            if (t != null) { val d = hypot(t.first - sx, t.second - sz); if (d > 1) { fx = (t.first - sx) / d; fz = (t.second - sz) / d } }
            val rx = -fz; val rz = fx
            fun yawOf(dx: Double, dz: Double) = Math.toDegrees(atan2(dx, dz))
            val yawF = yawOf(fx, fz)
            fun at(f: Double, r: Double) = (sx + fx * f + rx * r) to (sz + fz * f + rz * r)
            fun put(id: String, f: Double, r: Double, yawDeg: Double, lift: Double = 0.0) {
                val (px, pz) = at(f, r); out += Prop(id, px, gy(px, pz) + lift, pz, yawDeg)
            }
            if (t != null) {
                put("stand_stop_board", 12.0, 0.0, yawF + 180)
                st.ref?.takeIf { it.isNotBlank() }?.let { ref ->
                    val (px, pz) = at(12.0, 5.0); val y = gy(px, pz)
                    out += Prop("stand_number_sign", px, y, pz, yawF + 180)
                    // face_front_centre (0, 3.1, 0.125) of the 1.2 m box, facing the aircraft.
                    signs += SignFace(px, y + 3.1, pz, yawF + 180, 1.1, 1.1, "location", ref.take(4).uppercase(), inset = 0.13)
                }
                jetBridge(out, sx, sz, fx, fz, gy)
            } else {
                put("stairs_truck", -5.0, -5.5, yawOf(rx, rz))
                put("bus", -14.0, -24.0, yawF)
            }
            put("cone", 2.0, 0.0, yawF); put("cone", -14.0, 18.0, yawF); put("cone", -14.0, -18.0, yawF)
            if (idx >= 120) return@forEachIndexed
            put("gpu", -3.0, 4.0, yawF + 180)
            put("tug", 6.0, 0.0, yawF + 180)
            put("chocks", -5.0, 0.0, yawF)
            put("belt_loader", -24.0, 4.5, yawOf(-rx, -rz))
            put("baggage_cart", -24.0, 13.0, yawF + 90)
            put("uld_dolly", -29.0, 13.0, yawF + 90)
            put("uld_ld3", -29.0, 13.0, yawF + 90, lift = 0.52)
            put("catering_truck", -30.0, 7.0, yawOf(-rx, -rz))
            put("fuel_truck", -15.0, 11.0, yawF)
        }
    }

    /**
     * A jet bridge (assets2 jet_bridge_2 assembly, all parts level) from the terminal side to the aircraft's front
     * left door: the cab faces the fuselage with its door sill at the door, the tunnels run back towards the
     * terminal, telescoped 6 m, with the drive bogie and lift column under the inner tunnel.
     */
    private fun jetBridge(out: MutableList<Prop>, sx: Double, sz: Double, fx: Double, fz: Double, gy: (Double, Double) -> Double) {
        val rx = -fz; val rz = fx
        // Front left door of an A320-sized aircraft: 5 m aft of the nose, 2 m left of the centre line.
        val dx = sx - fx * 5 - rx * 2; val dz = sz - fz * 5 - rz * 2
        // Cab faces the fuselage (+r); its door sill is 4.2 m ahead of the joint.
        val jx = dx - rx * 4.2; val jz = dz - rz * 4.2
        // The bridge runs from the rotunda (forward-left, towards the terminal) to the cab joint.
        var ux = fx * 0.6 - rx * 0.8; var uz = fz * 0.6 - rz * 0.8
        val ul = hypot(ux, uz); ux /= ul; uz /= ul
        val ext = 6.0
        val px = jx + ux * (ext + 12); val pz = jz + uz * (ext + 12)        // outer tunnel pivot
        val yaw = Math.toDegrees(atan2(-ux, -uz))
        val rox = px + ux * 2.3; val roz = pz + uz * 2.3                      // rotunda origin (pivot is 2.3 m ahead)
        val g = gy(rox, roz)
        val py = g + 3.85
        out += Prop("jb2_rotunda", rox, g, roz, yaw)
        out += Prop("jb2_tunnel_outer", px, py, pz, yaw)
        val ix = px - ux * ext; val iz = pz - uz * ext
        out += Prop("jb2_tunnel_inner", ix, py + 0.12, iz, yaw)
        out += Prop("jb2_cab", jx, py + 0.12, jz, Math.toDegrees(atan2(rx, rz)))
        val bx = ix - ux * 10.6; val bz = iz - uz * 10.6
        out += Prop("jb2_bogie", bx, gy(bx, bz), bz, yaw)
        out += Prop("jb2_column_sleeve", bx, py + 0.12 - 2.52, bz, yaw)
    }

    /**
     * Taxiway signs: a mandatory runway-holding sign (white on red, the runway pair) left of every OSM holding
     * position, and a location sign (yellow on black, the taxiway's ref) beside the middle of every named taxiway.
     */
    private fun taxiSigns(out: MutableList<Prop>, signs: MutableList<SignFace>, parts: List<AirportPart>,
                          rwys: List<List<Pair<Double, Double>>>, x: (Double) -> Double, z: (Double) -> Double,
                          gy: (Double, Double) -> Double) {
        val twys = parts.filter { (it.kind == "taxiway") && !it.closed && it.pts.size >= 2 }.map { p -> p to p.pts.map { x(it.second) to z(it.first) } }
        fun nearestDir(px: Double, pz: Double): Pair<Double, Double>? {
            var best = Double.MAX_VALUE; var dir: Pair<Double, Double>? = null
            for ((_, xz) in twys) for (i in 1 until xz.size) {
                val (ax, az) = xz[i - 1]; val (bx, bz) = xz[i]
                val l = hypot(bx - ax, bz - az); if (l < 1) continue
                val t = (((px - ax) * (bx - ax) + (pz - az) * (bz - az)) / (l * l)).coerceIn(0.0, 1.0)
                val d = hypot(ax + (bx - ax) * t - px, az + (bz - az) * t - pz)
                if (d < best) { best = d; dir = (bx - ax) / l to (bz - az) / l }
            }
            return dir?.takeIf { best < 40 }
        }
        fun sign(px: Double, pz: Double, yaw: Double, scheme: String, text: String) {
            val n = when { text.length <= 2 -> 1; text.length <= 4 -> 2; text.length <= 6 -> 3; else -> 4 }
            val y = gy(px, pz)
            out += Prop("twy_sign_$n", px, y, pz, yaw)
            signs += SignFace(px, y + 0.8, pz, yaw, 1.2 * n - 0.06, 0.86, scheme, text.take(8))
        }
        // Runway designator pair nearest a point, e.g. "09-27".
        val rwyRefs = parts.filter { it.kind == "runway" && !it.closed && it.pts.size >= 2 }
        for (h in parts.filter { it.kind == "holding_position" && it.pts.size == 1 }.take(150)) {
            val hx = x(h.pts[0].second); val hz = z(h.pts[0].first)
            val d = nearestDir(hx, hz) ?: continue
            val ref = rwyRefs.minByOrNull { r -> r.pts.minOf { hypot(x(it.second) - hx, z(it.first) - hz) } }?.ref ?: continue
            // Left of the taxiway, 20 m out, facing an aircraft coming along +d or -d: pick the side towards the runway.
            val rx = -d.second; val rz = d.first
            val px = hx - rx * 20; val pz = hz - rz * 20
            sign(px, pz, Math.toDegrees(atan2(-d.first, -d.second)), "mandatory", ref.replace('/', '-').uppercase())
        }
        for ((p, xz) in twys.filter { !it.first.ref.isNullOrBlank() }.distinctBy { it.first.ref }.take(150)) {
            val mid = xz.size / 2
            val (ax, az) = xz[(mid - 1).coerceAtLeast(0)]; val (bx, bz) = xz[mid.coerceAtMost(xz.size - 1)]
            val l = hypot(bx - ax, bz - az).takeIf { it > 1 } ?: continue
            val dx = (bx - ax) / l; val dz = (bz - az) / l
            val w = (p.widthM ?: 18.0) / 2 + 12
            sign(ax - dz * w, az + dx * w, Math.toDegrees(atan2(-dx, -dz)), "location", p.ref!!.uppercase())
        }
    }

    /** ILS localizer antenna array 300 m beyond the stop end, for each direction of runways of 1,800 m or more. */
    private fun localizer(out: MutableList<Prop>, xz: List<Pair<Double, Double>>, gy: (Double, Double) -> Double) {
        val (ax, az) = xz.first(); val (bx, bz) = xz.last()
        val len = hypot(bx - ax, bz - az)
        if (len < 1800) return
        val dx = (bx - ax) / len; val dz = (bz - az) / len
        for (end in 0..1) {
            val ox = if (end == 0) bx + dx * 300 else ax - dx * 300; val oz = if (end == 0) bz + dz * 300 else az - dz * 300
            val yaw = if (end == 0) Math.toDegrees(atan2(-dx, -dz)) else Math.toDegrees(atan2(dx, dz))
            out += Prop("ils_localizer_array", ox, gy(ox, oz), oz, yaw)
        }
    }

    /** Approach lights before both thresholds, from the layout [alsFor] picks; size and colour as runway lights. */
    private fun approachLights(out: FloatList, xz: List<Pair<Double, Double>>, w: Double, gy: (Double, Double) -> Double,
                               als: Map<String, List<AlsLight>>, americas: Boolean, alsProps: MutableList<Prop>? = null) {
        if (als.isEmpty()) return
        val (ax, az) = xz.first(); val (bx, bz) = xz.last()
        val len = hypot(bx - ax, bz - az)
        val sysId = alsFor(len, americas) ?: return
        val sys = als[sysId] ?: return
        val dx = (bx - ax) / len; val dz = (bz - az) / len
        for (end in 0..1) {
            // End 0: threshold at the first point, landing along +d; end 1: at the last point, landing along -d.
            val tx = if (end == 0) ax else bx; val tz = if (end == 0) az else bz
            val fx = if (end == 0) dx else -dx; val fz = if (end == 0) dz else -dz
            val rx = -fz; val rz = fx
            // One light-bar mast per centre-line station before the threshold (the lamps themselves are sprites).
            if (alsProps != null) for (xs in sys.filter { it.x < -20 && abs(it.y) < 3 }.map { it.x }.distinct()) {
                val x = tx + fx * xs; val z = tz + fz * xs
                alsProps += Prop("als_light_bar", x, gy(x, z), z, Math.toDegrees(atan2(-fx, -fz)))
            }
            for (l in sys) {
                // The runway's own threshold row is drawn already: skip the layout's green lights across the runway.
                if (l.colour == 2 && abs(l.y) <= w / 2 + 1) continue
                val x = tx + fx * l.x + rx * l.y; val z = tz + fz * l.x + rz * l.y
                val y = gy(x, z) + 1.0 + l.z
                when {
                    l.flash -> out.light(x, y, z, 0.85f, 0.9f, 1f, 3.2f)
                    l.colour == 1 -> out.light(x, y, z, 1f, 0.15f, 0.1f, 2.2f)
                    l.colour == 2 -> out.light(x, y, z, 0.3f, 1f, 0.45f, 2.2f)
                    else -> out.light(x, y, z, 1f, 0.95f, 0.8f, 2.2f)
                }
            }
        }
    }

    /**
     * PAPI on the left of each landing direction, abeam the aiming point: four units 15 m from the edge,
     * 9 m apart, set at 3.5, 3.17, 2.83 and 2.5 deg from the runway side out (on a 3 deg path: two red,
     * two white). Runways under 1,200 m get none.
     */
    private fun papis(out: MutableList<Prop>, xz: List<Pair<Double, Double>>, w: Double, gy: (Double, Double) -> Double) {
        val (ax, az) = xz.first(); val (bx, bz) = xz.last()
        val len = hypot(bx - ax, bz - az)
        if (len < 1200) return
        val dx = (bx - ax) / len; val dz = (bz - az) / len; val rx = -dz; val rz = dx
        val ap = if (len >= 2400) 400.0 else 300.0
        val set = doubleArrayOf(3.5, 3.0 + 1.0 / 6, 2.0 + 5.0 / 6, 2.5)
        for (end in 0..1) {
            // End 0 lands towards +t: left is -s; end 1 lands towards -t: left is +s.
            val t = if (end == 0) ap else len - ap
            val side = if (end == 0) -1.0 else 1.0
            val fx = if (end == 0) -dx else dx; val fz = if (end == 0) -dz else dz   // facing the approach
            val yaw = Math.toDegrees(atan2(fx, fz))   // rotates the asset's +z front onto (fx, fz)
            for (i in 0..3) {
                val s = side * (w / 2 + 15.0 + 9.0 * i)
                val x = ax + dx * t + rx * s; val z = az + dz * t + rz * s
                out += Prop("papi_unit", x, gy(x, z), z, yaw, set[i], fx, fz)
            }
        }
    }

    /**
     * Reference height (metres, same frame) that puts an eye [eyeAboveRefM] above it on the [deg] glide path to
     * the PAPI of the runway the point [x]/[z] is lined up with, or null when no PAPI is lined up. Measured from
     * the PAPI box itself (its ground and its position along the runway), so a demo flying it reads
     * 2 red / 2 white all the way down. Keeps working just past the units (along down to -150 m) so the
     * flare does not jump.
     */
    fun glideRefAltM(props: List<Prop>, x: Double, z: Double, eyeAboveRefM: Double = 4.0, deg: Double = 3.0): Double? {
        var best: Prop? = null; var bestAlong = Double.MAX_VALUE
        for (p in props) {
            if (p.papiDeg <= 0) continue
            val vx = x - p.x; val vz = z - p.z
            val along = vx * p.fx + vz * p.fz
            val cross = kotlin.math.abs(vx * -p.fz + vz * p.fx)
            if (along < -150 || along > 15_000 || cross > 150 + 0.15 * kotlin.math.abs(along)) continue
            if (along < bestAlong) { bestAlong = along; best = p }
        }
        val p = best ?: return null
        return p.y + 0.5 + bestAlong * kotlin.math.tan(Math.toRadians(deg)) - eyeAboveRefM
    }

    /** Local metres of [lat]/[lon] in the frame [build] used with origin [lat0]/[lon0]: (x east, z south). */
    fun localXZ(lat0: Double, lon0: Double, lat: Double, lon: Double): Pair<Double, Double> =
        (lon - lon0) * 111_320.0 * cos(Math.toRadians(lat0)) to -(lat - lat0) * M_PER_DEG_LAT

    /**
     * What a PAPI unit shows to an eye at local [ex]/[ey]/[ez] (metres, same frame as the prop): true white
     * (eye above the unit's setting angle), false red, null when the eye is behind the unit, closer than
     * 30 m or beyond 15 km along its axis. The lamp centre is 0.5 m above the unit's ground point.
     */
    fun papiWhite(p: Prop, ex: Double, ey: Double, ez: Double): Boolean? {
        if (p.papiDeg <= 0) return null
        val vx = ex - p.x; val vz = ez - p.z; val vy = ey - (p.y + 0.5)
        val along = vx * p.fx + vz * p.fz
        if (along < 30 || along > 15_000) return null
        return Math.toDegrees(atan2(vy, along)) > p.papiDeg
    }

    /** Green taxiway centre-line lights every 30 m. */
    private fun taxiLights(out: FloatList, xz: List<Pair<Double, Double>>, gy: (Double, Double) -> Double) {
        var carry = 0.0
        for (i in 1 until xz.size) {
            val (ax, az) = xz[i - 1]; val (bx, bz) = xz[i]
            val len = hypot(bx - ax, bz - az)
            var t = 30.0 - carry
            while (t < len) {
                val f = t / len; val x = ax + (bx - ax) * f; val z = az + (bz - az) * f
                out.light(x, gy(x, z) + 0.8, z, 0.25f, 1f, 0.4f, 1.3f)
                t += 30.0
            }
            carry = (carry + len) % 30.0
        }
    }
}
