package com.adityaapte.virtualcockpit.navmath

import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Hinged landing gear from `assets/models/aircraft_manifest.json` (Skunkworks, grok/aircraft-gear 0210265).
 * Each part's OBJ is modelled gear-down with its origin at its hinge; its body-frame pose at retraction
 * progress t (0 = down, 1 = up) is T(hinge_m) · R(axis, angle(t)), angle = piecewise-linear [keys], right-hand rule.
 */
object GearRig {
    class Part(val id: String, val file: String, val kind: String, val hinge: FloatArray, val axis: FloatArray, val keys: List<Pair<Double, Double>>)
    class Rig(val id: String, val body: String, val groundY: Double, val parts: List<Part>)

    /** The aircraft [id] from the manifest JSON, or null. */
    fun parse(json: String, id: String = "narrow"): Rig? = runCatching {
        val root = JSONObject(json)
        val list = root.getJSONArray("aircraft")
        val a = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.getString("id") == id } ?: return null
        fun vec(o: JSONObject, k: String) = o.getJSONArray(k).let { v -> FloatArray(3) { v.getDouble(it).toFloat() } }
        val ps = a.getJSONArray("parts")
        val parts = (0 until ps.length()).map { i ->
            val p = ps.getJSONObject(i)
            val ks = p.getJSONArray("keys")
            Part(p.getString("id"), p.getString("file"), p.optString("kind", "gear"), vec(p, "hinge_m"), vec(p, "axis"),
                (0 until ks.length()).map { k -> ks.getJSONArray(k).let { it.getDouble(0) to it.getDouble(1) } })
        }
        Rig(a.getString("id"), a.getString("body"), a.getDouble("ground_plane_y_gear_down"), parts)
    }.getOrNull()

    /** Part angle in degrees at progress [t] (clamped, linear between keys). */
    fun angle(keys: List<Pair<Double, Double>>, t: Double): Double {
        if (keys.isEmpty()) return 0.0
        if (t <= keys.first().first) return keys.first().second
        for (i in 1 until keys.size) {
            val (t1, a1) = keys[i]
            if (t <= t1) { val (t0, a0) = keys[i - 1]; return if (t1 <= t0) a1 else a0 + (a1 - a0) * (t - t0) / (t1 - t0) }
        }
        return keys.last().second
    }

    /** Column-major 4x4 (OpenGL order): T(hinge) · R(axis, angle(t)). */
    fun matrix(p: Part, t: Double): FloatArray {
        val a = Math.toRadians(angle(p.keys, t))
        var x = p.axis[0].toDouble(); var y = p.axis[1].toDouble(); var z = p.axis[2].toDouble()
        val l = sqrt(x * x + y * y + z * z).takeIf { it > 1e-9 } ?: 1.0
        x /= l; y /= l; z /= l
        val c = cos(a); val s = sin(a); val k = 1 - c
        // Rodrigues rotation, rows r0..r2; stored column-major.
        val r = doubleArrayOf(
            c + x * x * k, x * y * k - z * s, x * z * k + y * s,
            y * x * k + z * s, c + y * y * k, y * z * k - x * s,
            z * x * k - y * s, z * y * k + x * s, c + z * z * k,
        )
        return floatArrayOf(
            r[0].toFloat(), r[3].toFloat(), r[6].toFloat(), 0f,
            r[1].toFloat(), r[4].toFloat(), r[7].toFloat(), 0f,
            r[2].toFloat(), r[5].toFloat(), r[8].toFloat(), 0f,
            p.hinge[0], p.hinge[1], p.hinge[2], 1f,
        )
    }

    /** Body-frame position of a hinge-local point [v] for part [p] at progress [t]. */
    fun apply(p: Part, t: Double, v: FloatArray): FloatArray {
        val m = matrix(p, t)
        return FloatArray(3) { i -> m[i] * v[0] + m[4 + i] * v[1] + m[8 + i] * v[2] + m[12 + i] }
    }

    /** A 737 has no main-wheel doors (the generic rig follows the A320): hide them for B73x types. */
    fun hidden(p: Part, type: String?): Boolean = is737(type) && p.id.startsWith("door_main")

    /** ICAO 737 designators: B731..B739 and the MAX (B37M, B38M, B39M, B3XM). */
    fun is737(type: String?): Boolean = type?.uppercase()?.let { it.startsWith("B73") || Regex("B3[789X]M").matches(it) } == true
}
