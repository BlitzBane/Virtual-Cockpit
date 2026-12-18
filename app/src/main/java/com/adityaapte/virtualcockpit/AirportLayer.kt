package com.adityaapte.virtualcockpit

import android.content.Context
import android.opengl.GLES30
import com.adityaapte.virtualcockpit.navmath.AirportMesh
import com.adityaapte.virtualcockpit.navmath.AirportPart
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Synthetic-vision airports in the spot view (SVT phase 1): every saved OpenStreetMap airport layout
 * (files/ground/ICAO.json, the same data as TAXI and the map) near the terrain window, drawn as 3D
 * pavement with ICAO markings painted by the shader, extruded terminals / hangars / buildings, and
 * runway and taxiway lights at night. No new downloads; airports without saved data simply show none.
 */
/**
 * Aircraft reference height (m) on the 3 deg path to the drawn PAPI lined up with a lat/lon, from the last airport
 * build; used by the APPROACH DEMO so it flies the PAPI box itself (build 253 read 3.39 deg at 960 m).
 */
object AirportGlide {
    @Volatile var ref: ((Double, Double) -> Double?)? = null
}

class AirportLayer(private val ctx: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    private val building = AtomicBoolean(false)
    @Volatile private var ready: Pair<Any, AirportMesh.Built>? = null
    private var builtFor: Any? = null
    private var requestedFor: Any? = null
    private var vbo = 0
    private var flat = 0
    private var total = 0
    private var prog = 0
    /** The bundled CC0 scenery kit: facade textures for walls, models for towers, windsocks and PAPIs. */
    private val kit = SceneryKit(ctx)
    @Volatile private var kitDecoded: SceneryKit.Decoded? = null
    @Volatile private var readySigns: SceneryKit.Signs? = null
    @Volatile private var stale = false
    private var kitRequested = false
    private var props: List<AirportMesh.Prop> = emptyList()
    /** Light sprites (x y z r g b a size), alpha scaled by the renderer at night. */
    var lights: FloatArray = FloatArray(0)
        private set
    /** Airports drawn (for the attribution / DIAG line). */
    @Volatile var airports: List<String> = emptyList()
        private set
    // Landmarks and trees count too: the scenic flight (no airport in the window) drew nothing (Fold test build 285).
    val hasGeometry get() = total > 0 || props.isNotEmpty() || kit.hasTrees

    /** Approach-light layouts (assets/scenery/approach_lights.json, from Grok's assets2), read once on the worker. */
    private val als: Map<String, List<AirportMesh.AlsLight>> by lazy {
        runCatching {
            val sys = org.json.JSONObject(ctx.assets.open("scenery/approach_lights.json").bufferedReader().use { it.readText() }).getJSONObject("systems")
            sys.keys().asSequence().associateWith { id ->
                val a = sys.getJSONArray(id)
                (0 until a.length()).map { i ->
                    val l = a.getJSONArray(i)
                    AirportMesh.AlsLight(l.getDouble(0), l.getDouble(1), l.getDouble(2),
                        when (l.getString(3)) { "red" -> 1; "green" -> 2; else -> 0 }, l.getInt(4) >= 0)
                }
            }
        }.getOrDefault(emptyMap())
    }

    /** GL context (re)created: all GL names are gone. */
    fun glInit() {
        prog = makeProgram()
        kit.glInit(); kitRequested = false; kitDecoded = null
        vbo = 0; flat = 0; total = 0; builtFor = null; requestedFor = null; lights = FloatArray(0); props = emptyList()
    }

    /**
     * Rebuilds on a worker whenever the terrain window ([key], with its origin [lat0]/[lon0]) changes:
     * the geometry is in that window's local metres and draped on its triangles via [ground].
     */
    fun update(key: Any, lat0: Double, lon0: Double, spanDeg: Double, ground: (Double, Double) -> Double?) {
        kitDecoded?.let { kit.upload(it); kitDecoded = null }
        ready?.let { (k, b) -> if (k === key) { upload(b); builtFor = k }; ready = null }
        // New landmark tiles arrived: build this window again so they appear.
        if (stale && !building.get() && ready == null) { stale = false; builtFor = null; requestedFor = null }
        if (key === builtFor || key === requestedFor || !building.compareAndSet(false, true)) return
        requestedFor = key
        val needKit = !kitRequested
        kitRequested = true
        worker.execute {
            try {
                if (needKit) kitDecoded = kit.decode()
                val radiusKm = spanDeg * 111.0
                val ids = GroundStore.savedNear(ctx, lat0, lon0, radiusKm)
                val parts = ArrayList<AirportPart>()
                for (id in ids) {
                    val g = GroundStore.load(ctx, id) ?: continue
                    // Single nodes too: stands, holding positions and windsocks are OSM nodes.
                    for (f in g.features) if (f.pts.isNotEmpty()) parts += AirportPart(f.kind, f.pts, f.closed, f.widthM, f.heightM, f.ref)
                }
                airports = ids.sorted()
                // Trees, radar domes and tanks around airports saved before they were fetched: add them, then rebuild.
                GroundStore.ensureExtras(ctx, ids) { stale = true }
                val apt = AirportMesh.build(parts, lat0, lon0, als, ground)
                // OSM landmarks around the window (Grok's assets2 landmark kit), fetched in the background.
                LandmarkStore.prefetch(ctx, lat0, lon0, 30.0) { stale = true }
                // Landmarks that the airport data already placed (fuel tanks, radar domes) are kept once.
                val lm = runCatching { LandmarkStore.props(ctx, lat0, lon0, radiusKm.coerceAtMost(60.0), ground) }.getOrDefault(emptyList())
                    .filter { l -> apt.props.none { it.id == l.id && kotlin.math.hypot(it.x - l.x, it.z - l.z) < 40.0 } }
                // Trees from the imagery on the phone add to the OSM ones (live Overpass often fails).
                val satTrees = runCatching {
                    SatTrees.scatter(ctx, lat0, lon0, 4000.0, parts.filter { it.kind == "runway" && !it.closed }.map { it.pts }, ground,
                        AirportMesh.MAX_TREES - apt.trees.size)
                }.getOrDefault(emptyList())
                val built = AirportMesh.Built(apt.verts, apt.flatVerts, apt.lights + LandmarkStore.lights(lm), apt.runways, apt.buildings, apt.props + lm, apt.signs, apt.trees + satTrees)
                readySigns = runCatching { kit.buildSigns(built.signs) }.getOrNull()
                if (BuildConfig.DEBUG) android.util.Log.i("VCSmoke", "scenery ${ids.joinToString(",")}: props ${apt.props.size} " +
                    apt.props.groupingBy { it.id }.eachCount().entries.joinToString(" ") { "${it.key}=${it.value}" } +
                    " | landmarks ${lm.size} | signs ${built.signs.size} atlas=${readySigns != null} | trees ${apt.trees.size} osm + ${satTrees.size} imagery")
                val papis = built.props.filter { it.papiDeg > 0 }
                AirportGlide.ref = if (papis.isEmpty()) null else { la, lo ->
                    val (x, z) = AirportMesh.localXZ(lat0, lon0, la, lo)
                    AirportMesh.glideRefAltM(papis, x, z)
                }
                ready = key to built
            } catch (e: Throwable) {
                android.util.Log.w("AirportLayer", "build failed", e)
                ready = key to AirportMesh.Built(FloatArray(0), 0, FloatArray(0), 0, 0)
            } finally { building.set(false) }
        }
    }

    private fun upload(b: AirportMesh.Built) {
        if (vbo == 0) { val x = IntArray(1); GLES30.glGenBuffers(1, x, 0); vbo = x[0] }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        if (b.verts.isNotEmpty()) {
            val fbuf = ByteBuffer.allocateDirect(b.verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(b.verts); position(0) }
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, b.verts.size * 4, fbuf, GLES30.GL_STATIC_DRAW)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        flat = b.flatVerts; total = b.vertexCount; lights = b.lights; props = b.props
        kit.uploadSigns(readySigns); readySigns = null
        kit.uploadTrees(b.trees)
    }

    /**
     * Draws pavement (painter's order, no depth writes, over the terrain depth already in the buffer)
     * then buildings (depth tested and written). Same earth-curvature drop and haze as the terrain.
     */
    fun draw(vp: FloatArray, eye: DoubleArray, fogM: Float, fogCol: FloatArray, light: Float, sun: FloatArray,
             sunCol: FloatArray, nightK: Float) {
        if (prog == 0) return
        if (total == 0) { kit.drawProps(props, vp, eye, fogM, fogCol, light, sun, sunCol, nightK); return }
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
        val k = kit.ready
        GLES30.glUniform1f(u("uHasKit"), if (k) 1f else 0f)
        if (k) {
            GLES30.glUniform4fv(u("uRect"), kit.rects.size / 4, kit.rects, 0)
            GLES30.glUniform2fv(u("uTile"), kit.tiles.size / 2, kit.tiles, 0)
            val names = listOf("airport", "airport_night", "city", "city_night")
            names.forEachIndexed { i, n ->
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, kit.texture(n))
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glUniform1i(u("uAtA"), 0); GLES30.glUniform1i(u("uAtAN"), 1); GLES30.glUniform1i(u("uAtC"), 2); GLES30.glUniform1i(u("uAtCN"), 3)
        }
        val st = AirportMesh.STRIDE * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, st, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, st, 12)
        GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, st, 24)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 2, GLES30.GL_FLOAT, false, st, 40)
        if (flat > 0) {
            GLES30.glDepthMask(false)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, flat)
            GLES30.glDepthMask(true)
        }
        if (total > flat) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, flat, total - flat)
        GLES30.glDisableVertexAttribArray(1); GLES30.glDisableVertexAttribArray(2); GLES30.glDisableVertexAttribArray(3)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        if (k) {
            for (i in 3 downTo 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0) }
        }
        kit.drawProps(props, vp, eye, fogM, fogCol, light, sun, sunCol, nightK)
    }

    /** PAPI lamp sprites for this frame: colour from the pilot's eye, size from the camera's distance. */
    fun papiLights(pilotEye: DoubleArray, camEye: DoubleArray, nightK: Float): FloatArray = kit.papiLights(props, pilotEye, camEye, nightK)

    /**
     * One-line PAPI readout for the PAPI set the pilot is approaching (nearest units in front of the eye):
     * distance, eye height over the units, eye angle, and each unit's setting angle with R/W. Null if none.
     */
    fun papiDiag(eye: DoubleArray): String? {
        val front = props.filter { it.papiDeg > 0 }.mapNotNull { p ->
            val along = (eye[0] - p.x) * p.fx + (eye[2] - p.z) * p.fz
            // Only the PAPI of the runway the aircraft is lined up with (a crossing runway's set can be nearer
            // along its own axis: the 2 NM readout of build 247 probably read one).
            val cross = kotlin.math.abs((eye[0] - p.x) * -p.fz + (eye[2] - p.z) * p.fx)
            if (along > 30 && cross < 150 + 0.15 * along) p to along else null
        }
        if (front.isEmpty()) return null
        val (near, d) = front.minBy { it.second }
        val set = front.filter { kotlin.math.abs(it.first.x - near.x) + kotlin.math.abs(it.first.z - near.z) < 60 }.map { it.first }
            .sortedByDescending { it.papiDeg }
        val h = eye[1] - (near.y + 0.5)
        val ang = Math.toDegrees(kotlin.math.atan2(h, d))
        val units = set.joinToString(" ") { u -> "%.2f%s".format(java.util.Locale.US, u.papiDeg, if (AirportMesh.papiWhite(u, eye[0], eye[1], eye[2]) == true) "W" else "R") }
        return "PAPI d=%.0fm eye+%.1fm ang=%.2f° gnd=%.1fm · %s".format(java.util.Locale.US, d, h, ang, near.y, units)
    }

    fun release() { worker.shutdownNow() }

    private fun makeProgram(): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.e("AirportLayer", "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, VS)); GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, FS))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { android.util.Log.e("AirportLayer", "link: " + GLES30.glGetProgramInfoLog(p)); return 0 }
        return p
    }

    private companion object {
        const val VS = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNrm;
layout(location = 2) in vec4 aSt;
layout(location = 3) in vec2 aK;
uniform mat4 uVP; uniform vec3 uEye;
out vec3 vN; out vec4 vSt; flat out vec2 vK; out float vDist; out vec3 vW;
void main() {
  vec2 d = aPos.xz - uEye.xz;
  vec3 p = vec3(aPos.x, aPos.y - dot(d, d) / 12742000.0, aPos.z);
  vN = aNrm; vSt = aSt; vK = aK; vW = aPos; vDist = length(p - uEye);
  gl_Position = uVP * vec4(p, 1.0);
}"""

        // Markings after ICAO Annex 14 (dimensions in metres): threshold keys 30 long / 1.8 wide / 1.8 apart
        // from 6 m, designators 9 m tall 12 m past the keys, centre line 30 + 20 gap, aiming point at 400 m
        // (300 m on runways under 2,400 m), touchdown-zone pairs at 150 m steps, 0.9 m edge stripes.
        const val FS = """#version 300 es
precision highp float;
precision highp int;
in vec3 vN; in vec4 vSt; flat in vec2 vK; in float vDist; in vec3 vW;
uniform float uFog; uniform vec3 uFogCol; uniform float uLight; uniform vec3 uSun; uniform vec3 uSunCol; uniform float uNight;
uniform float uHasKit; uniform vec4 uRect[8]; uniform vec2 uTile[8];
uniform sampler2D uAtA; uniform sampler2D uAtAN; uniform sampler2D uAtC; uniform sampler2D uAtCN;
out vec4 o;

// Kit atlas tile [i] (0-2 airport atlas, 3-7 city atlas) repeated over p metres (x along, y up); night colour in nt.
// Explicit gradients from the unwrapped coordinate: no mip seams at the tile wrap.
vec3 atl(int i, vec2 p, out vec3 nt) {
  vec4 r = uRect[i]; vec2 wh = r.zw - r.xy;
  vec2 f = p / uTile[i];
  vec2 g = clamp(vec2(fract(f.x), 1.0 - fract(f.y)), 0.003, 0.997);
  vec2 uv = r.xy + g * wh;
  vec2 dx = dFdx(f) * wh; vec2 dy = dFdy(f) * wh;
  if (i < 3) { nt = textureGrad(uAtAN, uv, dx, dy).rgb; return textureGrad(uAtA, uv, dx, dy).rgb; }
  nt = textureGrad(uAtCN, uv, dx, dy).rgb; return textureGrad(uAtC, uv, dx, dy).rgb;
}

float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float band(float v, float lo, float hi, float aa) { return smoothstep(lo - aa, lo + aa, v) * (1.0 - smoothstep(hi - aa, hi + aa, v)); }
float sd(vec2 p, vec2 a, vec2 b) { vec2 pa = p - a, ba = b - a; float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0); return length(pa - ba * h); }
// Seven-segment glyph in a 3 x 9 m box (bit 7 = the diagonal leg of an R).
float glyph(vec2 p, int m, float aa) {
  if (p.x < -1.0 || p.x > 4.0 || p.y < -1.0 || p.y > 10.0) return 0.0;
  float d = 1e3;
  if ((m & 1) != 0) d = min(d, sd(p, vec2(0.0, 9.0), vec2(3.0, 9.0)));
  if ((m & 2) != 0) d = min(d, sd(p, vec2(3.0, 9.0), vec2(3.0, 4.5)));
  if ((m & 4) != 0) d = min(d, sd(p, vec2(3.0, 4.5), vec2(3.0, 0.0)));
  if ((m & 8) != 0) d = min(d, sd(p, vec2(0.0, 0.0), vec2(3.0, 0.0)));
  if ((m & 16) != 0) d = min(d, sd(p, vec2(0.0, 0.0), vec2(0.0, 4.5)));
  if ((m & 32) != 0) d = min(d, sd(p, vec2(0.0, 4.5), vec2(0.0, 9.0)));
  if ((m & 64) != 0) d = min(d, sd(p, vec2(0.0, 4.5), vec2(3.0, 4.5)));
  if ((m & 128) != 0) d = min(d, sd(p, vec2(0.9, 4.5), vec2(3.0, 0.0)));
  return 1.0 - smoothstep(0.4 - aa, 0.4 + aa, d);
}
int digitMask(int d) {
  int t[10] = int[10](0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F);
  return t[clamp(d, 0, 9)];
}
int letterMask(int l) { return l == 1 ? 0x38 : (l == 2 ? 0x39 : (l == 3 ? 0xF3 : 0)); }

// Markings for one runway end: s across (right +), t from this threshold, W width, L length.
float rwyEnd(float s, float t, float W, float L, int num, int let, float aa) {
  float sa = abs(s);
  float m = 0.0;
  // Threshold keys.
  float pitch = 3.6;
  float nk = floor((W * 0.5 - 3.0 - 1.8) / pitch);
  float k = (sa - 1.8) / pitch;
  if (t > 6.0 && t < 36.0 && sa > 1.8 && k < nk) m = max(m, band(fract(k), 0.0, 0.5, aa / pitch) * band(t, 6.0, 36.0, aa));
  // Designator: letter (if any), then two digits, bottoms towards the threshold.
  if (num > 0) {
    float y0 = 48.0;
    if (let > 0) { m = max(m, glyph(vec2(s + 1.5, t - y0), letterMask(let), aa)); y0 += 12.0; }
    int d1 = num / 10; int d2 = num - d1 * 10;
    m = max(m, glyph(vec2(s + 3.9, t - y0), digitMask(d1), aa));
    m = max(m, glyph(vec2(s - 0.9, t - y0), digitMask(d2), aa));
  }
  float sc = clamp(W / 45.0, 0.5, 1.0);
  // Aiming point.
  float ap = L >= 2400.0 ? 400.0 : 300.0;
  if (L > 1200.0) m = max(m, band(t, ap, ap + 45.0, aa) * band(sa, 9.0 * sc, 9.0 * sc + 9.0 * sc, aa));
  // Touchdown zone (pattern A): 3,3,2,2,1,1 stripes at 150 m steps; none within 50 m of the aiming point.
  if (L > 1500.0) {
    for (int i = 0; i < 6; i++) {
      float t0 = 150.0 * float(i + 1);
      int nst = (i < 2) ? 3 : ((i < 4) ? 2 : 1);
      if (t0 > L * 0.5 - 60.0) break;
      if (abs(t0 - ap) <= 50.0) continue;
      float along = band(t, t0, t0 + 22.5, aa);
      float x = (sa - 9.0 * sc) / 3.3;
      if (along > 0.0 && x > 0.0 && x < float(nst)) m = max(m, along * band(fract(x), 0.0, 0.55, aa / 3.3));
    }
  }
  return m;
}

void main() {
  int kind = int(vK.x + 0.5);
  vec3 n = normalize(vN);
  float diff = max(dot(n, normalize(uSun)), 0.0);
  vec3 lit = vec3(0.58) + uSunCol * diff * 0.55;
  vec3 c; vec3 glow = vec3(0.0);
  float s = vSt.x, t = vSt.y, L = vSt.z, W = vSt.w;
  float aa = max(max(fwidth(s), fwidth(t)) * 0.75, 0.02);
  // Markings fade where they are far below a pixel (shimmer).
  float vis = clamp(1.6 - aa * 0.6, 0.25, 1.0);
  if (kind == 0) {
    // Runway: asphalt, rubber in the touchdown zones, white markings.
    float n1 = hash(floor(vW.xz * 0.5)) * 0.025;
    c = vec3(0.19, 0.195, 0.205) + n1;
    float tt = min(t, L - t);
    float rub = exp(-pow((tt - 520.0) / 260.0, 2.0)) * (1.0 - smoothstep(4.0, 14.0, abs(s)));
    c *= 1.0 - 0.38 * rub;
    int code = int(vK.y + 0.5);
    int nums = code - (code / 10000) * 10000; int lets = code / 10000;
    float m = rwyEnd(s, t, W, L, nums / 100, lets / 4, aa);
    m = max(m, rwyEnd(-s, L - t, W, L, nums - (nums / 100) * 100, lets - (lets / 4) * 4, aa));
    // Centre line and edge stripes.
    if (t > 80.0 && t < L - 80.0) m = max(m, band(abs(s), -1.0, 0.45, aa) * band(fract((t - 80.0) / 50.0), 0.0, 0.6, aa / 50.0));
    m = max(m, band(abs(s), W * 0.5 - 1.2, W * 0.5 - 0.3, aa));
    c = mix(c, vec3(0.86, 0.86, 0.84), m * vis);
  } else if (kind == 1) {
    // Taxiway: lighter asphalt, yellow centre line and darker shoulders.
    c = vec3(0.25, 0.25, 0.255) + hash(floor(vW.xz * 0.5)) * 0.02;
    c *= 1.0 - 0.18 * smoothstep(W * 0.5 - 3.0, W * 0.5, abs(s));
    float m = band(abs(s), -1.0, 0.2, aa);
    c = mix(c, vec3(0.85, 0.68, 0.12), m * vis);
  } else if (kind == 2) {
    // Apron: concrete slabs, 5 m joints.
    vec2 g = vW.xz / 5.0;
    float j = max(band(fract(g.x), -0.1, 0.03, fwidth(g.x)), band(fract(g.y), -0.1, 0.03, fwidth(g.y)));
    c = vec3(0.47, 0.47, 0.45) + (hash(floor(g)) - 0.5) * 0.05;
    c *= 1.0 - 0.15 * j * vis;
  } else if (kind == 3) {
    // Walls: class in W (0 terminal, 1 hangar, 2 other, 3 tower), height in L.
    int cls = int(W + 0.5);
    if (uHasKit > 0.5 && cls != 3) {
      // Kit facades: ground storey tile once, then the upper tile repeated (terminal, hangar cladding, city sets).
      int style = int(vK.y + 0.5);
      int gi = cls == 0 ? 0 : (cls == 1 ? 2 : (style == 0 ? 3 : 5));
      int ui = cls == 0 ? 1 : (cls == 1 ? 2 : (style == 0 ? 4 : 6));
      float gH = uTile[gi].y;
      vec3 nt;
      c = (t < gH || gi == ui) ? atl(gi, vec2(s, t), nt) : atl(ui, vec2(s, t - gH), nt);
      vec3 colk = c * lit * uLight + nt * uNight;
      float fk = clamp(1.0 - exp(-vDist / uFog), 0.0, 1.0);
      o = vec4(mix(colk, uFogCol, fk), 1.0);
      return;
    }
    float floorH = cls == 0 ? 4.5 : 3.5;
    float fy = fract(t / floorH); float fx = fract(s / (cls == 0 ? 3.0 : 4.0));
    float win = band(fy, 0.3, 0.85, fwidth(t / floorH)) * band(fx, 0.15, 0.85, fwidth(s / 3.0));
    float on = step(0.45, hash(floor(vec2(s / 4.0, t / floorH)) + floor(vW.xz)));
    if (cls == 0) {
      c = mix(vec3(0.70, 0.72, 0.74), vec3(0.22, 0.32, 0.42), band(fy, 0.18, 0.95, fwidth(t / floorH)));
      glow = vec3(1.0, 0.86, 0.6) * band(fy, 0.18, 0.95, fwidth(t / floorH)) * 0.75;
    } else if (cls == 1) {
      c = vec3(0.66, 0.68, 0.70) * (0.93 + 0.07 * sin(s * 6.283 / 0.8));
      if (t < 10.0 && t > 0.0) c *= 0.92;
    } else if (cls == 3) {
      float cab = smoothstep(L - 7.0, L - 6.5, t);
      c = mix(vec3(0.78, 0.77, 0.74), vec3(0.15, 0.24, 0.30), cab);
      glow = vec3(0.9, 0.95, 1.0) * cab * 0.5;
    } else {
      c = mix(vec3(0.74, 0.70, 0.62), vec3(0.20, 0.25, 0.30), win * 0.85);
      glow = vec3(1.0, 0.82, 0.55) * win * on * 0.8;
    }
  } else {
    // Roofs.
    int cls = int(W + 0.5);
    c = cls == 1 ? vec3(0.62, 0.64, 0.66) : vec3(0.42, 0.42, 0.43);
    if (uHasKit > 0.5) { vec3 nt; c = atl(7, vW.xz, nt) * (cls == 1 ? 1.15 : 1.0); }
  }
  vec3 col = c * lit * uLight + glow * uNight;
  float f = clamp(1.0 - exp(-vDist / uFog), 0.0, 1.0);
  o = vec4(mix(col, uFogCol, f), 1.0);
}"""
    }
}
