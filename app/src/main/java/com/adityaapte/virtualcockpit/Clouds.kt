package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sky objects from Grok's assets2 sky kit (CC0), fetched on demand: clouds placed from the nearest route
 * airport's METAR (FEW/SCT/BKN/OVC layers, CB and TCU, fog), a fair-weather cumulus layer when no METAR is
 * saved, nothing for CAVOK/SKC/NSC/CLR; and the moon in its real place and phase at night.
 */
object CloudWx {
    class Layer(val type: String, val baseFt: Int, val oktas: Double)

    /** Cloud layers in a METAR, or null when it says nothing about cloud. Empty = clear sky. */
    fun parse(metar: String): List<Layer>? {
        val toks = metar.uppercase().split(Regex("\\s+"))
        if (toks.any { it == "CAVOK" || it == "SKC" || it == "NSC" || it == "CLR" || it == "NCD" }) return emptyList()
        val out = ArrayList<Layer>()
        for (t in toks) {
            val m = Regex("^(FEW|SCT|BKN|OVC)(\\d{3})(CB|TCU)?$").find(t) ?: continue
            val (cov, base, kind) = m.destructured
            val ft = base.toInt() * 100
            val ok = when (cov) { "FEW" -> 1.5; "SCT" -> 3.5; "BKN" -> 6.0; else -> 8.0 }
            val type = when {
                kind == "CB" -> "cumulonimbus"
                kind == "TCU" -> "towering_cumulus"
                ft >= 20_000 -> "cirrus"
                ft >= 6_500 -> "altostratus"
                cov == "OVC" && ft < 2_000 -> "stratus"
                cov == "BKN" || cov == "OVC" -> "stratocumulus"
                else -> "cumulus"
            }
            out += Layer(type, ft, ok)
        }
        if (toks.any { it == "FG" || it == "BCFG" || it == "MIFG" }) out += Layer("fog_bank", 0, 4.0)
        return if (out.isEmpty() && toks.none { Regex("^VV\\d{3}$").matches(it) }) null else out
    }

    /** No METAR saved: a few fair-weather cumulus at 3,000 ft. */
    val FAIR = listOf(Layer("cumulus", 3_000, 2.0))
}

class CloudLayer(private val ctx: Context) {
    private class Sprite(val x: Float, val y: Float, val w: Float, val h: Float)
    private class Atlas(val w: Int, val h: Int, val sprites: List<Pair<Sprite, Pair<FloatArray, Float>>>)  // rect px, (world w,h), base_v
    private val worker = Executors.newSingleThreadExecutor()
    fun release() { worker.shutdownNow() }
    private val loading = AtomicBoolean(false)
    @Volatile private var decoded: Map<String, Pair<Bitmap, Atlas>>? = null
    private val tex = HashMap<String, Int>()
    private var atlases: Map<String, Atlas> = emptyMap()
    @Volatile private var meta: JSONObject? = null
    private var moonTex = 0
    /** True once the moon texture is on the GPU (the renderer then skips its own Moon point). */
    val hasMoon: Boolean get() = moonTex != 0
    @Volatile private var moonBmp: Bitmap? = null
    private var prog = 0
    private var vbo = 0
    @Volatile var layers: List<CloudWx.Layer> = CloudWx.FAIR
    /** Station elevation (m) the METAR's bases are above; null = the ground under each cloud. */
    @Volatile var stationElevM: Double? = null

    fun glInit() { prog = 0; vbo = 0; tex.clear(); atlases = emptyMap(); decoded = null; moonTex = 0; loading.set(false) }

    private fun request(types: Set<String>, night: Boolean) {
        val need = types.filter { it !in atlases } + (if (night && moonTex == 0) listOf("moon") else emptyList())
        if (need.isEmpty() || !loading.compareAndSet(false, true)) return
        worker.execute {
            try {
                val m = meta ?: Assets2.get(ctx, "assets/sky/clouds/clouds.json")?.readText()?.let { JSONObject(it).getJSONObject("atlases") }?.also { meta = it }
                val out = HashMap<String, Pair<Bitmap, Atlas>>()
                for (t in need) {
                    if (t == "moon") { moonBmp = Assets2.get(ctx, "assets/sky/moon_phases.png")?.let { BitmapFactory.decodeFile(it.path) }; continue }
                    val a = m?.optJSONObject(t) ?: continue
                    val f = Assets2.get(ctx, "assets/sky/clouds/${a.getString("file")}") ?: continue
                    val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 2 }) ?: continue
                    val sp = a.getJSONArray("sprites")
                    val list = (0 until sp.length()).map { i ->
                        val s = sp.getJSONObject(i); val ws = s.getJSONArray("world_size_m")
                        Sprite(s.getInt("x") / 2f, s.getInt("y") / 2f, s.getInt("w") / 2f, s.getInt("h") / 2f) to
                            (floatArrayOf(ws.getDouble(0).toFloat(), ws.getDouble(1).toFloat()) to s.getDouble("base_v").toFloat())
                    }
                    out[t] = bmp to Atlas(bmp.width, bmp.height, list)
                }
                decoded = out
            } catch (_: Throwable) { } finally { loading.set(false) }
        }
    }

    private fun upload() {
        decoded?.let { d ->
            val m = HashMap(atlases)
            for ((t, p) in d) {
                val id = IntArray(1); GLES30.glGenTextures(1, id, 0)
                up(id[0], p.first); tex[t] = id[0]; m[t] = p.second
            }
            atlases = m; decoded = null
        }
        moonBmp?.let { b -> val id = IntArray(1); GLES30.glGenTextures(1, id, 0); up(id[0], b); moonTex = id[0]; moonBmp = null }
    }

    private fun up(t: Int, b: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        b.recycle()
    }

    private fun hash(a: Int, b: Int, c: Int): Double {
        var h = a * 374761393 + b * 668265263 + c * 2147483647
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0x7fffffff) / 2147483647.0
    }

    /**
     * Draws the clouds around the aircraft (lat/lon, in the scene frame of lat0/lon0) and the moon, back to front,
     * premultiplied, no depth writes. [ground] gives terrain height (m) at a lat/lon.
     */
    fun draw(vp: FloatArray, eye: DoubleArray, lat: Double, lon: Double, lat0: Double, lon0: Double, ground: (Double, Double) -> Double?,
             sunElDeg: Double, light: Float, fogM: Float, fogCol: FloatArray) {
        val ls = layers
        request(ls.map { it.type }.toSet(), sunElDeg < 0)
        upload()
        if (prog == 0) prog = program()
        if (prog == 0) return
        val mx = 111_320.0 * cos(Math.toRadians(lat0)); val mz = 110_574.0
        // Quads: x y z u v a, two triangles each.
        val q = ArrayList<FloatArray>()
        val dists = ArrayList<Double>()
        val texOf = ArrayList<Int>()
        for ((li, l) in ls.withIndex()) {
            val a = atlases[l.type] ?: continue
            val t = tex[l.type] ?: continue
            // Cells of about the sprite's width, fixed to the Earth so clouds stay put as the aircraft moves.
            val cellM = (a.sprites[0].second.first[0] * if (l.type == "altostratus") 0.8f else 1.4f).toDouble().coerceIn(1200.0, 14_000.0)
            val radius = (if (l.type == "cumulonimbus") 60_000.0 else 25_000.0)
            val cLat = cellM / mz; val cLon = cellM / mx
            val i0 = floor((lat - radius / mz) / cLat).toInt(); val i1 = floor((lat + radius / mz) / cLat).toInt()
            val j0 = floor((lon - radius / mx) / cLon).toInt(); val j1 = floor((lon + radius / mx) / cLon).toInt()
            val p = (l.oktas / 8.0) * (if (l.type == "cumulonimbus") 0.15 else 1.0)
            val stEl = stationElevM
            for (i in i0..i1) for (j in j0..j1) {
                if (hash(i, j, li) > p) continue
                val la = (i + hash(i, j, li + 7)) * cLat; val lo = (j + hash(j, i, li + 13)) * cLon
                val x = ((lo - lon0) * mx).toFloat(); val z = (-(la - lat0) * mz).toFloat()
                val dx = x - eye[0]; val dz = z - eye[2]
                val d = hypot(dx, dz); if (d > radius) continue
                val (s, ws) = a.sprites[(hash(i, j, li + 3) * a.sprites.size).toInt().coerceAtMost(a.sprites.size - 1)]
                val vary = (0.8 + 0.5 * hash(i, j, li + 5)).toFloat()
                val w = ws.first[0] * vary; val h = ws.first[1] * vary; val baseV = ws.second
                val baseY = ((stEl ?: ground(la, lo) ?: 0.0) + l.baseFt * 0.3048).toFloat()
                val u0 = s.x / a.w; val u1 = (s.x + s.w) / a.w; val v0 = s.y / a.h; val v1 = (s.y + s.h) / a.h
                if (l.type == "altostratus") {
                    // A flat translucent sheet at the base height.
                    q += floatArrayOf(x - w / 2, baseY, z - h / 2, u0, v0, x + w / 2, baseY, z - h / 2, u1, v0,
                        x + w / 2, baseY, z + h / 2, u1, v1, x - w / 2, baseY, z + h / 2, u0, v1)
                } else {
                    // Upright billboard turned to the camera about the vertical, its base_v line on the cloud base.
                    val l2 = d.coerceAtLeast(1.0)
                    val rx = (-dz / l2).toFloat(); val rz = (dx / l2).toFloat()
                    val top = baseY + h * baseV; val bot = top - h
                    q += floatArrayOf(x - rx * w / 2, bot, z - rz * w / 2, u0, v1, x + rx * w / 2, bot, z + rz * w / 2, u1, v1,
                        x + rx * w / 2, top, z + rz * w / 2, u1, v0, x - rx * w / 2, top, z - rz * w / 2, u0, v0)
                }
                dists += sqrt(d * d + (baseY - eye[1]) * (baseY - eye[1])); texOf += t
                if (q.size >= 300) break
            }
        }
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uVP"), 1, false, vp, 0)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog, "uEye"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uFog"), fogM * 1.5f)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog, "uFogCol"), fogCol[0], fogCol[1], fogCol[2])
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uLight"), light.coerceAtLeast(0.12f))
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uTex"), 0)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        if (vbo == 0) { val b = IntArray(1); GLES30.glGenBuffers(1, b, 0); vbo = b[0] }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        for (k in q.indices.sortedByDescending { dists[it] }) {
            val v = q[k]
            val tri = floatArrayOf(*v.copyOfRange(0, 5), *v.copyOfRange(5, 10), *v.copyOfRange(10, 15), *v.copyOfRange(0, 5), *v.copyOfRange(10, 15), *v.copyOfRange(15, 20))
            drawTris(tri, texOf[k])
        }
        if (sunElDeg < 2 && moonTex != 0) drawMoon(eye, lat, lon)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawTris(v: FloatArray, t: Int) {
        val b = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, v.size * 4, b, GLES30.GL_STREAM_DRAW)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, v.size / 5)
    }

    /** The moon (low-precision ephemeris, about 0.3 deg) in its phase frame, 0.52 deg across, far away. */
    private fun drawMoon(eye: DoubleArray, lat: Double, lon: Double) {
        val jd = System.currentTimeMillis() / 86_400_000.0 + 2_440_587.5; val d = jd - 2_451_545.0
        fun r(x: Double) = Math.toRadians(x)
        val lm = 218.316 + 13.176396 * d; val mm = 134.963 + 13.064993 * d; val fm = 93.272 + 13.229350 * d
        val lam = r(lm + 6.289 * sin(r(mm))); val bet = r(5.128 * sin(r(fm))); val eps = r(23.439)
        val qx = cos(bet) * cos(lam); val qy = cos(eps) * cos(bet) * sin(lam) - sin(eps) * sin(bet); val qz = sin(eps) * cos(bet) * sin(lam) + cos(eps) * sin(bet)
        val th = r(((280.46061837 + 360.98564736629 * d + lon) % 360 + 360) % 360); val ph = r(lat)
        val e = doubleArrayOf(-sin(th), cos(th), 0.0)
        val u = doubleArrayOf(cos(ph) * cos(th), cos(ph) * sin(th), sin(ph))
        val n = doubleArrayOf(-sin(ph) * cos(th), -sin(ph) * sin(th), cos(ph))
        fun dot(a: DoubleArray) = a[0] * qx + a[1] * qy + a[2] * qz
        val wx = dot(e); val wy = dot(u); val wz = -dot(n)
        if (wy < -0.02) return
        // Phase frame from the Sun-Moon elongation (frame k covers k x 45 deg, 0 = new).
        val g = r(357.528 + 0.9856003 * d); val sunLon = 280.460 + 0.9856474 * d + 1.915 * sin(g)
        val elong = (((Math.toDegrees(lam) - sunLon) % 360) + 360) % 360
        val k = ((elong / 45.0).roundToInt()) % 8
        val dist = 15_000.0
        val cx = (eye[0] + wx * dist).toFloat(); val cy = (eye[1] + wy * dist).toFloat(); val cz = (eye[2] + wz * dist).toFloat()
        val half = (dist * Math.toRadians(0.52) / 2 * (512.0 / 480.0) * 3.0).toFloat()   // 3x real size: a few pixels otherwise
        val hl = hypot(wx, wz).coerceAtLeast(1e-6)
        val rx = (-wz / hl).toFloat(); val rz = (wx / hl).toFloat()
        // Up on the disc = perpendicular to the view direction and the right vector.
        val ux = (-wy * wx / hl).toFloat(); val uy = hl.toFloat(); val uz = (-wy * wz / hl).toFloat()
        val u0 = k / 8f; val u1 = (k + 1) / 8f
        val v = floatArrayOf(
            cx - rx * half - ux * half, cy - uy * half, cz - rz * half - uz * half, u0, 1f,
            cx + rx * half - ux * half, cy - uy * half, cz + rz * half - uz * half, u1, 1f,
            cx + rx * half + ux * half, cy + uy * half, cz + rz * half + uz * half, u1, 0f,
            cx - rx * half - ux * half, cy - uy * half, cz - rz * half - uz * half, u0, 1f,
            cx + rx * half + ux * half, cy + uy * half, cz + rz * half + uz * half, u1, 0f,
            cx - rx * half + ux * half, cy + uy * half, cz - rz * half + uz * half, u0, 0f,
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uFog"), 1e9f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uLight"), 1f)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        drawTris(v, moonTex)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun program(): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.e("Clouds", "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, VS)); GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, FS))
        GLES30.glBindAttribLocation(p, 0, "aPos"); GLES30.glBindAttribLocation(p, 1, "aUv")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { android.util.Log.e("Clouds", "link: " + GLES30.glGetProgramInfoLog(p)); return 0 }
        return p
    }

    private companion object {
        const val VS = """#version 300 es
in vec3 aPos; in vec2 aUv;
uniform mat4 uVP; uniform vec3 uEye;
out vec2 vUv; out float vDist;
void main() {
  vec2 d = aPos.xz - uEye.xz;
  vec3 p = vec3(aPos.x, aPos.y - dot(d, d) / 12742000.0, aPos.z);
  vUv = aUv; vDist = length(p - uEye);
  gl_Position = uVP * vec4(p, 1.0);
}"""
        // The PNGs hold premultiplied colour; Android premultiplies again on decode, so divide by a twice.
        const val FS = """#version 300 es
precision mediump float;
in vec2 vUv; in float vDist;
uniform sampler2D uTex; uniform float uFog; uniform vec3 uFogCol; uniform float uLight;
out vec4 o;
void main() {
  vec4 t = texture(uTex, vUv);
  if (t.a < 0.004) discard;
  vec3 c = clamp(t.rgb / max(t.a * t.a, 1e-3), 0.0, 1.0) * uLight;
  float f = clamp(1.0 - exp(-vDist / uFog), 0.0, 1.0);
  float a = t.a * (1.0 - f * 0.85);
  o = vec4(mix(c, uFogCol, f) * a, a);
}"""
    }
}
