package com.adityaapte.virtualcockpit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Smooth-shaded procedural aircraft, metres, body frame x right / y up / z aft (nose at -z).
 * Interleaved position 3, colour 3, normal 3 (9 floats per vertex), triangles.
 *
 * Every part is a closed tube (fuselage, nacelles, wing/tail airfoil sections) with end caps, so the
 * mesh is watertight. Each part's winding is made outward from its signed volume, which makes
 * back-face culling safe. Normals are averaged over the tube grid (smooth shading); caps are flat.
 * Generic white with grey wings and a blue fin: no airline liveries or logos.
 */
object PlaneMesh {
    private data class Dims(
        val len: Double, val span: Double, val r: Double, val sweep: Double, val engines: Int,
        val rearEngines: Boolean = false, val highWing: Boolean = false, val props: Boolean = false,
        val tTail: Boolean = false, val winglets: Boolean = true,
    )

    private fun dims(s: SpotView.Shape) = when (s) {
        SpotView.Shape.NARROW -> Dims(38.0, 35.0, 2.0, 25.0, 2)
        SpotView.Shape.WIDE -> Dims(64.0, 62.0, 3.0, 31.0, 2)
        SpotView.Shape.QUAD -> Dims(70.0, 68.0, 3.2, 37.0, 4, winglets = false)
        SpotView.Shape.REGIONAL -> Dims(32.0, 27.0, 1.5, 24.0, 2)
        SpotView.Shape.TURBOPROP -> Dims(27.0, 27.0, 1.4, 3.0, 2, highWing = true, props = true, tTail = true, winglets = false)
        SpotView.Shape.BIZJET -> Dims(21.0, 20.0, 1.1, 28.0, 2, rearEngines = true, tTail = true)
        // Procedural fallback only (the bundled ga_single studio model is used normally): small high-wing prop.
        SpotView.Shape.GA_SINGLE -> Dims(8.65, 11.0, 0.62, 2.0, 2, highWing = true, props = true, winglets = false)
    }

    fun length(s: SpotView.Shape) = dims(s).len

    private val white = floatArrayOf(0.95f, 0.96f, 0.98f)
    private val belly = floatArrayOf(0.80f, 0.82f, 0.85f)
    private val grey = floatArrayOf(0.70f, 0.72f, 0.76f)
    private val metal = floatArrayOf(0.58f, 0.60f, 0.64f)
    private val dark = floatArrayOf(0.12f, 0.13f, 0.15f)
    private val tail = floatArrayOf(0.14f, 0.30f, 0.60f)
    private val glass = floatArrayOf(0.05f, 0.07f, 0.10f)
    private val tyre = floatArrayOf(0.06f, 0.06f, 0.07f)

    /** Light anchors in the body frame (metres). */
    class Lights(
        val navLeft: FloatArray, val navRight: FloatArray, val navTail: FloatArray,
        val beaconTop: FloatArray, val beaconBottom: FloatArray,
        val landing: List<FloatArray>, val exhausts: List<FloatArray>, val span: Float, val len: Float,
        /** White strobes; null = flash at the nav-light positions (procedural meshes). */
        val strobeLeft: FloatArray? = null, val strobeRight: FloatArray? = null, val strobeTail: FloatArray? = null,
    )

    fun lights(s: SpotView.Shape): Lights {
        val d = dims(s); val g = geom(d)
        val tip = { side: Int -> floatArrayOf((side * g.half).toFloat(), g.tipY.toFloat(), (g.tipZ).toFloat()) }
        val landing = listOf(-1, 1).map { side -> floatArrayOf((side * g.half * 0.22).toFloat(), (g.wy - d.r * 0.1).toFloat(), (g.wz - g.rootChord * 0.45).toFloat()) }
        val exhausts = g.engineSpots.map { (x, y, z) -> floatArrayOf(x.toFloat(), y.toFloat(), (z + g.el * 0.6).toFloat()) }
        return Lights(tip(-1), tip(1), floatArrayOf(0f, (d.r * 0.9).toFloat(), (d.len * 0.5).toFloat()),
            floatArrayOf(0f, (d.r * 1.08).toFloat(), (-d.len * 0.05).toFloat()), floatArrayOf(0f, (-d.r * 1.08).toFloat(), (d.len * 0.02).toFloat()),
            landing, exhausts, d.span.toFloat(), d.len.toFloat())
    }

    private class Geom(val half: Double, val rootChord: Double, val tipChord: Double, val wy: Double, val wz: Double,
                       val tipY: Double, val tipZ: Double, val er: Double, val el: Double, val engineSpots: List<Triple<Double, Double, Double>>)

    private fun geom(d: Dims): Geom {
        val L = d.len; val R = d.r
        val rootChord = L * 0.17; val tipChord = rootChord * 0.3; val half = d.span / 2
        val wy = if (d.highWing) R * 0.95 else -R * 0.45
        val wz = -L * 0.02 + (if (d.highWing) -L * 0.05 else 0.0)
        val sw = Math.toRadians(d.sweep); val dih = if (d.highWing) Math.toRadians(-1.0) else Math.toRadians(5.0)
        val tipZ = wz + half * tan(sw); val tipY = wy + half * sin(dih)
        val er = R * (if (d.props) 0.38 else 0.55); val el = L * (if (d.props) 0.14 else 0.12)
        fun onWing(f: Double, dy: Double) = Triple(f * half, wy + dy + abs(f) * half * sin(dih), wz + abs(f) * half * tan(sw) - el * 0.55)
        val spots = when {
            d.rearEngines -> listOf(-(R + er * 1.15), R + er * 1.15).map { Triple(it, R * 0.45, L * 0.27) }
            d.engines == 4 -> listOf(-0.64, -0.36, 0.36, 0.64).map { onWing(it, -er * 1.05) }
            d.highWing -> listOf(-0.32, 0.32).map { onWing(it, -er * 0.15) }
            else -> listOf(-0.34, 0.34).map { onWing(it, -er * 1.05) }
        }
        return Geom(half, rootChord, tipChord, wy, wz, tipY, tipZ, er, el, spots)
    }

    // ---------------------------------------------------------------- mesh helpers
    private class Part { val tris = ArrayList<DoubleArray>() } // each: 3 positions + colour + 3 normals (x,y,z ...)

    /** Builds a closed tube from [rings] (each ring a loop, same count). Smooth normals, flat caps. */
    private fun tube(out: ArrayList<Float>, rings: List<List<DoubleArray>>, colour: (Int, Int) -> FloatArray, capStart: Boolean = true, capEnd: Boolean = true,
                     capColour: FloatArray? = null) {
        val nr = rings.size; val ns = rings[0].size
        val tris = ArrayList<IntArray>() // indices into a flat vertex list (ring*ns + i)
        for (j in 0 until nr - 1) for (i in 0 until ns) {
            val i2 = (i + 1) % ns
            val a = j * ns + i; val b = j * ns + i2; val c = (j + 1) * ns + i2; val e = (j + 1) * ns + i
            tris += intArrayOf(a, b, c); tris += intArrayOf(a, c, e)
        }
        val pos = rings.flatten()
        // Signed volume (with caps as fans) decides the outward orientation of this part.
        fun cross(u: DoubleArray, v: DoubleArray) = doubleArrayOf(u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
        fun sub(u: DoubleArray, v: DoubleArray) = doubleArrayOf(u[0] - v[0], u[1] - v[1], u[2] - v[2])
        fun dot(u: DoubleArray, v: DoubleArray) = u[0] * v[0] + u[1] * v[1] + u[2] * v[2]
        fun centre(r: List<DoubleArray>) = doubleArrayOf(r.sumOf { it[0] } / r.size, r.sumOf { it[1] } / r.size, r.sumOf { it[2] } / r.size)
        var vol = 0.0
        for (t in tris) vol += dot(pos[t[0]], cross(pos[t[1]], pos[t[2]]))
        val c0 = centre(rings.first()); val c1 = centre(rings.last())
        if (capStart) for (i in 0 until ns) vol += dot(c0, cross(rings[0][(i + 1) % ns], rings[0][i]))
        if (capEnd) for (i in 0 until ns) vol += dot(c1, cross(rings[nr - 1][i], rings[nr - 1][(i + 1) % ns]))
        val flip = vol < 0
        // Smooth normals: accumulate area-weighted face normals per grid vertex.
        val nAcc = Array(pos.size) { DoubleArray(3) }
        for (t in tris) {
            val f = cross(sub(pos[t[1]], pos[t[0]]), sub(pos[t[2]], pos[t[0]]))
            for (k in t) { nAcc[k][0] += f[0]; nAcc[k][1] += f[1]; nAcc[k][2] += f[2] }
        }
        fun emit(p: DoubleArray, col: FloatArray, n: DoubleArray) {
            val l = sqrt(dot(n, n)).takeIf { it > 1e-12 } ?: 1.0
            val s = if (flip) -1.0 else 1.0
            out += p[0].toFloat(); out += p[1].toFloat(); out += p[2].toFloat()
            out += col[0]; out += col[1]; out += col[2]
            out += (s * n[0] / l).toFloat(); out += (s * n[1] / l).toFloat(); out += (s * n[2] / l).toFloat()
        }
        for (t in tris) {
            val order = if (flip) intArrayOf(t[0], t[2], t[1]) else t
            // Crease handling: across a sharp edge (trailing edge, nose tip) the averaged normal no longer
            // represents this face; use the face normal there (angle > ~55 degrees).
            val face = cross(sub(pos[t[1]], pos[t[0]]), sub(pos[t[2]], pos[t[0]]))
            val fl = sqrt(dot(face, face))
            for (k in order) {
                val n = nAcc[k]; val nl = sqrt(dot(n, n))
                val smooth = fl > 1e-12 && nl > 1e-12 && dot(n, face) / (nl * fl) > 0.57
                emit(pos[k], colour(k / ns, k % ns), if (smooth || fl <= 1e-12) n else face)
            }
        }
        fun cap(ring: List<DoubleArray>, c: DoubleArray, reverse: Boolean) {
            for (i in 0 until ns) {
                var a = ring[i]; var b = ring[(i + 1) % ns]
                if (reverse) { val t = a; a = b; b = t }
                var tri = arrayOf(c, a, b)
                if (flip) tri = arrayOf(c, b, a)
                val f = cross(sub(tri[1], tri[0]), sub(tri[2], tri[0]))
                // emit() applies the part's flip sign; f already comes from the final winding, so pre-cancel it.
                val nf = if (flip) doubleArrayOf(-f[0], -f[1], -f[2]) else f
                for (p in tri) emit(p, capColour ?: colour(0, i), nf)
            }
        }
        if (capStart) cap(rings[0], c0, true)
        if (capEnd) cap(rings[nr - 1], c1, false)
    }

    private fun p(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)

    /** Symmetric airfoil outline (chord along +z from the leading edge), [n] points, thickness ratio [t]. */
    private fun airfoil(n: Int, t: Double): List<Pair<Double, Double>> = (0 until n).map { i ->
        val a = 2 * PI * i / n
        val x = 0.5 - 0.5 * cos(a)                 // 0 (LE) .. 1 (TE) .. 0
        val yt = 5 * t * (0.2969 * sqrt(x) - 0.126 * x - 0.3516 * x * x + 0.2843 * x * x * x - 0.1036 * x * x * x * x)
        x to (if (i < n / 2) yt else -yt)
    }

    /** A lifting surface from root to tip sections. Each section: (le point, chord, thickness, axis: true = vertical fin). */
    private fun surface(out: ArrayList<Float>, sections: List<Triple<DoubleArray, Double, Double>>, vertical: Boolean, col: FloatArray, t: Double = 0.12) {
        val af = airfoil(16, t)
        val rings = sections.map { (le, chord, thick) ->
            af.map { (x, y) ->
                if (vertical) p(le[0] + y * chord * thick / t, le[1], le[2] + x * chord)
                else p(le[0], le[1] + y * chord * thick / t, le[2] + x * chord)
            }
        }
        tube(out, rings, { _, _ -> col })
    }

    private fun cylinder(out: ArrayList<Float>, cx: Double, cy: Double, z0: Double, z1: Double, r0: Double, r1: Double, n: Int, col: FloatArray, capCol: FloatArray) {
        val rings = listOf(z0 to r0, (z0 + (z1 - z0) * 0.15) to r0 * 1.04, (z0 + (z1 - z0) * 0.7) to (r0 + r1) / 2, z1 to r1).map { (z, r) ->
            (0 until n).map { i -> val a = 2 * PI * i / n; p(cx + r * cos(a), cy + r * sin(a), z) }
        }
        tube(out, rings, { _, _ -> col }, capColour = capCol)
    }

    /** Wheel / strut along the x axis (axle). */
    private fun wheel(out: ArrayList<Float>, cx: Double, cy: Double, cz: Double, r: Double, w: Double) {
        val n = 12
        val rings = listOf(-w / 2 to r * 0.85, -w / 2 * 0.8 to r, w / 2 * 0.8 to r, w / 2 to r * 0.85).map { (x, rr) ->
            (0 until n).map { i -> val a = 2 * PI * i / n; p(cx + x, cy + rr * sin(a), cz + rr * cos(a)) }
        }
        tube(out, rings, { _, _ -> tyre }, capColour = metal)
    }

    private fun strut(out: ArrayList<Float>, x: Double, yTop: Double, yBot: Double, z: Double, r: Double) {
        val n = 8
        val rings = listOf(yTop, yBot).map { y -> (0 until n).map { i -> val a = 2 * PI * i / n; p(x + r * cos(a), y, z + r * sin(a)) } }
        tube(out, rings, { _, _ -> metal })
    }

    // ---------------------------------------------------------------- the aircraft
    fun build(s: SpotView.Shape, gearDown: Boolean = false): FloatArray {
        val d = dims(s); val g = geom(d)
        val out = ArrayList<Float>(120_000)
        val L = d.len; val R = d.r

        // Fuselage: lathe with an ogive nose, parallel cabin and a tapered, upswept tail cone.
        val seg = 28
        val stations = listOf(
            -0.500 to 0.02, -0.492 to 0.30, -0.480 to 0.50, -0.462 to 0.68, -0.440 to 0.81, -0.410 to 0.91,
            -0.370 to 0.97, -0.330 to 1.0, 0.200 to 1.0, 0.270 to 0.93, 0.340 to 0.78, 0.410 to 0.56, 0.470 to 0.32, 0.500 to 0.10
        )
        val rings = stations.map { (t, k) ->
            val z = t * L; val lift = if (t > 0.2) ((t - 0.2) / 0.3) * R * 0.6 else 0.0
            (0 until seg).map { i -> val a = 2 * PI * i / seg; p(R * k * cos(a), R * k * sin(a) * 1.04 + lift, z) }
        }
        tube(out, rings, { j, i ->
            val a = 2 * PI * i / seg; val sn = sin(a); val cs = cos(a)
            when {
                // Windshield band: upper front quarter of the nose stations.
                j in 3..4 && sn > 0.25 && abs(cs) < 0.85 -> glass
                sn < -0.55 -> belly
                else -> white
            }
        }, capStart = true, capEnd = true, capColour = grey)

        // Wings: airfoil sections root -> kink -> tip, swept and with dihedral.
        val sw = Math.toRadians(d.sweep)
        for (side in intArrayOf(-1, 1)) {
            val root = Triple(p(side * R * 0.6, g.wy, g.wz - g.rootChord / 2), g.rootChord, 0.14)
            val kinkF = 0.35
            val kink = Triple(p(side * g.half * kinkF, g.wy + (g.tipY - g.wy) * kinkF, g.wz - g.rootChord / 2 + g.half * kinkF * tan(sw) + g.rootChord * 0.12),
                g.rootChord * 0.62, 0.12)
            val tip = Triple(p(side * g.half, g.tipY, g.tipZ - g.tipChord / 2), g.tipChord, 0.10)
            surface(out, listOf(root, kink, tip), vertical = false, col = grey)
            if (d.winglets) {
                val wl = R * 1.0
                val base = Triple(p(side * g.half * 0.995, g.tipY, g.tipZ - g.tipChord / 2), g.tipChord, 0.10)
                val top = Triple(p(side * (g.half + R * 0.15), g.tipY + wl, g.tipZ - g.tipChord / 2 + wl * 0.6), g.tipChord * 0.45, 0.10)
                // Winglet: a short vertical-ish surface (sections stacked in y).
                val af = airfoil(12, 0.10)
                val wRings = listOf(base, top).map { (le, chord, _) -> af.map { (x, y) -> p(le[0] + y * chord * 0.6, le[1], le[2] + x * chord) } }
                tube(out, wRings, { _, _ -> tail })
            }
        }

        // Horizontal stabilisers.
        val hsHalf = d.span * 0.18; val hsChord = g.rootChord * 0.55; val tz = L * 0.40
        val hy = if (d.tTail) R * 0.8 + R * 3.1 else R * 0.45
        for (side in intArrayOf(-1, 1)) {
            surface(out, listOf(
                Triple(p(side * (if (d.tTail) 0.0 else R * 0.4), hy, tz - hsChord * 0.2), hsChord, 0.10),
                Triple(p(side * hsHalf, hy + (if (d.tTail) 0.0 else 0.25), tz + hsChord * 0.45), hsChord * 0.4, 0.09)
            ), vertical = false, col = grey)
        }
        // Vertical fin + rudder (tail colour), sections stacked in y.
        val finH = R * 3.3; val finChord = g.rootChord * 0.85
        run {
            val af = airfoil(14, 0.11)
            val secs = listOf(
                Triple(R * 0.6, tz - finChord * 0.55, finChord),
                Triple(R * 0.6 + finH * 0.5, tz - finChord * 0.2, finChord * 0.72),
                Triple(R * 0.6 + finH, tz + finChord * 0.15, finChord * 0.45)
            )
            val fRings = secs.map { (y, le, chord) -> af.map { (x, t) -> p(t * chord * 0.9, y, le + x * chord) } }
            tube(out, fRings, { _, _ -> tail })
        }

        // Engines: nacelles with a dark intake and exhaust, pylons, props on turboprops.
        g.engineSpots.forEach { (x, y, z) ->
            cylinder(out, x, y, z - g.el / 2, z + g.el / 2, g.er, g.er * 0.72, 18, metal, dark)
            // Pylon: a thin vertical surface between nacelle and wing/fuselage.
            if (!d.rearEngines) {
                val af = airfoil(10, 0.12)
                val top = y + g.er * (if (d.highWing) 0.4 else 1.25)
                val pRings = listOf(y + g.er * 0.6, top).map { yy -> af.map { (xx, t) -> p(x + t * g.el * 0.25, yy, z - g.el * 0.15 + xx * g.el * 0.8) } }
                tube(out, pRings, { _, _ -> grey })
            } else {
                val af = airfoil(10, 0.12)
                val inner = if (x < 0) -R * 0.85 else R * 0.85
                val pRings = listOf(x * 0.7, inner).map { xx -> af.map { (zz, t) -> p(xx, y + t * g.el * 0.25, z - g.el * 0.1 + zz * g.el * 0.6) } }
                tube(out, pRings, { _, _ -> grey })
            }
            if (d.props) {
                // Spinner + a translucent-looking dark disc (two thin crossed blades).
                cylinder(out, x, y, z - g.el / 2 - R * 0.5, z - g.el / 2, 0.05, g.er * 0.6, 12, white, white)
                val pr = R * 1.35; val bz = z - g.el / 2 - R * 0.25
                for (k in 0 until 3) {
                    val a = 2 * PI * k / 3 + 0.3
                    val bl = listOf(0.15, pr).map { rr ->
                        val cx = x + rr * cos(a); val cy = y + rr * sin(a)
                        (0 until 6).map { i -> val b = 2 * PI * i / 6; p(cx + 0.06 * cos(b) * -sin(a) * 2, cy + 0.06 * cos(b) * cos(a) * 2, bz + 0.05 * sin(b)) }
                    }
                    tube(out, bl, { _, _ -> dark })
                }
            }
        }

        // Landing gear (only when down): nose gear + two (or four on wide/quad) main bogies.
        if (gearDown) {
            val wheelR = R * 0.32; val ground = -gearDepth(s)
            val noseZ = -L * 0.40
            strut(out, 0.0, -R * 0.9, ground + wheelR, noseZ, R * 0.06)
            wheel(out, -wheelR * 0.45, ground + wheelR, noseZ, wheelR * 0.8, wheelR * 0.5)
            wheel(out, wheelR * 0.45, ground + wheelR, noseZ, wheelR * 0.8, wheelR * 0.5)
            val mainZ = g.wz + g.rootChord * 0.55
            val mainX = if (d.highWing) R * 0.9 else R * 1.1 + d.span * 0.04
            val axles = if (s == SpotView.Shape.WIDE || s == SpotView.Shape.QUAD) listOf(-wheelR * 1.1, wheelR * 1.1) else listOf(0.0)
            for (side in intArrayOf(-1, 1)) {
                val x = side * mainX
                strut(out, x, if (d.highWing) -R * 0.4 else g.wy, ground + wheelR, mainZ, R * 0.08)
                for (dz in axles) {
                    wheel(out, x - wheelR * 0.55, ground + wheelR, mainZ + dz, wheelR, wheelR * 0.6)
                    wheel(out, x + wheelR * 0.55, ground + wheelR, mainZ + dz, wheelR, wheelR * 0.6)
                }
            }
        }
        return out.toFloatArray()
    }

    /** Height of the wheels below the body origin when the gear is down (metres). */
    fun gearDepth(s: SpotView.Shape): Double { val r = dims(s).r; return r * 1.04 + r * 0.62 }
}
