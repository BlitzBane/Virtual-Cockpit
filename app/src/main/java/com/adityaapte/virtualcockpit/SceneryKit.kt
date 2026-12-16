package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import com.adityaapte.virtualcockpit.navmath.AirportMesh
import com.adityaapte.virtualcockpit.navmath.Glb
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The CC0 scenery kit bundled as assets/kit (glTF models + category atlases with night versions,
 * made with Blender by the Skunkworks/Grok asset studio, see SUMMARY.md on grok/assets). Decoded on a
 * worker ([decode]), uploaded and drawn on the GL thread. Missing or broken kit = [decode] returns
 * null and the airport falls back to procedural colours.
 */
class SceneryKit(private val ctx: Context) {
    class Asset(val id: String, val category: String, val lod0: String, val lod1: String, val origin: FloatArray)
    class Decoded(val bitmaps: Map<String, Bitmap>, val meshes: Map<String, Glb.Mesh>, val assets: Map<String, Asset>,
                  val rects: FloatArray, val tiles: FloatArray)

    companion object {
        /** Models placed from OSM data (control towers, windsocks) and from runway geometry (PAPI). */
        val MODELS = listOf("control_tower_a", "windsock", "papi_unit")
        /** Wall / roof texture regions, in the order the airport shader indexes them (uRect[i]). */
        val REGIONS = listOf(
            "airport" to "terminal_lower", "airport" to "glass_curtain", "airport" to "cladding_grey",
            "city" to "facade_commercial_ground", "city" to "facade_commercial",
            "city" to "facade_industrial_ground", "city" to "facade_industrial", "city" to "roof_membrane",
        )
        /** assets2 airport2 props placed at stands by AirportMesh.standProps. */
        val APRON = setOf("stand_stop_board", "gpu", "baggage_cart", "uld_dolly", "cone")
        private val ATLASES = listOf("airport", "airport_night", "city", "city_night", "airside", "airside_night")
        private const val LOD0_M = 500.0
        private const val MAX_M = 6000.0
    }

    fun decode(): Decoded? = runCatching {
        val am = ctx.assets
        val man = JSONObject(am.open("kit/manifest.json").bufferedReader().readText())
        val arr = man.getJSONArray("assets")
        val assets = HashMap<String, Asset>()
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val o = a.optJSONArray("design_origin_m")
            assets[a.getString("id")] = Asset(a.getString("id"), a.getString("category"),
                a.getJSONObject("lod0").getString("path"), a.getJSONObject("lod1").getString("path"),
                if (o != null && o.length() == 3) FloatArray(3) { o.getDouble(it).toFloat() } else FloatArray(3))
        }
        val meshes = HashMap<String, Glb.Mesh>()
        for (id in MODELS) {
            val a = assets[id] ?: continue
            meshes["$id/0"] = Glb.parse(am.open("kit/${a.lod0}").readBytes())
            meshes["$id/1"] = Glb.parse(am.open("kit/${a.lod1}").readBytes())
        }
        val rects = FloatArray(REGIONS.size * 4); val tiles = FloatArray(REGIONS.size * 2)
        val jsons = HashMap<String, JSONObject>()
        REGIONS.forEachIndexed { i, (cat, name) ->
            val j = jsons.getOrPut(cat) { JSONObject(am.open("kit/atlas/$cat.json").bufferedReader().readText()) }
            val r = j.getJSONObject("regions").getJSONObject(name)
            val uv = r.getJSONArray("uv"); val t = r.getJSONArray("tile_m")
            for (k in 0..3) rects[i * 4 + k] = uv.getDouble(k).toFloat()
            tiles[i * 2] = t.getDouble(0).toFloat(); tiles[i * 2 + 1] = t.getDouble(1).toFloat().coerceAtLeast(0.5f)
        }
        // Half resolution (1024 px): plenty for facades seen from a few hundred metres, a quarter of the memory.
        val opts = BitmapFactory.Options().apply { inSampleSize = 2; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmps = HashMap<String, Bitmap>()
        for (n in ATLASES) runCatching { am.open("kit/atlas/$n.png").use { BitmapFactory.decodeStream(it, null, opts) } }.getOrNull()?.let { bmps[n] = it }
        // Apron props from Grok's assets2 airport2 kit, downloaded on first use (not in the APK); offline = none.
        runCatching {
            val man2 = JSONObject((Assets2.get(ctx, "assets/kit/manifest.json") ?: return@runCatching).readText()).getJSONArray("assets")
            for (i in 0 until man2.length()) {
                val a = man2.getJSONObject(i)
                val id = a.getString("id")
                if (id !in APRON) continue
                val l0 = Assets2.get(ctx, "assets/kit/" + a.getJSONObject("lod0").getString("path")) ?: continue
                val l1 = Assets2.get(ctx, "assets/kit/" + a.getJSONObject("lod1").getString("path")) ?: continue
                val o = a.optJSONArray("design_origin_m")
                meshes["$id/0"] = Glb.parse(l0.readBytes()); meshes["$id/1"] = Glb.parse(l1.readBytes())
                assets[id] = Asset(id, "airport2", "", "", if (o != null && o.length() == 3) FloatArray(3) { o.getDouble(it).toFloat() } else FloatArray(3))
            }
            for (n in listOf("airport2", "airport2_night")) {
                Assets2.get(ctx, "assets/kit/atlas/$n.png")?.let { f -> BitmapFactory.decodeFile(f.path, opts)?.let { bmps[n] = it } }
            }
        }.onFailure { android.util.Log.w("SceneryKit", "airport2 props unavailable", it) }
        Decoded(bmps, meshes, assets, rects, tiles)
    }.onFailure { android.util.Log.w("SceneryKit", "kit unavailable", it) }.getOrNull()

    // ---------- GL thread ----------
    private class Gpu(val vbo: Int, val ibo: Int, val count: Int)
    private val tex = HashMap<String, Int>()
    private val gpu = HashMap<String, Gpu>()
    private var assets: Map<String, Asset> = emptyMap()
    private var black = 0
    private var prog = 0
    var rects = FloatArray(0); private set
    var tiles = FloatArray(0); private set
    /** True once the kit is on the GPU (textures for walls, models for props). */
    var ready = false; private set

    fun glInit() {
        tex.clear(); gpu.clear(); ready = false; black = 0
        prog = program(VS, FS)
    }

    fun upload(d: Decoded) {
        for ((n, b) in d.bitmaps) {
            val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            tex[n] = t[0]
            b.recycle()
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        for ((k, m) in d.meshes) {
            val ids = IntArray(2); GLES30.glGenBuffers(2, ids, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.verts.size * 4, fb(m.verts), GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
            val ib = ByteBuffer.allocateDirect(m.idx.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(m.idx); position(0) }
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.idx.size * 4, ib, GLES30.GL_STATIC_DRAW)
            gpu[k] = Gpu(ids[0], ids[1], m.idx.size)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        assets = d.assets; rects = d.rects; tiles = d.tiles
        ready = tex.containsKey("airport") && tex.containsKey("city")
    }

    /** Texture of an atlas by name, or a 1x1 black one (a missing night atlas = nothing lit). */
    fun texture(name: String): Int = tex[name] ?: blackTex()

    private fun blackTex(): Int {
        if (black != 0) return black
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
            ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()))
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        black = t[0]
        return black
    }

    private val model = FloatArray(16)

    /** Kit models at their props: LOD0 within 500 m of the camera, LOD1 to 6 km, nothing beyond. */
    fun drawProps(props: List<AirportMesh.Prop>, vp: FloatArray, eye: DoubleArray, fogM: Float, fogCol: FloatArray,
                  light: Float, sun: FloatArray, sunCol: FloatArray, nightK: Float) {
        if (!ready || prog == 0 || props.isEmpty()) return
        GLES30.glUseProgram(prog)
        fun u(n: String) = GLES30.glGetUniformLocation(prog, n)
        GLES30.glUniformMatrix4fv(u("uVP"), 1, false, vp, 0)
        GLES30.glUniform3f(u("uEye"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
        GLES30.glUniform1f(u("uFog"), fogM)
        GLES30.glUniform3f(u("uFogCol"), fogCol[0], fogCol[1], fogCol[2])
        GLES30.glUniform1f(u("uLight"), light)
        GLES30.glUniform3f(u("uSun"), sun[0], sun[1], sun[2])
        GLES30.glUniform3f(u("uSunCol"), sunCol[0], sunCol[1], sunCol[2])
        GLES30.glUniform1f(u("uNight"), nightK)
        GLES30.glUniform1i(u("uTex"), 0); GLES30.glUniform1i(u("uNightTex"), 1)
        val uModel = u("uModel")
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1); GLES30.glEnableVertexAttribArray(2)
        var boundCat = ""
        for (p in props) {
            val a = assets[p.id] ?: continue
            val dx = p.x - eye[0]; val dy = p.y - eye[1]; val dz = p.z - eye[2]
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d > MAX_M) continue
            val g = gpu["${p.id}/${if (d < LOD0_M) 0 else 1}"] ?: continue
            if (a.category != boundCat) {
                boundCat = a.category
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture("${a.category}_night"))
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture(a.category))
            }
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
            Matrix.rotateM(model, 0, p.yawDeg.toFloat(), 0f, 1f, 0f)
            Matrix.translateM(model, 0, -a.origin[0], -a.origin[1], -a.origin[2])
            GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, g.vbo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 0)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 12)
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 24)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, g.count, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glDisableVertexAttribArray(1); GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    /**
     * PAPI lamps as light sprites, red or white per unit from the camera's elevation angle over the unit
     * against its setting angle (the real optics: white above, red below). Only from in front of the unit.
     */
    fun papiLights(props: List<AirportMesh.Prop>, eye: DoubleArray, cam: DoubleArray, nightK: Float): FloatArray {
        val out = ArrayList<Float>()
        for (p in props) {
            val white = AirportMesh.papiWhite(p, eye[0], eye[1], eye[2]) ?: continue
            // Real PAPI lamps read from miles out: at least ~1 % of the camera distance (about 10 px), else 2.5 m.
            val dc = sqrt((cam[0] - p.x) * (cam[0] - p.x) + (cam[1] - p.y) * (cam[1] - p.y) + (cam[2] - p.z) * (cam[2] - p.z))
            out += (p.x + p.fx * 0.6).toFloat(); out += (p.y + 0.5).toFloat(); out += (p.z + p.fz * 0.6).toFloat()
            out += 1f; out += if (white) 1f else 0.1f; out += if (white) 0.95f else 0.06f
            out += 1f; out += maxOf(2.5, dc * 0.01).toFloat() + 2.0f * nightK
        }
        return out.toFloatArray()
    }

    private fun fb(a: FloatArray) = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.e("SceneryKit", "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, vs)); GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { android.util.Log.e("SceneryKit", "link: " + GLES30.glGetProgramInfoLog(p)); return 0 }
        return p
    }
}

private const val VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNrm;
layout(location = 2) in vec2 aUv;
uniform mat4 uVP; uniform mat4 uModel; uniform vec3 uEye;
out vec3 vN; out vec2 vUv; out float vDist;
void main() {
  vec4 w = uModel * vec4(aPos, 1.0);
  vec2 d = w.xz - uEye.xz;
  w.y -= dot(d, d) / 12742000.0;
  vN = mat3(uModel) * aNrm; vUv = aUv; vDist = length(w.xyz - uEye);
  gl_Position = uVP * w;
}"""

private const val FS = """#version 300 es
precision mediump float;
in vec3 vN; in vec2 vUv; in float vDist;
uniform sampler2D uTex; uniform sampler2D uNightTex;
uniform float uFog; uniform vec3 uFogCol; uniform float uLight; uniform vec3 uSun; uniform vec3 uSunCol; uniform float uNight;
out vec4 o;
void main() {
  vec4 t = texture(uTex, vUv);
  if (t.a < 0.5) discard;
  vec3 n = normalize(vN);
  if (!gl_FrontFacing) n = -n;
  float diff = max(dot(n, normalize(uSun)), 0.0);
  vec3 c = t.rgb * (vec3(0.52 + 0.12 * n.y) + uSunCol * diff * 0.6) * uLight + texture(uNightTex, vUv).rgb * uNight;
  float f = clamp(1.0 - exp(-vDist / uFog), 0.0, 1.0);
  o = vec4(mix(c, uFogCol, f), 1.0);
}"""
