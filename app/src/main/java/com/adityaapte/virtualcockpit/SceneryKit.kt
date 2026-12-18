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
    class Asset(val id: String, val category: String, val lod0: String, val lod1: String, val origin: FloatArray,
                val attach: Map<String, FloatArray> = emptyMap(), val heightM: Double = 10.0)
    class Decoded(val bitmaps: Map<String, Bitmap>, val meshes: Map<String, Glb.Mesh>, val assets: Map<String, Asset>,
                  val rects: FloatArray, val tiles: FloatArray)

    companion object {
        /** Models placed from OSM data (control towers, windsocks) and from runway geometry (PAPI). */
        /** Every kit model the scene places (bundled kit + Grok's assets2 airport2 and landmark kits). */
        val MODELS = listOf(
            "control_tower_a", "control_tower_b", "windsock", "papi_unit", "ils_localizer_array", "atc_radar_dome", "fuel_farm_tank",
            "hangar_large", "hangar_small", "cargo_shed", "tree_broadleaf", "tree_conifer", "tree_palm", "tree_shrub",
            "bus", "fuel_truck", "stairs_truck", "tug", "approach_light",
            "jb2_rotunda", "jb2_tunnel_outer", "jb2_tunnel_inner", "jb2_cab", "jb2_bogie", "jb2_column_sleeve",
            "als_light_bar", "stand_stop_board", "stand_number_sign", "twy_sign_1", "twy_sign_2", "twy_sign_3", "twy_sign_4",
            "baggage_cart", "uld_ld3", "uld_dolly", "chocks", "cone", "gpu", "belt_loader", "catering_truck",
            "stadium_small", "stadium_large", "bridge_cable_stay_span", "bridge_truss_span", "dam_wall_segment", "worship_dome",
            "worship_spire", "worship_tiered_roof", "monument_tower", "container_crane", "container_crane_boom", "container_stack",
            "power_plant_hall", "cooling_tower", "chimney", "wind_turbine_tower_nacelle", "wind_turbine_rotor", "water_tower",
            "oil_tank", "lighthouse",
        )
        /** Categories that come from Grok's assets2 (downloaded, not in the APK). */
        private val REMOTE = setOf("airport2", "landmark")
        private val REMOTE_ATLASES = listOf("airport2", "airport2_night", "landmark", "landmark_night")
        /** Wall / roof texture regions, in the order the airport shader indexes them (uRect[i]). */
        val REGIONS = listOf(
            "airport" to "terminal_lower", "airport" to "glass_curtain", "airport" to "cladding_grey",
            "city" to "facade_commercial_ground", "city" to "facade_commercial",
            "city" to "facade_industrial_ground", "city" to "facade_industrial", "city" to "roof_membrane",
        )
        private val ATLASES = listOf("airport", "airport_night", "city", "city_night", "airside", "airside_night", "nature")
        private const val LOD0_M = 500.0
        private val LM_IDS = setOf("chimney", "wind_turbine_tower_nacelle", "cooling_tower", "water_tower", "lighthouse", "oil_tank")
        /** Trees are drawn within this range of the camera, the set refreshed every [TREE_STEP_M] of movement. */
        private const val TREE_M = 2500.0
        private const val TREE_STEP_M = 150.0
        private const val MAX_M = 6000.0
        /** Landmarks stay visible much further (towers, cooling towers, turbines are seen from cruise). */
        private const val MAX_LANDMARK_M = 40_000.0
    }

    fun decode(): Decoded? = runCatching {
        val am = ctx.assets
        val assets = HashMap<String, Asset>()
        fun read(arr: org.json.JSONArray) {
            for (i in 0 until arr.length()) {
                val a = arr.getJSONObject(i)
                val o = a.optJSONArray("design_origin_m")
                val att = HashMap<String, FloatArray>()
                a.optJSONObject("attach_points_m")?.let { ap -> ap.keys().forEach { k -> ap.optJSONArray(k)?.takeIf { it.length() == 3 }?.let { v -> att[k] = FloatArray(3) { v.getDouble(it).toFloat() } } } }
                assets[a.getString("id")] = Asset(a.getString("id"), a.getString("category"),
                    a.getJSONObject("lod0").getString("path"), a.getJSONObject("lod1").getString("path"),
                    if (o != null && o.length() == 3) FloatArray(3) { o.getDouble(it).toFloat() } else FloatArray(3), att,
                    a.optDouble("height_m", 10.0))
            }
        }
        read(JSONObject(am.open("kit/manifest.json").bufferedReader().readText()).getJSONArray("assets"))
        // Grok's assets2 kit (airport2 props, landmarks): manifest v2, models and atlases downloaded on first use.
        val v2 = runCatching { Assets2.get(ctx, "assets/kit/manifest.json")?.readText()?.let { JSONObject(it) } }.getOrNull()
        v2?.let { read(it.getJSONArray("assets")) }
        val meshes = HashMap<String, Glb.Mesh>()
        for (id in MODELS) {
            val a = assets[id] ?: continue
            runCatching {
                fun bytes(path: String) = if (a.category in REMOTE) Assets2.get(ctx, "assets/kit/$path")?.readBytes() else am.open("kit/$path").readBytes()
                val b0 = bytes(a.lod0) ?: return@runCatching; val b1 = bytes(a.lod1) ?: return@runCatching
                meshes["$id/0"] = Glb.parse(b0); meshes["$id/1"] = Glb.parse(b1)
            }.onFailure { android.util.Log.w("SceneryKit", "model $id", it) }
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
        if (v2 != null) for (n in REMOTE_ATLASES) runCatching {
            Assets2.get(ctx, "assets/kit/atlas/$n.png")?.let { f -> BitmapFactory.decodeFile(f.path, opts) }
        }.getOrNull()?.let { bmps[n] = it }
        // Sign font (full resolution: glyphs are small) for taxiway sign faces.
        if (v2 != null) runCatching {
            val g = Assets2.get(ctx, "assets/kit/atlas/sign_font.json")?.readText()
            val img = Assets2.get(ctx, "assets/kit/atlas/sign_font.png")
            if (g != null && img != null) { signFont = JSONObject(g); signFontBmp = BitmapFactory.decodeFile(img.path) }
        }
        Decoded(bmps, meshes, assets, rects, tiles)
    }.onFailure { android.util.Log.w("SceneryKit", "kit unavailable", it) }.getOrNull()

    /** Sign faces of one airport build: their text atlas and quads (front and back of each face). */
    class Signs(val bmp: Bitmap, val mesh: Glb.Mesh)

    /**
     * Renders every sign legend into one atlas (cells of the assets2 sign font, ICAO scheme colours, 56 px tall,
     * each slot as wide as its face's aspect) and builds the face quads in scene metres. Null without the font.
     */
    fun buildSigns(faces: List<AirportMesh.SignFace>): Signs? {
        val font = signFont ?: return null; val src = signFontBmp ?: return null
        if (faces.isEmpty()) return null
        val cellH = 56; val atlasW = 2048
        val slots = ArrayList<IntArray>()
        var cx = 0; var cy = 0
        for (f in faces) {
            val w = (cellH * f.w / f.h).toInt().coerceIn(cellH, atlasW)
            if (cx + w > atlasW) { cx = 0; cy += cellH + 2 }
            if (cy + cellH > atlasW) break
            slots += intArrayOf(cx, cy, w); cx += w + 2
        }
        if (slots.isEmpty()) return null
        var atlasH = 64; while (atlasH < cy + cellH) atlasH *= 2
        val bmp = Bitmap.createBitmap(atlasW, atlasH, Bitmap.Config.RGB_565)
        val cv = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        val fill = android.graphics.Paint()
        val schemes = font.getJSONObject("schemes")
        val verts = ArrayList<Float>(); val idx = ArrayList<Int>()
        slots.forEachIndexed { i, (sx, sy, sw) ->
            val f = faces[i]
            val sc = schemes.optJSONObject(f.scheme) ?: schemes.getJSONObject("location")
            val bg = sc.getJSONArray("bg")
            fill.color = android.graphics.Color.rgb(bg.getInt(0), bg.getInt(1), bg.getInt(2))
            cv.drawRect(sx.toFloat(), sy.toFloat(), (sx + sw).toFloat(), (sy + cellH).toFloat(), fill)
            val gl = sc.getJSONObject("glyphs")
            val chars = f.text.map { it.toString() }.filter { gl.has(it) || it == " " }
            val adv = chars.sumOf { c -> gl.optJSONObject(c)?.getInt("advance") ?: 60 }.coerceAtLeast(1)
            val k = minOf(cellH * 0.95 / 160.0, sw * 0.9 / adv)
            var x = sx + (sw - adv * k) / 2; val y0 = sy + (cellH - 160 * k) / 2
            for (c in chars) {
                val g = gl.optJSONObject(c)
                if (g != null) {
                    cv.drawBitmap(src, android.graphics.Rect(g.getInt("x"), g.getInt("y"), g.getInt("x") + g.getInt("w"), g.getInt("y") + g.getInt("h")),
                        android.graphics.RectF(x.toFloat(), y0.toFloat(), (x + g.getInt("w") * k).toFloat(), (y0 + g.getInt("h") * k).toFloat()), paint)
                }
                x += (g?.getInt("advance") ?: 60) * k
            }
            // Quads: front along the face normal n = (sin yaw, 0, cos yaw); a viewer's right there is (cos yaw, 0, -sin yaw).
            val yr = Math.toRadians(f.yawDeg); val nx = kotlin.math.sin(yr); val nz = kotlin.math.cos(yr)
            val rx = nz; val rz = -nx
            val u0 = sx.toFloat() / atlasW; val u1 = (sx + sw).toFloat() / atlasW
            val v0 = sy.toFloat() / atlasH; val v1 = (sy + cellH).toFloat() / atlasH
            for (side in listOf(1.0, -1.0)) {
                val ox = f.x + nx * f.inset * side; val oz = f.z + nz * f.inset * side
                val base = verts.size / Glb.STRIDE
                // Corners left-bottom, right-bottom, right-top, left-top as the viewer on that side sees them.
                for ((a, b, uv) in listOf(Triple(-1.0, -1.0, u0 to v1), Triple(1.0, -1.0, u1 to v1), Triple(1.0, 1.0, u1 to v0), Triple(-1.0, 1.0, u0 to v0))) {
                    val px = ox + rx * a * side * f.w / 2; val pz = oz + rz * a * side * f.w / 2; val py = f.y + b * f.h / 2
                    verts += px.toFloat(); verts += py.toFloat(); verts += pz.toFloat()
                    verts += (nx * side).toFloat(); verts += 0f; verts += (nz * side).toFloat()
                    verts += uv.first; verts += uv.second
                }
                idx += listOf(base, base + 1, base + 2, base, base + 2, base + 3)
            }
        }
        return Signs(bmp, Glb.Mesh(verts.toFloatArray(), idx.toIntArray(), null, FloatArray(3), FloatArray(3)))
    }

    private var signTex = 0
    private var signGpu: Gpu? = null

    /** GL thread: replaces the drawn sign faces. */
    fun uploadSigns(s: Signs?) {
        signGpu?.let { GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0) }; signGpu = null
        if (s == null) return
        if (signTex == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); signTex = t[0] }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, signTex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, s.bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        s.bmp.recycle()
        val ids = IntArray(2); GLES30.glGenBuffers(2, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, s.mesh.verts.size * 4, fb(s.mesh.verts), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        val ib = ByteBuffer.allocateDirect(s.mesh.idx.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(s.mesh.idx); position(0) }
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, s.mesh.idx.size * 4, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        signGpu = Gpu(ids[0], ids[1], s.mesh.idx.size)
    }

    /** Sign glyph atlas (assets2 sign_font): {schemes: {mandatory|location|direction: {char: {x,y,w,h,advance}}}}. */
    @Volatile var signFont: JSONObject? = null; private set
    @Volatile var signFontBmp: Bitmap? = null; private set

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
        tex.clear(); gpu.clear(); ready = false; black = 0; signTex = 0; signGpu = null; treeInst.clear()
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
    private var lmLogMs = 0L

    /**
     * One instance buffer per tree species: x, y, z, yaw (rad), scale per tree. [all] is every tree of the species;
     * the buffer holds only those within [TREE_M] of the camera, refreshed when it has moved (TOWER jank, build 285).
     */
    private class Inst(val id: String, val vbo: Int, val all: FloatArray, var count: Int = 0)
    private val treeInst = ArrayList<Inst>()
    private var treeEye = doubleArrayOf(Double.NaN, 0.0, 0.0)
    val hasTrees get() = treeInst.isNotEmpty()

    /** Trees of an airport build, replacing the previous ones (GL thread). */
    fun uploadTrees(trees: List<AirportMesh.Prop>) {
        for (t in treeInst) GLES30.glDeleteBuffers(1, intArrayOf(t.vbo), 0)
        treeInst.clear()
        for ((id, list) in trees.groupBy { it.id }) {
            val a = FloatArray(list.size * 5)
            list.forEachIndexed { i, p ->
                a[i * 5] = p.x.toFloat(); a[i * 5 + 1] = p.y.toFloat(); a[i * 5 + 2] = p.z.toFloat()
                a[i * 5 + 3] = Math.toRadians(p.yawDeg).toFloat(); a[i * 5 + 4] = p.scale.toFloat()
            }
            val ids = IntArray(1); GLES30.glGenBuffers(1, ids, 0)
            treeInst += Inst(id, ids[0], a)
        }
        treeEye[0] = Double.NaN
    }

    /** Refills each species' buffer with the trees near the camera (only after it moved [TREE_STEP_M]). */
    private fun cullTrees(eye: DoubleArray) {
        val dx = eye[0] - treeEye[0]; val dz = eye[2] - treeEye[2]
        if (!treeEye[0].isNaN() && dx * dx + dz * dz < TREE_STEP_M * TREE_STEP_M) return
        treeEye = eye.copyOf()
        val r2 = TREE_M * TREE_M
        for (t in treeInst) {
            val out = FloatArray(t.all.size); var n = 0
            var i = 0
            while (i < t.all.size) {
                val ex = t.all[i] - eye[0]; val ez = t.all[i + 2] - eye[2]
                if (ex * ex + ez * ez < r2) { System.arraycopy(t.all, i, out, n * 5, 5); n++ }
                i += 5
            }
            t.count = n
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, t.vbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, maxOf(n, 1) * 20, fb(out.copyOf(maxOf(n, 1) * 5)), GLES30.GL_DYNAMIC_DRAW)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        if (BuildConfig.DEBUG) android.util.Log.i("VCSmoke", "trees drawn: " + treeInst.joinToString(" ") { "${it.id}=${it.count}/${it.all.size / 5}" })
    }

    /** Camera frustum side planes (normalised, from the view-projection matrix) for culling props. */
    private val planes = FloatArray(16)
    private fun setPlanes(vp: FloatArray) {
        // Row r of the column-major matrix: vp[r], vp[4 + r], vp[8 + r], vp[12 + r]. Planes: w+x, w-x, w+y, w-y.
        var k = 0
        for ((r, sg) in listOf(0 to 1f, 0 to -1f, 1 to 1f, 1 to -1f)) {
            val a = vp[3] + sg * vp[r]; val b = vp[7] + sg * vp[4 + r]; val c = vp[11] + sg * vp[8 + r]; val d = vp[15] + sg * vp[12 + r]
            val l = sqrt((a * a + b * b + c * c).toDouble()).toFloat().coerceAtLeast(1e-6f)
            planes[k] = a / l; planes[k + 1] = b / l; planes[k + 2] = c / l; planes[k + 3] = d / l; k += 4
        }
    }
    private fun outside(x: Double, y: Double, z: Double, r: Double): Boolean {
        for (k in 0 until 16 step 4) if (planes[k] * x + planes[k + 1] * y + planes[k + 2] * z + planes[k + 3] < -r) return true
        return false
    }

    private fun drawTrees(u: (String) -> Int, eye: DoubleArray) {
        if (treeInst.isEmpty()) return
        cullTrees(eye)
        GLES30.glUniform1i(u("uInst"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture("nature_night"))
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture("nature"))
        val uOrigin = u("uOrigin")
        GLES30.glEnableVertexAttribArray(3); GLES30.glEnableVertexAttribArray(4)
        GLES30.glVertexAttribDivisor(3, 1); GLES30.glVertexAttribDivisor(4, 1)
        for (t in treeInst) {
            if (t.count == 0) continue
            val a = assets[t.id] ?: continue
            val g = gpu["${t.id}/1"] ?: continue
            GLES30.glUniform3f(uOrigin, a.origin[0], a.origin[1], a.origin[2])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, g.vbo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 0)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 12)
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 24)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, t.vbo)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 20, 0)
            GLES30.glVertexAttribPointer(4, 1, GLES30.GL_FLOAT, false, 20, 16)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
            GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, g.count, GLES30.GL_UNSIGNED_INT, 0, t.count)
        }
        GLES30.glVertexAttribDivisor(3, 0); GLES30.glVertexAttribDivisor(4, 0)
        GLES30.glDisableVertexAttribArray(3); GLES30.glDisableVertexAttribArray(4)
        GLES30.glUniform1i(u("uInst"), 0)
    }

    /** Kit models at their props: LOD0 within 500 m of the camera, LOD1 to 6 km, nothing beyond. */
    fun drawProps(props: List<AirportMesh.Prop>, vp: FloatArray, eye: DoubleArray, fogM: Float, fogCol: FloatArray,
                  light: Float, sun: FloatArray, sunCol: FloatArray, nightK: Float) {
        if (!ready || prog == 0 || (props.isEmpty() && treeInst.isEmpty())) return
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
        GLES30.glUniform1i(u("uInst"), 0)
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1); GLES30.glEnableVertexAttribArray(2)
        var boundCat = ""
        setPlanes(vp)
        if (BuildConfig.DEBUG && android.os.SystemClock.elapsedRealtime() - lmLogMs > 5000) {
            lmLogMs = android.os.SystemClock.elapsedRealtime()
            // Nearest landmark and why it is or is not drawn (Fold test build 288: 382 loaded, none seen).
            val lms = props.filter { assets[it.id]?.category == "landmark" || it.id in LM_IDS }
            val n = lms.minByOrNull { (it.x - eye[0]) * (it.x - eye[0]) + (it.z - eye[2]) * (it.z - eye[2]) }
            if (n != null) {
                val a = assets[n.id]
                val d = sqrt((n.x - eye[0]) * (n.x - eye[0]) + (n.y - eye[1]) * (n.y - eye[1]) + (n.z - eye[2]) * (n.z - eye[2]))
                val off = a?.let { outside(n.x, n.y + it.heightM * n.scale / 2, n.z, it.heightM * n.scale + 40.0 * n.scale) }
                android.util.Log.i("VCSmoke", "landmark nearest ${n.id} d=%.0f m y=%.0f eyeY=%.0f scale=%.2f asset=%s gpu0=%s gpu1=%s offscreen=%s | %d landmarks".format(
                    java.util.Locale.US, d, n.y, eye[1], n.scale, a?.category, gpu.containsKey("${n.id}/0"), gpu.containsKey("${n.id}/1"), off, lms.size))
            } else android.util.Log.i("VCSmoke", "landmark nearest: none in ${props.size} props")
        }
        for (p in props) {
            val a = assets[p.id] ?: continue
            val dx = p.x - eye[0]; val dy = p.y - eye[1]; val dz = p.z - eye[2]
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            // Off-screen props cost a draw call each (TOWER: 35 % janky frames at VOMM, build 285).
            if (outside(p.x, p.y + a.heightM * p.scale / 2 - (dx * dx + dz * dz) / 12_742_000.0, p.z, a.heightM * p.scale + 40.0 * p.scale)) continue
            // Small props only near the camera (a cone at 600 m, a truck to ~1.4 km): keeps draw calls down at big airports.
            val maxD = if (a.category == "landmark") MAX_LANDMARK_M * p.scale.coerceAtLeast(1.0) else (a.heightM * 400).coerceIn(600.0, MAX_M)
            if (d > maxD) continue
            val g = gpu["${p.id}/${if (d < LOD0_M * p.scale.coerceAtLeast(1.0)) 0 else 1}"] ?: continue
            if (a.category != boundCat) {
                boundCat = a.category
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture("${a.category}_night"))
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture(a.category))
            }
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
            Matrix.rotateM(model, 0, p.yawDeg.toFloat(), 0f, 1f, 0f)
            if (p.scale != 1.0) Matrix.scaleM(model, 0, p.scale.toFloat(), p.scale.toFloat(), p.scale.toFloat())
            if (p.spinRpm != 0.0) {
                // Spinning part (wind turbine rotor): about local +Z through its hub centre.
                val hub = a.attach["hub_centre"] ?: FloatArray(3)
                val ang = ((android.os.SystemClock.elapsedRealtime() / 60_000.0 * p.spinRpm * 360.0 + p.x) % 360.0).toFloat()
                Matrix.translateM(model, 0, hub[0], hub[1], hub[2]); Matrix.rotateM(model, 0, ang, 0f, 0f, 1f)
                Matrix.translateM(model, 0, -hub[0], -hub[1], -hub[2])
            }
            Matrix.translateM(model, 0, -a.origin[0], -a.origin[1], -a.origin[2])
            GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, g.vbo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 0)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 12)
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, Glb.STRIDE * 4, 24)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, g.count, GLES30.GL_UNSIGNED_INT, 0)
        }
        drawTrees(::u, eye)
        signGpu?.let { g ->
            // Sign legends: lit by day like any surface, self-lit at night (signs are internally illuminated).
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, signTex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, signTex)
            Matrix.setIdentityM(model, 0)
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
layout(location = 3) in vec4 aInst;   // instanced trees: x, y, z, yaw (rad)
layout(location = 4) in float aScale;
uniform mat4 uVP; uniform mat4 uModel; uniform vec3 uEye; uniform int uInst; uniform vec3 uOrigin;
out vec3 vN; out vec2 vUv; out float vDist;
void main() {
  mat4 m = uModel; vec3 p = aPos;
  if (uInst == 1) {
    float c = cos(aInst.w) * aScale; float s = sin(aInst.w) * aScale;
    m = mat4(c, 0.0, -s, 0.0,  0.0, aScale, 0.0, 0.0,  s, 0.0, c, 0.0,  aInst.x, aInst.y, aInst.z, 1.0);
    p -= uOrigin;
  }
  vec4 w = m * vec4(p, 1.0);
  vec2 d = w.xz - uEye.xz;
  w.y -= dot(d, d) / 12742000.0;
  vN = mat3(m) * aNrm; vUv = aUv; vDist = length(w.xyz - uEye);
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
