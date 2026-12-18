package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A square height grid in metres: [n] x [n] posts [step] degrees apart (lat and lon), row 0 = [north]. */
class HeightGrid(val north: Double, val west: Double, val step: Double, val n: Int, val h: FloatArray) {
    val south: Double get() = north - (n - 1) * step
    val east: Double get() = west + (n - 1) * step

    /** True inside the grid, at least [insetPosts] posts in from its border. */
    fun contains(lat: Double, lon: Double, insetPosts: Double = 0.0): Boolean {
        val m = insetPosts * step
        return lat <= north - m && lat >= south + m && lon >= west + m && lon <= east - m
    }

    /** Height of the drawn surface (same triangle split as the view's index buffer); null outside. */
    fun meshHeight(lat: Double, lon: Double): Double? = SpotGround.meshHeight(h, n, north, west, step, lat, lon)
    fun sample(lat: Double, lon: Double): Double? = SpotGround.sample(h, n, north, west, step, lat, lon)
}

/**
 * Detailed terrain patches for the 3D view: Copernicus GLO-30 / GLO-90 average heights around an airport,
 * laid into the coarse 1' terrain mesh. Copernicus is a surface model (roofs and tree tops), so runways,
 * taxiways and aprons are flattened onto a plane fitted to the ground around them, and the patch border
 * is blended into the coarser surface so there is no step where the meshes meet.
 */
object TerrainPatch {
    /**
     * Blends the outer [ringPosts] posts of [g] towards [outer] (weight 1 at the border, 0 at the ring's inner
     * edge, smoothstep in between). Posts where [outer] is unknown are left as they are.
     */
    fun blendEdge(g: HeightGrid, ringPosts: Int, outer: (Double, Double) -> Double?) {
        if (ringPosts <= 0) return
        for (r in 0 until g.n) for (c in 0 until g.n) {
            val edge = min(min(r, c), min(g.n - 1 - r, g.n - 1 - c))
            if (edge >= ringPosts) continue
            val o = outer(g.north - r * g.step, g.west + c * g.step) ?: continue
            val t = 1.0 - edge.toDouble() / ringPosts
            val w = t * t * (3 - 2 * t)
            val i = r * g.n + c
            g.h[i] = (g.h[i] * (1 - w) + o * w).toFloat()
        }
    }

    /** Paved surfaces in lat/lon: centrelines with a half width (runways, taxiways) and areas (aprons). */
    class Paved(val lines: List<Pair<List<Pair<Double, Double>>, Double>>, val areas: List<List<Pair<Double, Double>>>) {
        val isEmpty: Boolean get() = lines.isEmpty() && areas.isEmpty()
    }

    /** Fitted ground plane, metres: h = a + b * x (east) + c * z (north) in a local frame at [lat0]/[lon0]. */
    class Plane(val lat0: Double, val lon0: Double, val a: Double, val b: Double, val c: Double, val posts: Int) {
        private val mx = 111_320.0 * cos(Math.toRadians(lat0))
        fun at(lat: Double, lon: Double) = a + b * (lon - lon0) * mx + c * (lat - lat0) * 110_574.0
    }

    /** Distance (m) from a point to the paved surface: 0 on it. Buckets keep it fast on 60k-post grids. */
    class PavedField(p: Paved, private val lat0: Double, private val lon0: Double, private val reachM: Double) {
        private val mx = 111_320.0 * cos(Math.toRadians(lat0))
        private val my = 110_574.0
        private class Seg(val x0: Double, val z0: Double, val x1: Double, val z1: Double, val half: Double)
        private val cell = max(reachM, 100.0)
        private val buckets = HashMap<Long, MutableList<Seg>>()
        private val areas: List<DoubleArray> // x, z interleaved
        private val areaBox: List<DoubleArray>
        val minX: Double; val maxX: Double; val minZ: Double; val maxZ: Double

        private fun key(ix: Int, iz: Int) = (ix.toLong() shl 32) xor (iz.toLong() and 0xffffffffL)

        init {
            var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var z0 = Double.MAX_VALUE; var z1 = -Double.MAX_VALUE
            fun add(s: Seg) {
                val r = s.half + reachM
                val ax = floor((min(s.x0, s.x1) - r) / cell).toInt(); val bx = floor((max(s.x0, s.x1) + r) / cell).toInt()
                val az = floor((min(s.z0, s.z1) - r) / cell).toInt(); val bz = floor((max(s.z0, s.z1) + r) / cell).toInt()
                if ((bx - ax + 1).toLong() * (bz - az + 1) > 40_000) return
                for (ix in ax..bx) for (iz in az..bz) buckets.getOrPut(key(ix, iz)) { ArrayList() } += s
                x0 = min(x0, min(s.x0, s.x1) - r); x1 = max(x1, max(s.x0, s.x1) + r)
                z0 = min(z0, min(s.z0, s.z1) - r); z1 = max(z1, max(s.z0, s.z1) + r)
            }
            for ((pts, half) in p.lines) {
                val xy = pts.map { (la, lo) -> (lo - lon0) * mx to (la - lat0) * my }
                for (k in 0 until xy.size - 1) add(Seg(xy[k].first, xy[k].second, xy[k + 1].first, xy[k + 1].second, half))
                if (xy.size == 1) add(Seg(xy[0].first, xy[0].second, xy[0].first, xy[0].second, half))
            }
            val ar = ArrayList<DoubleArray>(); val bx = ArrayList<DoubleArray>()
            for (poly in p.areas) {
                if (poly.size < 3) continue
                val a = DoubleArray(poly.size * 2)
                poly.forEachIndexed { k, (la, lo) -> a[2 * k] = (lo - lon0) * mx; a[2 * k + 1] = (la - lat0) * my }
                for (k in poly.indices) {
                    val j = (k + 1) % poly.size
                    add(Seg(a[2 * k], a[2 * k + 1], a[2 * j], a[2 * j + 1], 0.0))
                }
                var ax0 = Double.MAX_VALUE; var ax1 = -Double.MAX_VALUE; var az0 = Double.MAX_VALUE; var az1 = -Double.MAX_VALUE
                for (k in poly.indices) { ax0 = min(ax0, a[2 * k]); ax1 = max(ax1, a[2 * k]); az0 = min(az0, a[2 * k + 1]); az1 = max(az1, a[2 * k + 1]) }
                ar += a; bx += doubleArrayOf(ax0, ax1, az0, az1)
            }
            areas = ar; areaBox = bx
            minX = x0; maxX = x1; minZ = z0; maxZ = z1
        }

        private fun inside(a: DoubleArray, x: Double, z: Double): Boolean {
            var c = false; val n = a.size / 2; var j = n - 1
            for (i in 0 until n) {
                val xi = a[2 * i]; val zi = a[2 * i + 1]; val xj = a[2 * j]; val zj = a[2 * j + 1]
                if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) c = !c
                j = i
            }
            return c
        }

        /** Metres from ([lat], [lon]) to the paved surface, 0 on it; [reachM] or more when farther. */
        fun distanceM(lat: Double, lon: Double): Double {
            val x = (lon - lon0) * mx; val z = (lat - lat0) * my
            if (x < minX || x > maxX || z < minZ || z > maxZ) return reachM
            for (k in areas.indices) { val b = areaBox[k]; if (x >= b[0] && x <= b[1] && z >= b[2] && z <= b[3] && inside(areas[k], x, z)) return 0.0 }
            val list = buckets[key(floor(x / cell).toInt(), floor(z / cell).toInt())] ?: return reachM
            var best = reachM
            for (s in list) {
                val dx = s.x1 - s.x0; val dz = s.z1 - s.z0
                val l2 = dx * dx + dz * dz
                val t = if (l2 <= 0) 0.0 else (((x - s.x0) * dx + (z - s.z0) * dz) / l2).coerceIn(0.0, 1.0)
                val d = hypot(x - (s.x0 + t * dx), z - (s.z0 + t * dz)) - s.half
                if (d < best) best = max(0.0, d)
                if (best == 0.0) return 0.0
            }
            return best
        }
    }

    /**
     * Least-squares ground plane under the paved surface from the posts of [g] that lie on it. Posts more than
     * 2 m above the fit (hangars, terminals, trees in the surface model) are dropped and the plane fitted again.
     * Null with fewer than [minPosts] posts.
     */
    fun fitPlane(g: HeightGrid, field: PavedField, lat0: Double, lon0: Double, minPosts: Int = 20): Plane? {
        val mx = 111_320.0 * cos(Math.toRadians(lat0))
        val xs = ArrayList<Double>(); val zs = ArrayList<Double>(); val hs = ArrayList<Double>()
        for (r in 0 until g.n) for (c in 0 until g.n) {
            val la = g.north - r * g.step; val lo = g.west + c * g.step
            if (field.distanceM(la, lo) > 0.0) continue
            xs += (lo - lon0) * mx; zs += (la - lat0) * 110_574.0; hs += max(0f, g.h[r * g.n + c]).toDouble()
        }
        var keep = BooleanArray(hs.size) { true }
        var plane: Plane? = null
        repeat(3) {
            // Normal equations for h = a + b x + c z.
            var n = 0.0; var sx = 0.0; var sz = 0.0; var sh = 0.0; var sxx = 0.0; var szz = 0.0; var sxz = 0.0; var sxh = 0.0; var szh = 0.0
            for (i in hs.indices) if (keep[i]) {
                val x = xs[i]; val z = zs[i]; val h = hs[i]
                n += 1; sx += x; sz += z; sh += h; sxx += x * x; szz += z * z; sxz += x * z; sxh += x * h; szh += z * h
            }
            if (n < minPosts) return plane
            // A light ridge on the slopes: one straight runway gives posts along a line, where the cross slope is
            // barely defined (singular without it); it then tends to level rather than to a wild tilt.
            val ridge = 100.0 * n
            val m = arrayOf(doubleArrayOf(n, sx, sz, sh), doubleArrayOf(sx, sxx + ridge, sxz, sxh), doubleArrayOf(sz, sxz, szz + ridge, szh))
            val sol = solve3(m) ?: return plane
            val p = Plane(lat0, lon0, sol[0], sol[1], sol[2], n.toInt())
            plane = p
            keep = BooleanArray(hs.size) { i -> hs[i] - (p.a + p.b * xs[i] + p.c * zs[i]) <= 2.0 }
        }
        return plane
    }

    private fun solve3(m: Array<DoubleArray>): DoubleArray? {
        for (col in 0 until 3) {
            var piv = col
            for (r in col + 1 until 3) if (abs(m[r][col]) > abs(m[piv][col])) piv = r
            if (abs(m[piv][col]) < 1e-9) return null
            val t = m[col]; m[col] = m[piv]; m[piv] = t
            for (r in 0 until 3) if (r != col) {
                val f = m[r][col] / m[col][col]
                for (k in col until 4) m[r][k] -= f * m[col][k]
            }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }

    /**
     * Lays [g] onto [plane] on and near the paved surface: fully on it and within [flatM] of it, easing back to
     * the real terrain over [featherM] beyond that (smoothstep).
     */
    fun flatten(g: HeightGrid, field: PavedField, plane: Plane, flatM: Double = 40.0, featherM: Double = 250.0) {
        for (r in 0 until g.n) for (c in 0 until g.n) {
            val la = g.north - r * g.step; val lo = g.west + c * g.step
            val d = field.distanceM(la, lo)
            if (d >= flatM + featherM) continue
            val t = if (d <= flatM) 1.0 else 1.0 - (d - flatM) / featherM
            val w = t * t * (3 - 2 * t)
            val i = r * g.n + c
            g.h[i] = (g.h[i] * (1 - w) + plane.at(la, lo) * w).toFloat()
        }
    }

    /**
     * Index buffer for an [n] x [n] grid (the view's (a, d, b) / (b, d, e) split) without the squares whose four
     * posts all lie inside [hole] (a finer patch drawn there instead). [hole] = null keeps every square.
     */
    fun indices(n: Int, north: Double, west: Double, step: Double, hole: ((Double, Double) -> Boolean)?): IntArray {
        val out = IntArray((n - 1) * (n - 1) * 6)
        var k = 0
        val inRow = BooleanArray(n * n)
        if (hole != null) for (r in 0 until n) for (c in 0 until n) inRow[r * n + c] = hole(north - r * step, west + c * step)
        for (r in 0 until n - 1) for (c in 0 until n - 1) {
            val a = r * n + c; val b = a + 1; val d = a + n; val e = d + 1
            if (hole != null && inRow[a] && inRow[b] && inRow[d] && inRow[e]) continue
            out[k++] = a; out[k++] = d; out[k++] = b; out[k++] = b; out[k++] = d; out[k++] = e
        }
        return out.copyOf(k)
    }
}
