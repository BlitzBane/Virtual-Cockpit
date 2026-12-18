package com.adityaapte.virtualcockpit

import android.content.Context

/**
 * Aircraft meshes for the 3D pane. Looks for a bundled Wavefront model first and falls back to the
 * procedural [PlaneMesh], so studio models drop in later without code changes.
 *
 * Asset contract (all optional):
 *  - `assets/models/<class>.obj`       gear retracted, e.g. `narrow.obj`, `wide.obj`, `quad.obj`,
 *                                      `regional.obj`, `turboprop.obj`, `bizjet.obj`
 *  - `assets/models/<class>_gear.obj`  gear extended (falls back to `<class>.obj` if missing)
 *  - Units metres, body frame x right / y up / z aft (nose towards -z), origin at the aircraft's
 *    reference point (wheels at y = -[PlaneMesh.gearDepth]), CCW outward winding.
 *  - Supported: `v`, `vn`, `f` (v, v/vt, v//vn, v/vt/vn; polygons are fan-triangulated) and `usemtl`
 *    names mapped to the generic paint: white, belly, grey, metal, dark, tail, glass, tyre.
 *    Missing normals are computed per face.
 */
object AircraftModels {
    private val paint = mapOf(
        "white" to floatArrayOf(0.95f, 0.96f, 0.98f), "belly" to floatArrayOf(0.80f, 0.82f, 0.85f),
        "grey" to floatArrayOf(0.70f, 0.72f, 0.76f), "metal" to floatArrayOf(0.58f, 0.60f, 0.64f),
        "dark" to floatArrayOf(0.12f, 0.13f, 0.15f), "tail" to floatArrayOf(0.14f, 0.30f, 0.60f),
        "glass" to floatArrayOf(0.05f, 0.07f, 0.10f), "tyre" to floatArrayOf(0.06f, 0.06f, 0.07f),
    )

    /** Interleaved pos3/colour3/normal3 triangles; the second value says where it came from. */
    fun load(ctx: Context, s: SpotView.Shape, gearDown: Boolean): Pair<FloatArray, String> {
        val name = s.name.lowercase()
        val files = if (gearDown) listOf("models/${name}_gear.obj", "models/$name.obj") else listOf("models/$name.obj")
        for (f in files) {
            val mesh = runCatching { ctx.assets.open(f).bufferedReader().use { parseObj(it.readText()) } }.getOrNull()
            if (mesh != null && mesh.isNotEmpty()) return mesh to "asset:$f"
        }
        return PlaneMesh.build(s, gearDown) to "procedural"
    }

    /** The hinged-gear narrowbody: manifest rig, body mesh and one mesh per gear/door part (hinge-local). */
    class HingedModel(val rig: com.adityaapte.virtualcockpit.navmath.GearRig.Rig, val body: FloatArray, val parts: List<FloatArray>)

    /** Loads `models/aircraft_manifest.json` and its OBJ parts; null if anything is missing (the caller falls back). */
    fun loadHinged(ctx: Context, id: String = "narrow"): HingedModel? = runCatching {
        fun obj(path: String) = ctx.assets.open("models/$path").bufferedReader().use { parseObj(it.readText()) }
        val rig = com.adityaapte.virtualcockpit.navmath.GearRig.parse(ctx.assets.open("models/aircraft_manifest.json").bufferedReader().use { it.readText() }, id)
            ?: return null
        HingedModel(rig, obj(rig.body), rig.parts.map { obj(it.file) }).takeIf { h -> h.body.isNotEmpty() && h.parts.all { it.isNotEmpty() } }
    }.getOrNull()

    /** Anchors from a studio model's metadata: lights, contrail emitters, wheel height and length (metres). */
    class StudioMeta(val lights: PlaneMesh.Lights, val gearDepthM: Double?, val lengthM: Double)

    fun studioMeta(ctx: Context, s: SpotView.Shape): StudioMeta? = runCatching {
        ctx.assets.open("models/${s.name.lowercase()}_metadata.json").bufferedReader().use { parseMeta(it.readText()) }
    }.getOrNull()

    /**
     * Reads `light_anchors`, `contrail_emitters.engine_exhausts`, `coordinate_system.ground_plane_y_gear_down`
     * and `normalized_dimensions` from Skunkworks' metadata JSON. Plain regex (no org.json) so it runs in JVM tests.
     * Null when the required nav lights are missing, so the caller keeps the procedural anchors.
     */
    fun parseMeta(json: String): StudioMeta? {
        val num = """-?\d+(?:\.\d+)?(?:[eE][-+]?\d+)?"""
        fun vec(key: String): FloatArray? = Regex("\"$key\"\\s*:\\s*\\[\\s*($num)\\s*,\\s*($num)\\s*,\\s*($num)\\s*]").find(json)
            ?.groupValues?.drop(1)?.map { it.toFloat() }?.toFloatArray()
        fun scalar(key: String): Double? = Regex("\"$key\"\\s*:\\s*($num)").find(json)?.groupValues?.get(1)?.toDouble()
        val navL = vec("nav_left_red") ?: return null; val navR = vec("nav_right_green") ?: return null
        val tail = vec("nav_tail_white") ?: return null
        val exhausts = Regex("\"engine_exhausts\"\\s*:\\s*\\[(.*?)]\\s*]", RegexOption.DOT_MATCHES_ALL).find(json)?.groupValues?.get(1)?.let { body ->
            Regex("\\[\\s*($num)\\s*,\\s*($num)\\s*,\\s*($num)").findAll(body + "]").map { m -> m.groupValues.drop(1).map { it.toFloat() }.toFloatArray() }.toList()
        }.orEmpty()
        val span = scalar("wingspan_m")?.toFloat() ?: (navR[0] - navL[0])
        val len = scalar("length_m") ?: return null
        val lights = PlaneMesh.Lights(
            navLeft = navL, navRight = navR, navTail = tail,
            beaconTop = vec("beacon_top") ?: floatArrayOf(0f, 2f, 0f), beaconBottom = vec("beacon_bottom") ?: floatArrayOf(0f, -2f, 0f),
            landing = listOfNotNull(vec("landing_left"), vec("landing_right")),
            exhausts = exhausts, span = span, len = len.toFloat(),
            strobeLeft = vec("strobe_left"), strobeRight = vec("strobe_right"), strobeTail = vec("strobe_tail"),
        )
        return StudioMeta(lights, scalar("ground_plane_y_gear_down")?.let { -it }?.takeIf { it > 0 }, len)
    }

    /** Minimal OBJ parser (positions, normals, faces, usemtl colours). Pure, so it is unit-testable. */
    fun parseObj(text: String): FloatArray {
        val v = ArrayList<FloatArray>(); val vn = ArrayList<FloatArray>()
        val out = ArrayList<Float>(64_000)
        var col = paint.getValue("white")
        fun idx(tok: String, size: Int): Int { val i = tok.toInt(); return if (i < 0) size + i else i - 1 }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line[0] == '#') continue
            val parts = line.split(Regex("\\s+"))
            when (parts[0]) {
                "v" -> v += floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                "vn" -> vn += floatArrayOf(parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat())
                "usemtl" -> col = paint[parts.getOrNull(1)?.lowercase()?.substringBefore('_')] ?: paint.getValue("white")
                "f" -> {
                    val corners = parts.drop(1).map { c ->
                        val t = c.split('/')
                        val pi = idx(t[0], v.size)
                        val ni = t.getOrNull(2)?.takeIf { it.isNotEmpty() }?.let { idx(it, vn.size) }
                        pi to ni
                    }
                    for (k in 1 until corners.size - 1) {
                        val tri = listOf(corners[0], corners[k], corners[k + 1])
                        val a = v[tri[0].first]; val b = v[tri[1].first]; val c = v[tri[2].first]
                        val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
                        val wx = c[0] - a[0]; val wy = c[1] - a[1]; val wz = c[2] - a[2]
                        var fx = uy * wz - uz * wy; var fy = uz * wx - ux * wz; var fz = ux * wy - uy * wx
                        val l = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz).takeIf { it > 1e-12f } ?: 1f
                        fx /= l; fy /= l; fz /= l
                        for ((pi, ni) in tri) {
                            val p = v[pi]; val n = ni?.let { vn.getOrNull(it) } ?: floatArrayOf(fx, fy, fz)
                            out += p[0]; out += p[1]; out += p[2]; out += col[0]; out += col[1]; out += col[2]; out += n[0]; out += n[1]; out += n[2]
                        }
                    }
                }
            }
        }
        return out.toFloatArray()
    }
}
