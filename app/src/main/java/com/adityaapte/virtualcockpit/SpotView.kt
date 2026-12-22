package com.adityaapte.virtualcockpit

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spot plane view (phase 2 base): our own small OpenGL ES 3 renderer, no 3D engine dependency.
 * Terrain = the app's worldwide terrain tiles (Copernicus GLO-90 / ETOPO, 1 arc-minute) as a mesh with
 * elevation colours and baked hill shading, earth curvature and distance haze; sky with the real sun
 * position (day / dusk / night); the aircraft is a procedural low-poly model of its class (narrowbody,
 * widebody, quad, regional, turboprop, business jet), so there are no third-party models or liveries.
 */
object SpotView {
    fun supported(ctx: Context): Boolean = runCatching {
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }.getOrDefault(false)

    enum class Cam(val label: String) { CHASE("CHASE"), WING("WING"), TOWER("TOWER"), TOP("TOP") }
    /** Lighting: the real sun at the aircraft (AUTO), or a fixed day / night (Aditya, 10 Dec). */
    enum class Light { AUTO, DAY, NIGHT }

    enum class Shape(val label: String) {
        NARROW("Narrowbody"), WIDE("Widebody"), QUAD("Quad"), REGIONAL("Regional"), TURBOPROP("Turboprop"), BIZJET("Bizjet"),
        /** Single-engine piston GA (Cessna 172 style); the studio model ships as ga_single*.obj. */
        GA_SINGLE("GA single"),
    }

    /**
     * Aircraft class from the ICAO type. Only the narrowbody (A320 / 737) model ships (Aditya 16 Dec);
     * the other classes stay in [PlaneMesh] as procedural fallbacks but are no longer picked.
     */
    @Suppress("UNUSED_PARAMETER")
    fun shapeFor(type: String?): Shape = Shape.NARROW

    /** What the renderer draws this frame (written by the UI, read on the GL thread). */
    data class Pose(
        val lat: Double, val lon: Double, val altM: Double, val headingDeg: Double, val pitchDeg: Double, val rollDeg: Double,
        val onGround: Boolean, val shape: Shape, val sunAzDeg: Double, val sunElDeg: Double,
        /** For the landing gear (navmath GearLogic). */
        val vsFpm: Double = 0.0, val gsKt: Double = 0.0, val approach: Boolean = false,
        /** ICAO type, for per-type details of the shared model (a 737 has no main-gear doors). */
        val type: String? = null,
    )
}

/** GL renderer for [SpotView]. Feed [pose] ~30 times a second; orbit with [orbitBy] / [zoomBy]. */
class SpotRenderer(private val ctx: Context) : GLSurfaceView.Renderer {
    @Volatile var pose: SpotView.Pose? = null
    @Volatile var light: SpotView.Light = SpotView.Light.AUTO

    // ---------- diagnostics (DIAG chip): measured values, not guesses ----------
    /** Per-frame values while [diagOn]; read by the pane ~2x a second and logged to logcat (tag SpotDiag). */
    @Volatile var diagOn = false
    @Volatile var diag: String = ""
        private set
    /** Data-side values from the pane (ADS-B raw altitudes, ground flag, DR), written into dumps. */
    @Volatile var diagData: String = ""
    /** Set to a file path (no extension): the next frame is saved as <path>.png + <path>.txt. */
    @Volatile var dumpTo: String? = null
    /** True while the aircraft is drawn sitting on the terrain (for the chip). */
    @Volatile var groundDrawn = false
        private set
    private var diagFrame = 0
    @Volatile var cam: SpotView.Cam = SpotView.Cam.CHASE
    @Volatile var status: String = "Loading terrain…"
        private set
    private var yawOff = 0.0
    private var pitchOff = 12.0
    private var zoom = 1.0
    private var towerAt: DoubleArray? = null   // world lat, lon, alt of the tower camera
    private var towerLow = false               // tower placed for an aircraft near the ground

    /** Last camera gesture (orbit / zoom / reset), for the pane's frame pacing. */
    @Volatile var lastGestureMs = 0L
        private set
    fun orbitBy(dxDeg: Double, dyDeg: Double) { lastGestureMs = android.os.SystemClock.uptimeMillis(); yawOff = (yawOff + dxDeg) % 360.0; pitchOff = (pitchOff + dyDeg).coerceIn(-10.0, 89.0) }
    fun zoomBy(f: Double) { lastGestureMs = android.os.SystemClock.uptimeMillis(); zoom = (zoom / f).coerceIn(0.25, 12.0) }
    fun resetView() { yawOff = 0.0; pitchOff = 12.0; zoom = 1.0; towerAt = null }
    /** Current zoom (for the 1× detent snap). */
    val zoomLevel: Double get() = zoom

    // ---------- terrain (built on a worker, uploaded on the GL thread) ----------
    private class TerrainMesh(val lat0: Double, val lon0: Double, val verts: FloatArray, var idx: IntArray,
                              val north: Double, val west: Double, val spanDeg: Double,
                              val h: FloatArray, val n: Int, val step: Double) {
        /** Detailed patch round an airport (TerrainDetail), drawn over a hole in this mesh: mid (90 m) then near (30 m). */
        var patchId: String? = null
        var mid: com.adityaapte.virtualcockpit.navmath.HeightGrid? = null
        var near: com.adityaapte.virtualcockpit.navmath.HeightGrid? = null
        /** Vertex and index arrays of the patch meshes (mid first), same layout as [verts]. */
        var patchMeshes: List<Pair<FloatArray, IntArray>> = emptyList()
        /** Ground (metres, sea = 0) under a point, from the finest surface drawn there; null outside the grid. */
        fun groundM(lat: Double, lon: Double): Double? =
            near?.takeIf { it.contains(lat, lon) }?.meshHeight(lat, lon)?.let { max(0.0, it) }
                ?: mid?.takeIf { it.contains(lat, lon) }?.meshHeight(lat, lon)?.let { max(0.0, it) }
                ?: com.adityaapte.virtualcockpit.navmath.SpotGround.meshHeight(h, n, north, west, step, lat, lon)
        fun bilinearM(lat: Double, lon: Double): Double? =
            com.adityaapte.virtualcockpit.navmath.SpotGround.sample(h, n, north, west, step, lat, lon)
    }
    /** Satellite atlas for one mesh window (equirectangular, north up), built on the worker. */
    private class Atlas(val bmp: Bitmap, val north: Double, val west: Double, val cells: Int = 0)
    @Volatile private var readyAtlas: Atlas? = null
    private var satTex = 0
    private var hasSat = false
    @Volatile private var maxTex = 2048
    private var maxAniso = 1f
    /** True while satellite imagery is drawn (for the attribution line). */
    @Volatile var imagery = false
        private set
    /** Synthetic-vision airports from saved OpenStreetMap layouts (SVT phase 1). */
    private val airport = AirportLayer(ctx)
    /** Clouds from the METAR and the moon (Grok's assets2 sky kit). */
    val clouds = CloudLayer(ctx)
    /** PAPI readout (angle and R/W per unit from the aircraft's eye), shown in DEMO and logged as PapiDiag. */
    @Volatile var papiDiag: String? = null
        private set
    private var papiFrame = 0
    /** True while 3D airports are drawn (for the attribution line). */
    @Volatile var airports3d = false
        private set

    /** Cities to name (SpotPane refreshes them about once a second; empty = no labels). */
    @Volatile var cityMarks: List<CityIndex.City> = emptyList()
    /** Stars, planets, the Moon and satellites to draw at night (SpotPane, every few seconds; empty = off). */
    @Volatile var skyMarks: List<SkyMark> = emptyList()
    /** Names for the Compose overlay, in surface pixels, made with the latest frame. */
    @Volatile var labels: List<SpotLabel> = emptyList()
    /** Label text size in pixels (from the screen density), so boxes are kept apart at the size drawn. */
    @Volatile var labelTextPx = 36f
    private val vpFar = FloatArray(16)
    private val pv = FloatArray(4); private val pc = FloatArray(4)
    private val worker = Executors.newSingleThreadExecutor()
    private val building = AtomicBoolean(false)
    @Volatile private var ready: TerrainMesh? = null
    private var mesh: TerrainMesh? = null
    private var tVbo = 0; private var tIbo = 0; private var tCount = 0
    /** Patch meshes on the GPU (mid, near): vertex buffer, index buffer, index count. */
    private var pVbo = IntArray(0); private var pIbo = IntArray(0); private var pCount = IntArray(0)
    /** Detail patch the latest check wants (null = none) and whether a rebuild is due for it. */
    @Volatile private var wantPatch: String? = null
    @Volatile private var patchCheckBusy = false
    private var patchCheckAt = 0L
    @Volatile private var builtPatch: String? = null
    private val patchWorker = Executors.newSingleThreadExecutor()
    /** Detail is on and was tried for the last mesh; for the diagnostics line. */
    @Volatile var terrainDetail: String? = null
        private set
    private var gridCenter: Pair<Double, Double>? = null
    private var gridSpan = 0.0
    @Volatile private var atlasRetryAt = Long.MAX_VALUE

    // Local frame: x = east, y = up, z = south (metres), centred on the terrain grid's centre.
    private fun mPerDegLon(lat0: Double) = 111_320.0 * cos(Math.toRadians(lat0))
    private val mPerDegLat = 110_574.0

    private fun requestTerrain(lat: Double, lon: Double, altM: Double) {
        val span = if (altM > 4500) 3.0 else 1.5
        val c = gridCenter
        // Imagery cells that were missing (still downloading, pack fetched later) are retried every 30 s.
        val retrySat = System.currentTimeMillis() > atlasRetryAt
        // Every 3 s (off the GL thread): which airport's detailed terrain, if any, covers the aircraft.
        val nowMs = System.currentTimeMillis()
        val detailOn = Features.isOn(AppFeature.TERRAIN_3D)
        if (nowMs - patchCheckAt > 3_000 && !patchCheckBusy) {
            patchCheckAt = nowMs; patchCheckBusy = true
            patchWorker.execute {
                try {
                    val id = if (detailOn) TerrainDetail.nearest(ctx, lat, lon) else null
                    wantPatch = id?.takeIf { TerrainDetail.has(ctx, it) || TerrainDetail.fetch(ctx, it) }
                } catch (_: Throwable) { } finally { patchCheckBusy = false }
            }
        }
        val patchDue = wantPatch != builtPatch
        if (c != null && span == gridSpan && abs(c.first - lat) < span / 3 && abs(c.second - lon) < span / 3 * 1.0 && !retrySat && !patchDue) return
        if (nowMs < terrainRetryAt || !building.compareAndSet(false, true)) return
        terrainRetryAt = 0L
        val patchId = wantPatch
        val prevWindow = mesh?.let { it.north to it.west }
        val sunAz = pose?.sunAzDeg ?: 315.0; val sunEl = pose?.sunElDeg ?: 45.0
        worker.execute {
            try {
                val step = if (span > 2) 2.0 / 60.0 else 1.0 / 60.0
                val n = (2 * span / step).toInt() + 1
                val north = Math.round((lat + span) * 60) / 60.0
                val west = Math.round((lon - span) * 60) / 60.0
                val raw = DemTiles.gridM(ctx, north, west, n, n, step)
                // Single-post spikes of the max-of-cell surface model removed (16 m VOMM had 75-145 m posts).
                val h = raw?.let { com.adityaapte.virtualcockpit.navmath.SpotGround.despike(it, n) }
                if (h == null) {
                    status = "Terrain needs the terrain tiles: connect once (or download a Flight Pack)."
                    terrainRetryAt = System.currentTimeMillis() + RETRY_MS
                    return@execute
                }
                val m = buildMesh(h, n, north, west, step, lat, lon, sunAz, sunEl)
                terrainDetail = runCatching { addPatch(m, patchId, sunAz, sunEl) }.getOrElse { "detail failed: ${it.javaClass.simpleName}" }
                builtPatch = patchId
                ready = m
                gridCenter = lat to lon; gridSpan = span
                status = ""
                // A rebuild for the detail patch alone keeps the window, so the imagery already on the GPU still fits.
                val sameWindow = prevWindow != null && abs(prevWindow.first - north) < 1e-9 && abs(prevWindow.second - west) < 1e-9
                if (Features.isOn(AppFeature.SATELLITE) && (!sameWindow || retrySat || !hasSat)) {
                    atlasRetryAt = Long.MAX_VALUE
                    readyAtlas = buildAtlas(m)
                }
            } catch (e: Throwable) {
                status = "Terrain failed: ${e.javaClass.simpleName}"
                terrainRetryAt = System.currentTimeMillis() + RETRY_MS
            } finally { building.set(false) }
        }
    }

    /**
     * Lays the airport's detailed terrain into [m]: GLO-30 heights copied, runways, taxiways and aprons
     * flattened onto a plane fitted to the ground under them, the mid (90 m) border blended into this mesh
     * and the near (30 m) border into the mid patch; squares covered by a finer patch are left out of the
     * coarser index buffer. Returns a line for the diagnostics, null with no patch.
     */
    private fun addPatch(m: TerrainMesh, id: String?, sunAz: Double, sunEl: Double): String? {
        if (id == null) return null
        val tp = com.adityaapte.virtualcockpit.navmath.TerrainPatch
        val src = TerrainDetail.load(ctx, id) ?: return "$id: detail not saved"
        fun copy(g: com.adityaapte.virtualcockpit.navmath.HeightGrid) = com.adityaapte.virtualcockpit.navmath.HeightGrid(g.north, g.west, g.step, g.n, g.h.copyOf())
        val mid = copy(src.mid); val near = copy(src.near)
        // The patch must lie inside this mesh's window (it always does unless the aircraft is at the window's edge).
        val south = m.north - m.spanDeg; val east = m.west + m.spanDeg
        if (mid.north > m.north || mid.south < south || mid.west < m.west || mid.east > east) return "$id: outside the window"
        // Paved surfaces from the saved OpenStreetMap layouts (Flight Pack taxi step), for the flattening.
        var flat = "no layout"
        runCatching {
            val lines = ArrayList<Pair<List<Pair<Double, Double>>, Double>>(); val areas = ArrayList<List<Pair<Double, Double>>>()
            for (gid in GroundStore.savedNear(ctx, src.lat, src.lon, 15.0)) {
                val g = GroundStore.load(ctx, gid) ?: continue
                // A closed way is a mapped outline (apron, runway area, terminal, hangar); an open one a centreline with a width.
                for (f in g.features) {
                    val half = when (f.kind) { "runway" -> 45.0; "taxiway" -> 23.0; "taxilane" -> 15.0; "apron", "terminal", "hangar", "cargo" -> 0.0; else -> continue } / 2
                    if (f.closed && f.pts.size >= 4) areas += f.pts
                    else if (half > 0 && f.pts.size >= 2) lines += f.pts to (f.widthM?.div(2) ?: half)
                }
            }
            val paved = com.adityaapte.virtualcockpit.navmath.TerrainPatch.Paved(lines, areas)
            if (!paved.isEmpty) {
                val field = com.adityaapte.virtualcockpit.navmath.TerrainPatch.PavedField(paved, src.lat, src.lon, 300.0)
                val plane = tp.fitPlane(near, field, src.lat, src.lon) ?: tp.fitPlane(mid, field, src.lat, src.lon)
                if (plane != null) {
                    tp.flatten(near, field, plane); tp.flatten(mid, field, plane)
                    flat = "flat %.1f m (%d posts)".format(java.util.Locale.US, plane.at(src.lat, src.lon), plane.posts)
                }
            }
        }
        // Holes: a coarser square is dropped when all its posts lie 4 finer posts inside the finer patch; the finer
        // patch's border ring, wide enough to cover every square still drawn under it, blends into the coarser surface.
        val inset = 4.0
        val midRing = (inset + kotlin.math.ceil(m.step / mid.step) + 2).toInt()
        val nearRing = (inset + kotlin.math.ceil(mid.step / near.step) + 2).toInt()
        tp.blendEdge(mid, midRing) { la, lo -> com.adityaapte.virtualcockpit.navmath.SpotGround.meshHeight(m.h, m.n, m.north, m.west, m.step, la, lo) }
        tp.blendEdge(near, nearRing) { la, lo -> mid.meshHeight(la, lo) }
        m.idx = tp.indices(m.n, m.north, m.west, m.step) { la, lo -> mid.contains(la, lo, inset) }
        val midIdx = tp.indices(mid.n, mid.north, mid.west, mid.step) { la, lo -> near.contains(la, lo, inset) }
        val mm = buildMesh(mid.h, mid.n, mid.north, mid.west, mid.step, m.lat0, m.lon0, sunAz, sunEl, m.north, m.west, m.spanDeg, 1.0f, midIdx, true)
        val nm = buildMesh(near.h, near.n, near.north, near.west, near.step, m.lat0, m.lon0, sunAz, sunEl, m.north, m.west, m.spanDeg, 1.0f, null, true)
        m.patchMeshes = listOf(mm.verts to mm.idx, nm.verts to nm.idx)
        m.mid = mid; m.near = near; m.patchId = id
        return "$id 30/90 m, $flat"
    }

    private fun buildMesh(h: FloatArray, n: Int, north: Double, west: Double, step: Double, lat0: Double, lon0: Double,
                          sunAz: Double, sunEl: Double, uvNorth: Double = north, uvWest: Double = west,
                          uvSpan: Double = (n - 1) * step, relief: Float = 1.5f, holeIdx: IntArray? = null,
                          seaZeroOnly: Boolean = false): TerrainMesh {
        val mx = mPerDegLon(lat0)
        val v = FloatArray(n * n * VS)
        val spanDeg = (n - 1) * step
        // Light: the real sun when it is up, a soft north-west light otherwise (keeps relief readable).
        val el = Math.toRadians(if (sunEl > 5) sunEl else 45.0)
        val az = Math.toRadians(if (sunEl > 5) sunAz else 315.0)
        val lx = (cos(el) * sin(az)).toFloat(); val ly = sin(el).toFloat(); val lz = (-cos(el) * cos(az)).toFloat()
        val dx = (step * mx).toFloat(); val dz = (step * mPerDegLat).toFloat()
        fun hAt(r: Int, c: Int) = max(0f, h[r.coerceIn(0, n - 1) * n + c.coerceIn(0, n - 1)])
        for (r in 0 until n) for (c in 0 until n) {
            val lat = north - r * step; val lon = west + c * step
            val raw = h[r * n + c]
            val y = max(0f, raw)
            val i = (r * n + c) * VS
            v[i] = ((lon - lon0) * mx).toFloat(); v[i + 1] = y; v[i + 2] = (-(lat - lat0) * mPerDegLat).toFloat()
            // Normal from neighbours (exaggerated x1.5 so gentle relief still shows).
            val nx = (hAt(r, c - 1) - hAt(r, c + 1)) * relief / (2 * dx)
            val nz = (hAt(r - 1, c) - hAt(r + 1, c)) * relief / (2 * dz) * -1f
            val len = sqrt(nx * nx + 1f + nz * nz)
            val shade = (0.45f + 0.65f * max(0f, (nx * lx + ly + nz * lz) / len)).coerceIn(0.35f, 1.15f)
            // GLO-30 patches keep land below sea level (polders, Dead Sea) negative and the sea at exactly 0.
            val sea = if (seaZeroOnly) raw == 0f else raw <= 0f
            val (cr, cg, cb) = if (sea) Triple(0.10f, 0.22f, 0.36f) else tint(y)
            val s = if (sea) 1f else shade
            v[i + 3] = cr * s; v[i + 4] = cg * s; v[i + 5] = cb * s
            v[i + 6] = ((lon - uvWest) / uvSpan).toFloat(); v[i + 7] = ((uvNorth - lat) / uvSpan).toFloat(); v[i + 8] = s
        }
        val idx = holeIdx ?: com.adityaapte.virtualcockpit.navmath.TerrainPatch.indices(n, north, west, step, null)
        return TerrainMesh(lat0, lon0, v, idx, north, west, spanDeg, h, n, step)
    }

    /**
     * Satellite cells covering the mesh window, drawn into one 2048 px texture. Missing cells are
     * fetched when online (SatStore keeps them); cells still missing stay black = terrain colours.
     */
    private fun buildAtlas(m: TerrainMesh): Atlas? {
        val size = if (maxTex >= 4096) 4096 else 2048
        val ppd = size / m.spanDeg
        val south = m.north - m.spanDeg; val east = m.west + m.spanDeg
        val cells = (floor(south).toInt()..floor(m.north - 1e-9).toInt()).flatMap { la ->
            (floor(m.west).toInt()..floor(east - 1e-9).toInt()).map { lo -> la to lo }
        }.filter { it.first in -90..89 }
        val online = SatStore.online(ctx)
        var any = false
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        val cv = Canvas(bmp); cv.drawColor(android.graphics.Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val sample = when { ppd <= 280 -> 4; ppd <= 560 -> 2; else -> 1 }
        for ((la, lo) in cells) {
            val lon = Math.floorMod(lo + 180, 360) - 180
            if (!SatStore.has(ctx, la, lon)) { if (!online || !SatStore.fetch(ctx, la, lon)) continue }
            val b = SatStore.bitmap(ctx, la, lon, sample) ?: continue
            val left = ((lo - m.west) * ppd).toFloat(); val top = ((m.north - (la + 1)) * ppd).toFloat()
            cv.drawBitmap(b, null, RectF(left, top, left + ppd.toFloat(), top + ppd.toFloat()), paint)
            b.recycle(); any = true
        }
        if (cells.any { (la, lo) -> !SatStore.has(ctx, la, Math.floorMod(lo + 180, 360) - 180) })
            atlasRetryAt = System.currentTimeMillis() + 30_000
        if (!any) { bmp.recycle(); return null }
        return Atlas(bmp, m.north, m.west, cells.count { (la, lo) -> SatStore.bitmapExists(ctx, la, Math.floorMod(lo + 180, 360) - 180) })
    }

    // ---------- airport detail (1/8-degree subtiles, ~13.5 m/px) around the aircraft ----------
    private class Detail(val bmp: Bitmap, val north: Double, val west: Double, val key: Pair<Int, Int>)
    private val detailWorker = Executors.newSingleThreadExecutor()
    private val detailBusy = AtomicBoolean(false)
    @Volatile private var readyDetail: Detail? = null
    @Volatile private var detailKey: Pair<Int, Int>? = null
    private var detTex = 0
    @Volatile private var detailRetryAt = Long.MAX_VALUE
    private var det: Detail? = null    // geometry of the uploaded detail texture (bitmap recycled)

    private fun requestDetail(lat: Double, lon: Double, altM: Double) {
        if (altM > 9000 || !Features.isOn(AppFeature.SATELLITE)) return
        val key = floor(lat * 8).toInt() to floor(lon * 8).toInt()
        if ((key == detailKey && System.currentTimeMillis() < detailRetryAt) || !detailBusy.compareAndSet(false, true)) return
        detailKey = key
        detailRetryAt = Long.MAX_VALUE
        detailWorker.execute {
            try { readyDetail = buildDetail(key) } catch (_: Throwable) { } finally { detailBusy.set(false) }
        }
    }

    /** 3 x 3 detail subtiles centred on [key] into one texture; null when none exists there (no large airport). */
    private fun buildDetail(key: Pair<Int, Int>): Detail? {
        val n = if (maxTex >= 3072) 1024 else 512
        val online = SatStore.online(ctx)
        val tiles = (-1..1).flatMap { a -> (-1..1).map { b -> key.first + a to key.second + b } }
        val have = tiles.filter { (y, x) ->
            val xx = Math.floorMod(x + 1440, 2880) - 1440
            SatStore.has(ctx, y, xx, SatStore.DETAIL) || (online && SatStore.fetch(ctx, y, xx, SatStore.DETAIL))
        }
        // Not all known yet (offline, download failed): look again in 30 s; shown as soon as it is there.
        if (have.size < tiles.size) detailRetryAt = System.currentTimeMillis() + 30_000
        if (have.isEmpty()) return null
        val bmp = Bitmap.createBitmap(3 * n, 3 * n, Bitmap.Config.RGB_565)
        val cv = Canvas(bmp); cv.drawColor(android.graphics.Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var any = false
        for ((y, x) in have) {
            val b = SatStore.bitmap(ctx, y, Math.floorMod(x + 1440, 2880) - 1440, if (n == 1024) 1 else 2, SatStore.DETAIL) ?: continue
            val col = x - (key.second - 1); val row = (key.first + 1) - y
            cv.drawBitmap(b, null, RectF(col * n.toFloat(), row * n.toFloat(), (col + 1) * n.toFloat(), (row + 1) * n.toFloat()), paint)
            b.recycle(); any = true
        }
        if (!any) { bmp.recycle(); return null }
        return Detail(bmp, (key.first + 2) / 8.0, (key.second - 1) / 8.0, key)
    }

    // ---------- night city lights + stars (Grok assets2, fetched on demand at night) ----------
    private class NightBlock(val bmp: Bitmap?, val south: Int, val west: Int)
    private val nightWorker = Executors.newSingleThreadExecutor()
    private val nightBusy = AtomicBoolean(false)
    @Volatile private var readyNight: NightBlock? = null
    @Volatile private var nightKey: Pair<Int, Int>? = null
    private var nlTex = 0; private var nl: NightBlock? = null
    @Volatile private var readyStars: Bitmap? = null
    @Volatile private var starsAsked = false
    private var starTex = 0

    /** After a scenery file could not be loaded (usually offline), wait before trying again, not on every frame. */
    @Volatile private var assetRetryAt = 0L
    @Volatile private var terrainRetryAt = 0L

    /** NASA Black Marble 10-degree block under the aircraft (none over open sea), and the star map; only at night. */
    private fun requestNight(lat: Double, lon: Double, nightK: Float) {
        if (nightK <= 0f || System.currentTimeMillis() < assetRetryAt) return
        if (!starsAsked && !nightBusy.get()) {
            starsAsked = true
            nightWorker.execute {
                readyStars = runCatching { Assets2.get(ctx, "assets/sky/stars_equirect.png")?.let { BitmapFactory.decodeFile(it.path) } }.getOrNull()
                if (readyStars == null) { assetRetryAt = System.currentTimeMillis() + RETRY_MS; starsAsked = false }
            }
        }
        val key = (floor(lat / 10).toInt() * 10) to (floor(lon / 10).toInt() * 10)
        if (key == nightKey || !nightBusy.compareAndSet(false, true)) return
        nightKey = key
        nightWorker.execute {
            try {
                val (s, w) = key
                val name = "assets/night/lights_%s%02d_%s%03d.png".format(java.util.Locale.US, if (s < 0) "S" else "N", abs(s), if (w < 0) "W" else "E", abs(w))
                val f = Assets2.get(ctx, name)
                if (f == null && !Assets2.local(ctx, "$name.none").exists() && SatStore.online(ctx)) { assetRetryAt = System.currentTimeMillis() + RETRY_MS; nightKey = null }   // retry later
                readyNight = NightBlock(f?.let { BitmapFactory.decodeFile(it.path) }, s, w)
            } catch (_: Throwable) { assetRetryAt = System.currentTimeMillis() + RETRY_MS; nightKey = null } finally { nightBusy.set(false) }
        }
    }

    // ---------- terrain detail textures (Grok's assets2 section 5), on demand ----------
    @Volatile private var readyDetailTex: List<java.nio.ByteBuffer>? = null
    @Volatile private var detailTexAsked = false
    private val detTexIds = IntArray(3)

    /**
     * Nine greyscale albedo detail maps packed three per RGB texture (no alpha: Android would premultiply it):
     * A = forest canopy, grassland, cropland; B = urban, bare ground, sand; C = rock, shrubland, wetland.
     * The shader picks the class from the ground colour, since no land-cover raster ships with the app.
     */
    private fun requestTerrainTextures() {
        if (detailTexAsked || System.currentTimeMillis() < assetRetryAt) return
        detailTexAsked = true
        nightWorker.execute {
            runCatching {
                val names = listOf("forest_canopy", "grassland", "cropland", "urban", "bare_ground", "sand", "rock", "shrubland", "wetland")
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val grey = names.map { n ->
                    val f = Assets2.get(ctx, "assets/terrain/${n}_albedo.png") ?: error("missing $n")
                    val b = BitmapFactory.decodeFile(f.path, opts) ?: error("decode $n")
                    val px = IntArray(1024 * 1024)
                    val sb = if (b.width == 1024 && b.height == 1024) b else Bitmap.createScaledBitmap(b, 1024, 1024, true)
                    sb.getPixels(px, 0, 1024, 0, 0, 1024, 1024)
                    if (sb !== b) sb.recycle(); b.recycle()
                    px
                }
                readyDetailTex = (0 until 3).map { t ->
                    val buf = java.nio.ByteBuffer.allocateDirect(1024 * 1024 * 3)
                    for (i in 0 until 1024 * 1024) for (c in 0 until 3) buf.put(((grey[t * 3 + c][i] shr 16) and 0xff).toByte())
                    buf.position(0); buf
                }
            }.onFailure { assetRetryAt = System.currentTimeMillis() + RETRY_MS; detailTexAsked = false; android.util.Log.w("SpotView", "terrain textures", it) }
        }
    }

    /** Local ENU (world x east, y up, z south) to J2000 equatorial, column-major, for the star map. */
    private fun eqMatrix(lat: Double, lon: Double): FloatArray {
        val jd = System.currentTimeMillis() / 86_400_000.0 + 2_440_587.5
        val th = Math.toRadians(((280.46061837 + 360.98564736629 * (jd - 2_451_545.0) + lon) % 360 + 360) % 360)
        val ph = Math.toRadians(lat)
        val e = floatArrayOf(-sin(th).toFloat(), cos(th).toFloat(), 0f)
        val u = floatArrayOf((cos(ph) * cos(th)).toFloat(), (cos(ph) * sin(th)).toFloat(), sin(ph).toFloat())
        val n = floatArrayOf((-sin(ph) * cos(th)).toFloat(), (-sin(ph) * sin(th)).toFloat(), cos(ph).toFloat())
        return floatArrayOf(e[0], e[1], e[2], u[0], u[1], u[2], -n[0], -n[1], -n[2])
    }

    /** Elevation colour (metres): lowland green, upland olive, mountain brown, rock grey, snow. */
    private fun tint(m: Float): Triple<Float, Float, Float> {
        val stops = floatArrayOf(0f, 300f, 1200f, 2600f, 4200f)
        val cols = arrayOf(floatArrayOf(0.27f, 0.40f, 0.21f), floatArrayOf(0.40f, 0.44f, 0.26f), floatArrayOf(0.50f, 0.42f, 0.31f),
            floatArrayOf(0.53f, 0.51f, 0.50f), floatArrayOf(0.93f, 0.94f, 0.96f))
        if (m >= stops.last()) return Triple(cols.last()[0], cols.last()[1], cols.last()[2])
        var i = 0
        while (m > stops[i + 1]) i++
        val f = (m - stops[i]) / (stops[i + 1] - stops[i])
        val a = cols[i]; val b = cols[i + 1]
        return Triple(a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f)
    }

    // ---------- aircraft (procedural) ----------
    private var aVbo = 0; private var aCount = 0; private var aShape: SpotView.Shape? = null
    private var gVbo = 0; private var gCount = 0                       // same aircraft, gear down
    // Gear alone (the gear-down mesh minus the gear-up one, when it starts with it): animated, not swapped.
    private var gearOnlyVbo = 0; private var gearOnlyCount = 0; private var gearTopY = 0f
    // Hinged gear (Skunkworks rig, narrowbody): body in aVbo, one VBO per gear leg / door, posed by GearRig.
    private var rig: com.adityaapte.virtualcockpit.navmath.GearRig.Rig? = null
    private var partVbo = IntArray(0); private var partCount = IntArray(0)
    private val gearLogic = com.adityaapte.virtualcockpit.navmath.GearLogic()
    private var lightsAt: PlaneMesh.Lights? = null
    @Volatile private var studioGearM: Double? = null
    /** Where the drawn model came from ("procedural" or "asset:models/<class>.obj"), for DIAG. */
    @Volatile var modelSource = "procedural"
        private set
    private var progPts = 0; private var progShadow = 0
    private var ptsVbo = 0; private var shadowVbo = 0
    // Contrail puffs: lat, lon, alt (m), birth time (s). World-anchored so a terrain recentre does not move them.
    private val trail = ArrayDeque<DoubleArray>()
    private var trailLastS = 0.0
    // Camera spring (critically damped exponential): offsets from the aircraft, up vector and FOV.
    private var camInit = false
    private val sEye = DoubleArray(3); private val sAt = DoubleArray(3); private val sUp = doubleArrayOf(0.0, 1.0, 0.0)
    private var sFov = 55.0
    private var lastCam: SpotView.Cam? = null
    private var camSwitchNs = 0L; private var lastFrameNs = 0L
    private var shapeLen = 38.0

    // ---------- GL programs ----------
    private var progTerrain = 0; private var progPlane = 0; private var progSky = 0
    private val proj = FloatArray(16); private val view = FloatArray(16); private val vp = FloatArray(16)
    private val model = FloatArray(16); private val mvp = FloatArray(16); private val inv = FloatArray(16); private val tmp = FloatArray(16)
    private var width = 1; private var height = 1

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        progTerrain = program(TERRAIN_VS, TERRAIN_FS)
        progPlane = program(PLANE_VS, PLANE_FS)
        progSky = program(SKY_VS, SKY_FS)
        progPts = program(PTS_VS, PTS_FS)
        progShadow = program(SHADOW_VS, SHADOW_FS)
        airport.glInit()
        clouds.glInit()
        ptsVbo = 0; shadowVbo = 0; gearOnlyVbo = 0; gVbo = 0; gCount = 0; camInit = false; rig = null; partVbo = IntArray(0); partCount = IntArray(0)
        tVbo = 0; tIbo = 0; tCount = 0; mesh = null; aVbo = 0; aShape = null
        pVbo = IntArray(0); pIbo = IntArray(0); pCount = IntArray(0); builtPatch = null
        ready = null; gridCenter = null; satTex = 0; hasSat = false; readyAtlas?.bmp?.recycle(); readyAtlas = null
        detTex = 0; det = null; detailKey = null
        nlTex = 0; nl = null; nightKey = null; starTex = 0; starsAsked = false; detTexIds.fill(0); detailTexAsked = false
        val mt = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, mt, 0); maxTex = mt[0]
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        maxAniso = if ("texture_filter_anisotropic" in ext) {
            val f = FloatArray(1); GLES30.glGetFloatv(MAX_TEXTURE_MAX_ANISOTROPY_EXT, f, 0); f[0]
        } else 1f
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        // Culling is enabled only while the aircraft is drawn: its parts are closed with outward winding.
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = max(1, w); height = max(1, h)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val p0 = pose?.let { q ->
            when (light) {
                SpotView.Light.AUTO -> q
                SpotView.Light.DAY -> q.copy(sunElDeg = 50.0, sunAzDeg = if (q.sunElDeg > 15) q.sunAzDeg else 160.0)
                SpotView.Light.NIGHT -> q.copy(sunElDeg = -20.0)
            }
        }
        val night = (p0?.sunElDeg ?: 30.0)
        val (sky, horizon) = skyColours(night)
        GLES30.glClearColor(horizon[0], horizon[1], horizon[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (p0 == null) { status = NO_POSITION; labels = emptyList(); return }
        // Never below the ground: baro/ADS-B altitude on the runway can read hundreds of feet low
        // (no QNH), and the phone indoors can read below field elevation. On the ground = sits on it.
        // A bundled studio model brings its own wheel height (metadata ground plane); else the procedural one.
        val gear = studioGearM?.takeIf { aShape == p0.shape } ?: PlaneMesh.gearDepth(p0.shape)
        val g = mesh?.groundM(p0.lat, p0.lon)
        val p = p0.copy(altM = com.adityaapte.virtualcockpit.navmath.SpotGround.aircraftAltM(p0.altM, g, gear, p0.onGround))
        groundDrawn = g != null && p.altM <= g + gear + 0.01
        requestTerrain(p.lat, p.lon, p.altM)
        requestDetail(p.lat, p.lon, p.altM)
        readyDetail?.let { d -> uploadDetail(d); readyDetail = null }
        val nightGlow = (1.0 - (((p0.sunElDeg) + 4) / 12).coerceIn(0.0, 1.0)).toFloat()
        requestNight(p.lat, p.lon, nightGlow)
        readyNight?.let { b ->
            if (b.bmp != null) {
                if (nlTex == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); nlTex = t[0] }
                uploadTexture(nlTex, b.bmp)
            }
            nl = b; readyNight = null
        }
        if (p.altM - (mesh?.groundM(p.lat, p.lon) ?: 0.0) < 4000) requestTerrainTextures()
        readyDetailTex?.let { bufs ->
            GLES30.glGenTextures(3, detTexIds, 0)
            bufs.forEachIndexed { i, b ->
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, detTexIds[i])
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGB8, 1024, 1024, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, b)
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
            }
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            readyDetailTex = null
        }
        readyStars?.let { b ->
            if (starTex == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); starTex = t[0] }
            uploadTexture(starTex, b); readyStars = null
        }
        ready?.let { uploadTerrain(it); ready = null }
        readyAtlas?.let { a ->
            val cur = mesh
            if (cur != null && abs(cur.north - a.north) < 1e-9 && abs(cur.west - a.west) < 1e-9) {
                uploadAtlas(a.bmp, a.cells); readyAtlas = null
            } else if (cur != null && building.get().not() && (abs(cur.north - a.north) > 1e-9 || abs(cur.west - a.west) > 1e-9)) {
                a.bmp.recycle(); readyAtlas = null
            }
        }
        if (aShape != p.shape) buildPlane(p.shape)

        val m = mesh
        val lat0 = m?.lat0 ?: p.lat; val lon0 = m?.lon0 ?: p.lon
        val ax = ((p.lon - lon0) * mPerDegLon(lat0)); val az = (-(p.lat - lat0) * mPerDegLat)
        val ay = p.altM
        // Earth curvature: the terrain drops by d^2 / 2R away from the aircraft (shader).
        val hdg = p.headingDeg
        val aspect = width.toFloat() / height

        // Camera
        val eye = DoubleArray(3); val at = doubleArrayOf(ax, ay, az); var up = doubleArrayOf(0.0, 1.0, 0.0)
        var fov = 55.0
        val scale = shapeLen / 38.0
        when (cam) {
            SpotView.Cam.CHASE -> {
                val d = 75.0 * scale * zoom
                val yaw = Math.toRadians(hdg + 180 + yawOff); val pit = Math.toRadians(pitchOff)
                eye[0] = ax + d * cos(pit) * sin(yaw); eye[1] = ay + d * sin(pit); eye[2] = az - d * cos(pit) * cos(yaw)
            }
            SpotView.Cam.TOP -> {
                // High enough for the imagery to read: at 260 m a 13.5 m/texel image filled the screen with ~20 texels (grey blur).
                val d = 1800.0 * scale * zoom
                val yaw = Math.toRadians(hdg + 180 + yawOff)
                eye[0] = ax + d * 0.05 * sin(yaw); eye[1] = ay + d; eye[2] = az - d * 0.05 * cos(yaw)
                up = doubleArrayOf(sin(Math.toRadians(hdg + yawOff)), 0.0, -cos(Math.toRadians(hdg + yawOff)))
            }
            SpotView.Cam.WING -> {
                // A left-side window seat: looking out over the left wing, tied to the aircraft's attitude.
                val local = bodyToWorld(p, doubleArrayOf(-2.2 * scale, 1.2 * scale, -2.0 * scale))
                val look = bodyToWorld(p, doubleArrayOf(-30.0 * scale, -6.0 * scale, 14.0 * scale))
                val upB = bodyDir(p, doubleArrayOf(0.0, 1.0, 0.0))
                for (i in 0..2) { eye[i] = local[i] + doubleArrayOf(ax, ay, az)[i]; at[i] = look[i] + doubleArrayOf(ax, ay, az)[i] }
                up = upB; fov = 70.0
            }
            SpotView.Cam.TOWER -> {
                var t = towerAt
                // Near the ground (Fold test, build 225: stripes and a dark silhouette on the ground) the old spotter
                // stood 2.5 km away at 30 m above sea level, i.e. at ground level: a 2 deg lens skimming the terrain.
                // Low: a tower-like spot 350 m to the side, 90 m above its own ground. High: the 2.5 km spotter,
                // heights now above the ground rather than above sea level.
                val gPlane = m?.groundM(p.lat, p.lon)
                val low = gPlane == null || p.altM - gPlane < 300.0
                val maxNm = if (low) 1.0 else 15.0
                if (t == null || towerLow != low || com.adityaapte.virtualcockpit.navmath.distanceNm(t[0], t[1], p.lat, p.lon) > maxNm) {
                    // Low: 350 m off, 90 m up (about 14 deg down onto the plane). At 35 m up (build 227) the view still
                    // skimmed the ground at ~5 deg and the imagery streaked.
                    val g = com.adityaapte.virtualcockpit.navmath.destinationPoint(p.lat, p.lon, hdg + 60, if (low) 350.0 else 2500.0)
                    val gSpot = m?.groundM(g.lat, g.lon) ?: gPlane ?: (p.altM - 30.0)
                    val alt = if (low) gSpot + 90.0 else max(gSpot + 30.0, p.altM - 400.0)
                    t = doubleArrayOf(g.lat, g.lon, alt); towerAt = t; towerLow = low
                }
                eye[0] = (t[1] - lon0) * mPerDegLon(lat0); eye[1] = t[2]; eye[2] = -(t[0] - lat0) * mPerDegLat
                val dist = sqrt((eye[0] - ax) * (eye[0] - ax) + (eye[1] - ay) * (eye[1] - ay) + (eye[2] - az) * (eye[2] - az))
                fov = Math.toDegrees(2 * atan(45.0 * scale * zoom / max(1.0, dist))).coerceIn(1.5, 60.0)
            }
        }

        // Spring-damped camera: offsets from the aircraft, up and FOV ease towards the target, quickly
        // while orbiting and gently for ~1.5 s after a CHASE/WING/TOWER/TOP switch.
        run {
            val nowNs = System.nanoTime()
            val dt = if (lastFrameNs == 0L) 0.0 else ((nowNs - lastFrameNs) / 1e9).coerceIn(0.0, 0.1)
            lastFrameNs = nowNs
            if (cam != lastCam) { lastCam = cam; camSwitchNs = nowNs }
            val since = (nowNs - camSwitchNs) / 1e9
            val rate = if (since < 1.5) 4.5 else if (cam == SpotView.Cam.WING) 40.0 else 14.0
            val k = 1.0 - exp(-rate * dt)
            val a = doubleArrayOf(ax, ay, az)
            val jump = abs(eye[0] - a[0] - sEye[0]) + abs(eye[1] - a[1] - sEye[1]) + abs(eye[2] - a[2] - sEye[2]) > 30_000
            for (i in 0..2) {
                val te = eye[i] - a[i]; val ta = at[i] - a[i]
                if (!camInit || jump) { sEye[i] = te; sAt[i] = ta; sUp[i] = up[i] }
                else { sEye[i] += (te - sEye[i]) * k; sAt[i] += (ta - sAt[i]) * k; sUp[i] += (up[i] - sUp[i]) * k }
                eye[i] = a[i] + sEye[i]; at[i] = a[i] + sAt[i]
            }
            if (!camInit || jump) sFov = fov else sFov += (fov - sFov) * k
            camInit = true
            val ul = sqrt(sUp[0] * sUp[0] + sUp[1] * sUp[1] + sUp[2] * sUp[2])
            if (ul > 1e-3) up = doubleArrayOf(sUp[0] / ul, sUp[1] / ul, sUp[2] / ul)
            fov = sFov
        }

        // The camera never goes under the ground either (low chase, tower spot).
        var eyeGround: Double? = null
        if (m != null && cam != SpotView.Cam.WING) {
            val ge = m.groundM(lat0 - eye[2] / mPerDegLat, lon0 + eye[0] / mPerDegLon(lat0))
            eye[1] = com.adityaapte.virtualcockpit.navmath.SpotGround.cameraAltM(eye[1], ge)
            eyeGround = ge
        }
        // Pass 1: sky + terrain, far range.
        val camAlt = eye[1]
        val far = 420_000f
        // Near plane from the camera's height above the ground: a fixed 20 m clipped the ground in front of a
        // low camera, which looked like being under the terrain.
        val nearT = com.adityaapte.virtualcockpit.navmath.SpotGround.terrainNearM(camAlt, eyeGround ?: m?.groundM(p.lat, p.lon)).toFloat()
        Matrix.perspectiveM(proj, 0, fov.toFloat(), aspect, nearT, far)
        Matrix.setLookAtM(view, 0, eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat(), at[0].toFloat(), at[1].toFloat(), at[2].toFloat(),
            up[0].toFloat(), up[1].toFloat(), up[2].toFloat())
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        drawSky(sky, horizon, p)
        System.arraycopy(vp, 0, vpFar, 0, 16)
        drawSkyMarks(eye, fov, night)
        labels = makeLabels(m, lat0, lon0, eye, camAlt - (eyeGround ?: m?.groundM(p.lat, p.lon) ?: 0.0), night)
        val fogM = (40_000.0 + camAlt * 12).coerceAtMost(300_000.0)
        if (tCount > 0) {
            GLES30.glUseProgram(progTerrain)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progTerrain, "uVP"), 1, false, vp, 0)
            GLES30.glUniform3f(GLES30.glGetUniformLocation(progTerrain, "uEye"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uFog"), fogM.toFloat())
            GLES30.glUniform3f(GLES30.glGetUniformLocation(progTerrain, "uFogCol"), horizon[0], horizon[1], horizon[2])
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uLight"), dayLight(night))
            val satOn = hasSat && satTex != 0 && Features.isOn(AppFeature.SATELLITE)
            imagery = satOn
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uHasSat"), if (satOn) 1f else 0f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, satTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progTerrain, "uSat"), 0)
            val d = det
            val detOn = d != null && detTex != 0 && Features.isOn(AppFeature.SATELLITE) && p.altM < 9000 && m != null
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uHasDet"), if (detOn) 1f else 0f)
            if (detOn) {
                val mx = mPerDegLon(m!!.lat0)
                val x0 = ((d!!.west - m.lon0) * mx).toFloat(); val x1 = ((d.west + 3.0 / 8 - m.lon0) * mx).toFloat()
                val z0 = (-(d.north - m.lat0) * mPerDegLat).toFloat(); val z1 = (-(d.north - 3.0 / 8 - m.lat0) * mPerDegLat).toFloat()
                GLES30.glUniform4f(GLES30.glGetUniformLocation(progTerrain, "uDetRect"), x0, z0, 1f / (x1 - x0), 1f / (z1 - z0))
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, detTex)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progTerrain, "uDet"), 1)
            // City lights at night (Black Marble block under the aircraft), on texture unit 2.
            val nb = nl
            val nlOn = nb?.bmp != null && nlTex != 0 && m != null && nightGlow > 0f
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uNlK"), if (nlOn) nightGlow else 0f)
            if (nlOn) {
                val mx = mPerDegLon(m!!.lat0)
                val x0 = ((nb!!.west - m.lon0) * mx).toFloat(); val x1 = ((nb.west + 10 - m.lon0) * mx).toFloat()
                val z0 = (-(nb.south + 10 - m.lat0) * mPerDegLat).toFloat(); val z1 = (-(nb.south - m.lat0) * mPerDegLat).toFloat()
                GLES30.glUniform4f(GLES30.glGetUniformLocation(progTerrain, "uNlRect"), x0, z0, 1f / (x1 - x0), 1f / (z1 - z0))
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nlTex)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progTerrain, "uNl"), 2)
            val texOn = detTexIds[0] != 0
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progTerrain, "uHasTex"), if (texOn) 1f else 0f)
            for (i in 0 until 3) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3 + i)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (texOn) detTexIds[i] else 0)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(progTerrain, "uTx$i"), 3 + i)
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            val st = VS * 4
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, tVbo)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, st, 0)
            GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, st, 12)
            GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, st, 24)
            GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, st, 32)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, tIbo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, tCount, GLES30.GL_UNSIGNED_INT, 0)
            drawPatches(true)
            GLES30.glDisableVertexAttribArray(2); GLES30.glDisableVertexAttribArray(3)
            for (u in 5 downTo 2) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + u); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0) }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        }

        // Pass 1b: synthetic-vision airports. A near-range depth pass of the terrain first (colour off), so
        // pavement sits on the ground with fine depth precision and hills still hide what is behind them.
        val aptOn = m != null && tCount > 0 && Features.isOn(AppFeature.AIRPORT_3D)
        if (aptOn) airport.update(m!!, m.lat0, m.lon0, m.spanDeg / 2) { la, lo -> m.groundM(la, lo) }
        airports3d = aptOn && airport.hasGeometry
        val eyeAgl = (camAlt - (eyeGround ?: g ?: 0.0)).coerceAtLeast(1.0)
        if (airports3d && eyeAgl < 15_000) {
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            Matrix.perspectiveM(proj, 0, fov.toFloat(), aspect, (eyeAgl * 0.25).coerceIn(0.5, 2000.0).toFloat(), 60_000f)
            Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
            GLES30.glColorMask(false, false, false, false)
            GLES30.glUseProgram(progTerrain)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progTerrain, "uVP"), 1, false, vp, 0)
            GLES30.glUniform3f(GLES30.glGetUniformLocation(progTerrain, "uEye"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, tVbo)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, VS * 4, 0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, tIbo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, tCount, GLES30.GL_UNSIGNED_INT, 0)
            drawPatches(false)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
            GLES30.glColorMask(true, true, true, true)
            val sElA = Math.toRadians(max(night, 8.0)); val sAzA = Math.toRadians(p.sunAzDeg)
            val sunA = floatArrayOf((cos(sElA) * sin(sAzA)).toFloat(), sin(sElA).toFloat(), (-cos(sElA) * cos(sAzA)).toFloat())
            val nightK = (1.0 - ((night + 4) / 12).coerceIn(0.0, 1.0)).toFloat()
            airport.draw(vp, eye, fogM.toFloat(), horizon, dayLight(night), sunA, sunColour(night), nightK)
            val al = airport.lights
            if (nightK > 0.05f && al.isNotEmpty()) {
                val lit = al.copyOf()
                for (i in 6 until lit.size step 8) lit[i] = nightK
                drawPoints(lit, vp, fov, additive = true)
            }
            // PAPI lamps show day and night, red or white from where the camera sits on the approach.
            // Colour from the aircraft's own eye (about 4 m above its reference point), not the camera: the chase
            // camera sits well above the glide path and saw all white (Fold test, build 232).
            // Normal blending by day: additive red over sunlit concrete saturated to white (build 236 read all white).
            val pilotEye = doubleArrayOf(ax, ay + 4.0, az)
            drawPoints(airport.papiLights(pilotEye, eye, nightK), vp, fov, additive = nightK > 0.5f)
            if (BuildConfig.DEBUG && ++papiFrame % 30 == 0) {
                papiDiag = airport.papiDiag(pilotEye)?.let { "$it · pose alt %.1fm raw %.1fm · demo gnd %s".format(java.util.Locale.US, p.altM, p0.altM, GroundDemo.aimGroundM?.let { g -> "%.1fm".format(java.util.Locale.US, g) } ?: "-") }
                papiDiag?.let { android.util.Log.i("PapiDiag", it) }
            }
        }

        // Pass 2: the aircraft with a near range of its own (sharp depth up close). GL state is put back to the
        // defaults first, so no earlier layer (airports, kit, sprites) can leak into the aircraft's shading.
        GLES30.glColorMask(true, true, true, true); GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
        for (u in 3 downTo 0) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + u); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0) }
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        val near = if (cam == SpotView.Cam.WING) 0.3f else 1f
        Matrix.perspectiveM(proj, 0, fov.toFloat(), aspect, near, 20_000f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, ax.toFloat(), ay.toFloat(), az.toFloat())
        Matrix.rotateM(model, 0, (-hdg).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(model, 0, p.pitchDeg.toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(model, 0, (-p.rollDeg).toFloat(), 0f, 0f, 1f)
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        val agl = p.altM - (g ?: 0.0) - gear
        val tS = android.os.SystemClock.elapsedRealtime() / 1000.0
        val dayL = dayLight(night)

        // Soft contact shadow on the ground under the aircraft, fading out by 150 m above it.
        if (g != null && agl < 150.0) drawShadow(ax, g, az, hdg, (1.0 - agl / 150.0).coerceIn(0.0, 1.0) * 0.55 * dayL)

        GLES30.glUseProgram(progPlane)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uMVP"), 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uModel"), 1, false, model, 0)
        val sEl = Math.toRadians(max(p.sunElDeg, 8.0)); val sAz = Math.toRadians(p.sunAzDeg)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPlane, "uSun"), (cos(sEl) * sin(sAz)).toFloat(), sin(sEl).toFloat(), (-cos(sEl) * cos(sAz)).toFloat())
        // The aircraft keeps a floodlit floor at night (it was a dark shape against the night sky in TOWER, build 232).
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPlane, "uLight"), max(dayL, 0.8f))
        // Night: an even "apron floodlight" on the aircraft, so it reads as a lit shape, not a silhouette.
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPlane, "uFlood"), (0.55 * (1.0 - ((night + 4) / 12).coerceIn(0.0, 1.0))).toFloat())
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPlane, "uEye"), eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat())
        val sc = sunColour(night)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPlane, "uSunCol"), sc[0], sc[1], sc[2])
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPlane, "uSky"), sky[0], sky[1], sky[2])
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progPlane, "uHor"), horizon[0], horizon[1], horizon[2])
        // Landing gear by flight state (GearLogic): down on the ground, up ~3 s after lift-off once climbing past
        // 50 ft, down below 2,000 ft on the approach or slow and descending; 8 s travel. Wheels on the ground =
        // within 2 m of the drawn ground.
        val gearPos = gearLogic.update(tS, agl < 2.0, agl * 3.28084, p.vsFpm, p.gsKt, p.approach)
        val hinged = rig
        val animated = hinged == null && gearOnlyVbo != 0
        val gearDown = hinged == null && !animated && gearPos > 0.5 && gVbo != 0
        GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK); GLES30.glFrontFace(GLES30.GL_CCW)
        fun drawMesh(vbo: Int, count: Int) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 36, 0)
            GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 36, 12)
            GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 36, 24)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        }
        drawMesh(if (gearDown) gVbo else aVbo, if (gearDown) gCount else aCount)
        if (hinged != null) {
            // Each leg and door swings about its hinge: doors open, gear travels, doors close (t 0 = down, 1 = up).
            val t = 1.0 - gearPos
            val pm = FloatArray(16); val pmvp = FloatArray(16)
            hinged.parts.forEachIndexed { i, part ->
                if (com.adityaapte.virtualcockpit.navmath.GearRig.hidden(part, p.type)) return@forEachIndexed
                Matrix.multiplyMM(pm, 0, model, 0, com.adityaapte.virtualcockpit.navmath.GearRig.matrix(part, t), 0)
                Matrix.multiplyMM(pmvp, 0, vp, 0, pm, 0)
                GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uMVP"), 1, false, pmvp, 0)
                GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uModel"), 1, false, pm, 0)
                drawMesh(partVbo[i], partCount[i])
            }
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uMVP"), 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uModel"), 1, false, model, 0)
        }
        if (animated && gearPos > 0.02) {
            // Retraction: the legs fold up into the wells (scaled towards the top of the gear about its attach height).
            val gm = FloatArray(16); val gmvp = FloatArray(16)
            System.arraycopy(model, 0, gm, 0, 16)
            Matrix.translateM(gm, 0, 0f, gearTopY, 0f)
            Matrix.scaleM(gm, 0, 1f, gearPos.toFloat().coerceAtLeast(0.05f), 1f)
            Matrix.translateM(gm, 0, 0f, -gearTopY, 0f)
            Matrix.multiplyMM(gmvp, 0, vp, 0, gm, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uMVP"), 1, false, gmvp, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uModel"), 1, false, gm, 0)
            drawMesh(gearOnlyVbo, gearOnlyCount)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uMVP"), 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPlane, "uModel"), 1, false, model, 0)
        }
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        // Contrails at cruise (jets above 7,500 m), then the aircraft's lights.
        updateTrail(p, ax, ay, az, lat0, lon0, tS)
        drawTrail(lat0, lon0, fov, tS, dayL)
        drawLights(p, agl, fov, tS, night)
        if (m != null) runCatching {
            clouds.draw(vp, eye, p.lat, p.lon, m.lat0, m.lon0, { la, lo -> m.groundM(la, lo) }, night, max(dayLight(night), 0.15f), fogM.toFloat(), horizon)
        }

        val dump = dumpTo
        if (diagOn || dump != null) {
            if (++diagFrame % 15 == 0 || dump != null) {
                diag = diagText(p0, p, m, eye, at, fov, nearT, far, g, lat0, lon0)
                if (diagOn) android.util.Log.i("SpotDiag", diag.replace("\n", " | "))
            }
            if (dump != null) { dumpTo = null; dumpFrame(dump) }
        }
    }

    /** Everything needed to tell data problems from drawing problems, for one frame. */
    private fun diagText(p0: SpotView.Pose, p: SpotView.Pose, m: TerrainMesh?, eye: DoubleArray, at: DoubleArray, fov: Double,
                         near: Float, far: Float, gModel: Double?, lat0: Double, lon0: Double): String {
        val f = { v: Double? -> if (v == null) "null" else "%.1f".format(java.util.Locale.US, v) }
        val mx = mPerDegLon(lat0)
        val eyeLat = lat0 - eye[2] / mPerDegLat; val eyeLon = lon0 + eye[0] / mx
        val gEyeBil = m?.bilinearM(eyeLat, eyeLon)
        val gEyeTri = m?.let { triHeight(it, eyeLat, eyeLon) }
        val sb = StringBuilder()
        sb.append("CAM ${cam.name} eye x=${f(eye[0])} y(alt m)=${f(eye[1])} z=${f(eye[2])} @ %.5f,%.5f".format(java.util.Locale.US, eyeLat, eyeLon))
        sb.append("\nTERRAIN under eye: bilinear ${f(gEyeBil)} m, mesh triangle ${f(gEyeTri)} m -> eye AGL ${f(gEyeTri?.let { eye[1] - it })} m")
        sb.append("\nMODEL reported ${f(p0.altM)} m (${f(p0.altM * 3.28084)} ft) drawn ${f(p.altM)} m, terrain under model ${f(gModel)} m (tri ${f(m?.let { triHeight(it, p.lat, p.lon) })}), onGround flag ${p0.onGround}")
        sb.append("\nPLANES near ${"%.2f".format(java.util.Locale.US, near)} m far ${far.toInt()} m fov ${f(fov)} view ${width}x$height")
        sb.append("\nTERRAIN DETAIL ${terrainDetail ?: "none"} (want ${wantPatch ?: "none"})")
        if (m != null) sb.append("\nMESH north ${m.north} west ${m.west} n ${m.n} step ${"%.5f".format(java.util.Locale.US, m.step)} h min ${f(m.h.minOrNull()?.toDouble())} max ${f(m.h.maxOrNull()?.toDouble())} m centre %.4f,%.4f".format(java.util.Locale.US, m.lat0, m.lon0))
        // Where the ground under the model and a point 1 km straight up land on screen (NDC; y>0 = upper half).
        fun ndc(x: Double, y: Double, z: Double): String {
            val v = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat(), 1f); val o = FloatArray(4)
            Matrix.multiplyMV(o, 0, vp, 0, v, 0)
            return if (o[3] <= 0f) "behind camera (w=${"%.1f".format(java.util.Locale.US, o[3])})" else "x=%.2f y=%.2f".format(java.util.Locale.US, o[0] / o[3], o[1] / o[3])
        }
        val gm = gModel ?: 0.0
        sb.append("\nSCREEN ground under model ${ndc(at[0], gm, at[2])} · sky point 1 km up ${ndc(at[0], gm + 1000, at[2])}")
        // Imagery: which texture covers the model, its texel size, and texels per screen pixel there.
        val dist = sqrt((eye[0] - at[0]).let { it * it } + (eye[1] - at[1]).let { it * it } + (eye[2] - at[2]).let { it * it })
        val mPerPx = dist * 2 * kotlin.math.tan(Math.toRadians(fov / 2)) / max(1, height)
        if (m != null && hasSat && satSize > 0) {
            val mPerTex = m.spanDeg * mPerDegLat / satSize
            sb.append("\nBASE atlas ${satSize}px over ${"%.2f".format(java.util.Locale.US, m.spanDeg)} deg, ${satCells} cells with imagery, uv %.4f,%.4f, %.1f m/texel, %.2f m/screen px -> %.2f texels/px (mip ~%.1f)".format(
                java.util.Locale.US, (p.lon - m.west) / m.spanDeg, (m.north - p.lat) / m.spanDeg, mPerTex, mPerPx, mPerPx / mPerTex,
                max(0.0, ln(mPerPx / mPerTex) / ln(2.0))))
        } else sb.append("\nBASE atlas none (hasSat=$hasSat)")
        val d = det
        if (d != null && detSize > 0) {
            val u = (p.lon - d.west) / (3.0 / 8); val v = (d.north - p.lat) / (3.0 / 8)
            val mPerTex = (3.0 / 8) * mPerDegLat / detSize
            sb.append("\nDETAIL key ${d.key.first}_${d.key.second} ${detSize}px over 0.375 deg, uv %.3f,%.3f inside=%b, %.1f m/texel -> %.2f texels/px (mip ~%.1f), drawn=%b".format(
                java.util.Locale.US, u, v, u in 0.0..1.0 && v in 0.0..1.0, mPerTex, mPerPx / mPerTex, max(0.0, ln(mPerPx / mPerTex) / ln(2.0)), p.altM < 9000))
        } else sb.append("\nDETAIL none (key ${detailKey?.let { "${it.first}_${it.second}" }}, retry in ${((detailRetryAt - System.currentTimeMillis()) / 1000).coerceAtMost(9999)} s)")
        return sb.toString()
    }

    /** Height of the actual mesh triangle (same split as the index buffer) at a point. */
    private fun triHeight(m: TerrainMesh, lat: Double, lon: Double): Double? {
        val r = (m.north - lat) / m.step; val c = (lon - m.west) / m.step
        if (r < 0 || c < 0 || r >= m.n - 1 || c >= m.n - 1) return null
        val r0 = floor(r).toInt(); val c0 = floor(c).toInt(); val fr = r - r0; val fc = c - c0
        fun hh(rr: Int, cc: Int) = max(0f, m.h[rr * m.n + cc]).toDouble()
        val a = hh(r0, c0); val b = hh(r0, c0 + 1); val dd = hh(r0 + 1, c0); val e = hh(r0 + 1, c0 + 1)
        return if (fr + fc <= 1.0) a + (b - a) * fc + (dd - a) * fr else e + (dd - e) * (1 - fc) + (b - e) * (1 - fr)
    }

    /** Saves the frame as PNG plus the diagnostic text (adb pull from Android/data/<package>/files/diag). */
    private fun dumpFrame(path: String) {
        runCatching {
            val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buf)
            val flip = android.graphics.Matrix().apply { postScale(1f, -1f, width / 2f, height / 2f) }
            val out = Bitmap.createBitmap(bmp, 0, 0, width, height, flip, false)
            val text = diag + "\n" + diagData
            worker.execute {
                runCatching {
                    java.io.File("$path.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    java.io.File("$path.txt").writeText(text)
                }
                bmp.recycle(); out.recycle()
            }
        }
    }

    // Night keeps the ground readable (moonlit), never crushed to black.
    private fun dayLight(sunEl: Double) = (0.5 + 0.5 * ((sunEl + 8) / 16).coerceIn(0.0, 1.0)).toFloat()

    /** Zenith and horizon colours: day blue, dusk orange, night dark. */
    private fun skyColours(sunEl: Double): Pair<FloatArray, FloatArray> {
        val day = (floatArrayOf(0.20f, 0.42f, 0.78f) to floatArrayOf(0.70f, 0.80f, 0.90f))
        val dusk = (floatArrayOf(0.16f, 0.20f, 0.40f) to floatArrayOf(0.92f, 0.60f, 0.38f))
        val night = (floatArrayOf(0.01f, 0.02f, 0.06f) to floatArrayOf(0.05f, 0.07f, 0.13f))
        fun mix(a: FloatArray, b: FloatArray, f: Float) = FloatArray(3) { a[it] + (b[it] - a[it]) * f }
        return when {
            sunEl >= 8 -> day
            sunEl >= -2 -> { val f = ((8 - sunEl) / 10).toFloat(); mix(day.first, dusk.first, f) to mix(day.second, dusk.second, f) }
            sunEl >= -10 -> { val f = ((-2 - sunEl) / 8).toFloat(); mix(dusk.first, night.first, f) to mix(dusk.second, night.second, f) }
            else -> night
        }
    }

    private fun drawSky(sky: FloatArray, horizon: FloatArray, p: SpotView.Pose) {
        Matrix.invertM(inv, 0, vp, 0)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(progSky)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progSky, "uInv"), 1, false, inv, 0)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progSky, "uZen"), sky[0], sky[1], sky[2])
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progSky, "uHor"), horizon[0], horizon[1], horizon[2])
        val sEl = Math.toRadians(p.sunElDeg); val sAz = Math.toRadians(p.sunAzDeg)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(progSky, "uSun"), (cos(sEl) * sin(sAz)).toFloat(), sin(sEl).toFloat(), (-cos(sEl) * cos(sAz)).toFloat())
        // Stars once the sun is 6 deg down (civil dusk), full by -12.
        val starK = if (starTex != 0) ((-p.sunElDeg - 6.0) / 6.0).coerceIn(0.0, 1.0).toFloat() else 0f
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progSky, "uStarK"), starK)
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(progSky, "uEq"), 1, false, eqMatrix(p.lat, p.lon), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (starK > 0f) starTex else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progSky, "uStars"), 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /**
     * The detail patches over the coarse terrain (program and uniforms already set). Each finer level is pulled
     * towards the camera with a polygon offset in the colour pass, so it wins where it overlaps the coarser mesh round its hole.
     */
    private fun drawPatches(colour: Boolean) {
        if (pVbo.isEmpty() || !Features.isOn(AppFeature.TERRAIN_3D)) return
        val st = VS * 4
        // Colour pass only: the depth pass under the airport layer must hold the true surface, or the offset
        // (large at grazing angles with its near plane) lifts the ground over the runway and taxiway paint.
        if (colour) GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        for (i in pVbo.indices) {
            if (colour) GLES30.glPolygonOffset(-1f * (i + 1), -4f * (i + 1))
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pVbo[i])
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, st, 0)
            if (colour) {
                GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, st, 12)
                GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, st, 24)
                GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, st, 32)
            }
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, pIbo[i])
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, pCount[i], GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glPolygonOffset(0f, 0f)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
    }

    private fun uploadTerrain(m: TerrainMesh) {
        if (tVbo == 0) { val b = IntArray(2); GLES30.glGenBuffers(2, b, 0); tVbo = b[0]; tIbo = b[1] }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, tVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.verts.size * 4, fb(m.verts), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, tIbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.idx.size * 4, ib(m.idx), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        tCount = m.idx.size
        if (pVbo.isNotEmpty()) { GLES30.glDeleteBuffers(pVbo.size, pVbo, 0); GLES30.glDeleteBuffers(pIbo.size, pIbo, 0) }
        val pm = m.patchMeshes
        pVbo = IntArray(pm.size).also { if (it.isNotEmpty()) GLES30.glGenBuffers(it.size, it, 0) }
        pIbo = IntArray(pm.size).also { if (it.isNotEmpty()) GLES30.glGenBuffers(it.size, it, 0) }
        pCount = IntArray(pm.size) { pm[it].second.size }
        for (i in pm.indices) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pVbo[i])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, pm[i].first.size * 4, fb(pm[i].first), GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, pIbo[i])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, pm[i].second.size * 4, ib(pm[i].second), GLES30.GL_STATIC_DRAW)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0); GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        // A new window: the old imagery no longer lines up until its atlas arrives.
        if (mesh == null || abs(mesh!!.north - m.north) > 1e-9 || abs(mesh!!.west - m.west) > 1e-9) hasSat = false
        mesh = m
        drawnGround = { la, lo -> m.groundM(la, lo) }
    }

    private var satSize = 0; private var satCells = 0; private var detSize = 0
    private fun uploadAtlas(b: Bitmap, cells: Int = 0) {
        satSize = b.width; satCells = cells
        if (satTex == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); satTex = t[0] }
        uploadTexture(satTex, b)
        hasSat = true
    }

    private fun uploadDetail(d: Detail) {
        detSize = d.bmp.width
        if (detTex == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); detTex = t[0] }
        uploadTexture(detTex, d.bmp)
        det = d
    }

    /** Trilinear + anisotropic filtering (sharp at the low grazing angles of a chase view). */
    private fun uploadTexture(tex: Int, b: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (maxAniso > 1f) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, TEXTURE_MAX_ANISOTROPY_EXT, maxAniso.coerceAtMost(16f))
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        b.recycle()
    }

    private fun buildPlane(s: SpotView.Shape) {
        // Bundled studio model if present (assets/models/<class>.obj), else the procedural mesh.
        val (up, src) = AircraftModels.load(ctx, s, gearDown = false)
        val (down, _) = AircraftModels.load(ctx, s, gearDown = true)
        modelSource = src
        // Studio models carry exact light / contrail / wheel anchors in models/<class>_metadata.json.
        val meta = if (src.startsWith("asset:")) AircraftModels.studioMeta(ctx, s) else null
        shapeLen = meta?.lengthM ?: PlaneMesh.length(s)
        lightsAt = meta?.lights ?: PlaneMesh.lights(s)
        studioGearM = meta?.gearDepthM
        if (aVbo == 0) { val x = IntArray(2); GLES30.glGenBuffers(2, x, 0); aVbo = x[0]; gVbo = x[1] }
        if (gVbo == 0) { val x = IntArray(1); GLES30.glGenBuffers(1, x, 0); gVbo = x[0] }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, aVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, up.size * 4, fb(up), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, down.size * 4, fb(down), GLES30.GL_STATIC_DRAW)
        // Gear-only mesh: when the gear-down mesh is the gear-up one plus extra triangles (bundled *_gear.obj adds
        // "landing_gear" groups after the airframe; the procedural mesh appends its gear), the extra part animates.
        val prefix = down.size > up.size && (0 until up.size).all { down[it] == up[it] }
        gearOnlyCount = 0
        if (prefix) {
            val gearOnly = down.copyOfRange(up.size, down.size)
            if (gearOnlyVbo == 0) { val x = IntArray(1); GLES30.glGenBuffers(1, x, 0); gearOnlyVbo = x[0] }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gearOnlyVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, gearOnly.size * 4, fb(gearOnly), GLES30.GL_STATIC_DRAW)
            gearOnlyCount = gearOnly.size / 9
            var top = -Float.MAX_VALUE; var i = 1
            while (i < gearOnly.size) { top = maxOf(top, gearOnly[i]); i += 9 }
            gearTopY = top
        } else if (gearOnlyVbo != 0) { val x = intArrayOf(gearOnlyVbo); GLES30.glDeleteBuffers(1, x, 0); gearOnlyVbo = 0 }
        aCount = up.size / 9; gCount = down.size / 9
        // Hinged gear for the narrowbody: the body (with wheel wells) replaces the gear-up mesh.
        if (partVbo.isNotEmpty()) { GLES30.glDeleteBuffers(partVbo.size, partVbo, 0); partVbo = IntArray(0); partCount = IntArray(0) }
        rig = null
        val h = if (s == SpotView.Shape.NARROW) AircraftModels.loadHinged(ctx) else null
        if (h != null) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, aVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, h.body.size * 4, fb(h.body), GLES30.GL_STATIC_DRAW)
            aCount = h.body.size / 9
            partVbo = IntArray(h.parts.size).also { GLES30.glGenBuffers(it.size, it, 0) }
            partCount = IntArray(h.parts.size) { h.parts[it].size / 9 }
            h.parts.forEachIndexed { i, m ->
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, partVbo[i])
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.size * 4, fb(m), GLES30.GL_STATIC_DRAW)
            }
            rig = h.rig
            modelSource = "asset:models/aircraft_manifest.json"
        }
        if (BuildConfig.DEBUG) android.util.Log.i("VCSmoke", "gear mesh ${s}: up=${up.size / 9} down=${down.size / 9} animated=$prefix hinged=${h?.parts?.size ?: 0}")
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        aShape = s
        trail.clear()
    }

    /** Sun/moon light colour: white by day, warm at dusk, dim blue moonlight at night. */
    private fun sunColour(sunEl: Double): FloatArray {
        val day = floatArrayOf(1.0f, 0.97f, 0.92f); val dusk = floatArrayOf(1.0f, 0.62f, 0.38f); val moon = floatArrayOf(0.30f, 0.36f, 0.52f)
        fun mix(a: FloatArray, b: FloatArray, f: Double) = FloatArray(3) { (a[it] + (b[it] - a[it]) * f.coerceIn(0.0, 1.0)).toFloat() }
        return when { sunEl >= 10 -> day; sunEl >= -2 -> mix(dusk, day, (sunEl + 2) / 12); else -> mix(moon, dusk, (sunEl + 10) / 8) }
    }

    /** Projects a world point with the far-range matrix of this frame: surface pixels and clip w, or null if behind. */
    private fun project(x: Double, y: Double, z: Double): FloatArray? {
        pv[0] = x.toFloat(); pv[1] = y.toFloat(); pv[2] = z.toFloat(); pv[3] = 1f
        Matrix.multiplyMV(pc, 0, vpFar, 0, pv, 0)
        val w = pc[3]
        if (w <= 1f) return null
        val nx = pc[0] / w; val ny = pc[1] / w
        if (nx < -1.05f || nx > 1.05f || ny < -1.05f || ny > 1.05f) return null
        return floatArrayOf((nx + 1f) / 2f * width, (1f - ny) / 2f * height, w)
    }

    private fun skyDir(altDeg: Double, azDeg: Double): DoubleArray {
        val a = Math.toRadians(altDeg); val z = Math.toRadians(azDeg)
        return doubleArrayOf(cos(a) * sin(z), sin(a), -cos(a) * cos(z))
    }

    /** How strongly a sky object shows: stars only in a dark sky, the Moon by day too (faint). */
    private fun skyAlpha(k: SkyMark, sunEl: Double): Float {
        val nf = com.adityaapte.virtualcockpit.navmath.Sky.nightFactor(sunEl).toFloat()
        return when (k.kind) {
            SkyMark.MOON -> max(nf, if (sunEl < 30) 0.35f else 0.2f)
            SkyMark.PLANET -> if (k.mag < -3) max(nf, if (sunEl < 0) 0.5f else 0f) else nf
            else -> nf * (0.35f + ((3.5 - k.mag) * 0.2).toFloat()).coerceIn(0.3f, 1f)
        }
    }

    /**
     * Window planetarium: each object a soft point 200 km out along its true direction (inside the far plane,
     * no depth writes), drawn before the terrain so hills and the Earth's curve hide what has set.
     */
    private fun drawSkyMarks(eye: DoubleArray, fov: Double, sunEl: Double) {
        val marks = skyMarks
        if (marks.isEmpty()) return
        val uPx = pxPerMetreAtUnitW(fov)
        val out = FloatArray(marks.size * 8); var n = 0
        val r = 200_000.0
        for (k in marks) {
            // The star map texture already holds the stars, and the clouds kit draws the Moon with its phase at night.
            if (k.kind == SkyMark.STAR && starTex != 0) continue
            if (k.kind == SkyMark.MOON && sunEl < 2 && clouds.hasMoon) continue
            val a = skyAlpha(k, sunEl)
            if (a < 0.03f) continue
            val d = skyDir(k.altDeg, k.azDeg)
            val x = eye[0] + d[0] * r; val y = eye[1] + d[1] * r; val z = eye[2] + d[2] * r
            val s = project(x, y, z) ?: continue
            val px = when (k.kind) {
                SkyMark.MOON -> 22f
                SkyMark.SAT -> 5f
                SkyMark.PLANET -> ((4.6 - k.mag) * 1.6 + 1).toFloat().coerceIn(4f, 12f)
                else -> ((4.6 - k.mag) * 1.6).toFloat().coerceIn(2f, 10f)
            }
            out[n++] = x.toFloat(); out[n++] = y.toFloat(); out[n++] = z.toFloat()
            out[n++] = k.r; out[n++] = k.g; out[n++] = k.b; out[n++] = a
            out[n++] = px * s[2] / uPx
        }
        if (n > 0) drawPoints(out.copyOf(n), vpFar, fov, additive = true)
    }

    /**
     * City names out to the horizon and the names of the bright sky objects, kept apart on screen
     * (sky first, then cities biggest first). Only what is in front of the camera and above the horizon.
     */
    private fun makeLabels(m: TerrainMesh?, lat0: Double, lon0: Double, eye: DoubleArray, eyeAgl: Double, sunEl: Double): List<SpotLabel> {
        val cities = cityMarks; val sky = skyMarks
        if (cities.isEmpty() && sky.isEmpty()) return emptyList()
        val tp = labelTextPx
        val boxes = ArrayList<FloatArray>()
        val out = ArrayList<SpotLabel>()
        fun fits(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
            if (x0 < 0 || x1 > width || y0 < 0 || y1 > height) return false
            for (b in boxes) if (x0 < b[2] && x1 > b[0] && y0 < b[3] && y1 > b[1]) return false
            boxes += floatArrayOf(x0, y0, x1, y1); return true
        }
        if (com.adityaapte.virtualcockpit.navmath.Sky.nightFactor(sunEl) > 0.3) {
            val named = sky.filter { it.kind != SkyMark.STAR || it.mag < 1.0 }
                .sortedWith(compareBy<SkyMark> { if (it.kind == SkyMark.STAR) 1 else 0 }.thenBy { it.mag })
            for (k in named) {
                val d = skyDir(k.altDeg, k.azDeg)
                val s = project(eye[0] + d[0] * 200_000, eye[1] + d[1] * 200_000, eye[2] + d[2] * 200_000) ?: continue
                val w = SpotLabels.boxW(k.name, tp * 0.9f)
                if (fits(s[0] + tp * 0.5f, s[1] - tp * 0.6f, s[0] + tp * 0.6f + w, s[1] + tp * 0.6f))
                    out += SpotLabel(k.name, s[0], s[1], if (k.kind == SkyMark.SAT) SpotLabel.SAT else SpotLabel.SKY, skyAlpha(k, sunEl).coerceAtLeast(0.6f))
            }
        }
        if (cities.isNotEmpty()) {
            val mx = mPerDegLon(lat0)
            val horizonM = sqrt(2 * 6_371_000.0 * eyeAgl.coerceAtLeast(2.0)) + 25_000
            var shown = 0
            for (c in cities) {
                if (shown >= 14) break
                val x = (c.lon - lon0) * mx; val z = -(c.lat - lat0) * mPerDegLat
                val dx = x - eye[0]; val dz = z - eye[2]; val dd = dx * dx + dz * dz
                val dist = sqrt(dd)
                if (dist > horizonM || dist < 1_500) continue
                // Same Earth curvature as the terrain shader, so the dot sits on the drawn ground.
                val y = (m?.groundM(c.lat, c.lon) ?: 0.0) - dd / 12_742_000.0 + 20
                val s = project(x, y, z) ?: continue
                val big = c.population >= 1_000_000
                val w = SpotLabels.boxW(c.name, if (big) tp * 1.1f else tp)
                val h = SpotLabels.boxH(if (big) tp * 1.1f else tp)
                if (!fits(s[0] - w / 2, s[1] - h, s[0] + w / 2, s[1] + tp * 0.2f)) continue
                val a = (1.0 - 0.45 * dist / horizonM).toFloat()
                out += SpotLabel(c.name, s[0], s[1], if (big) SpotLabel.BIG_CITY else SpotLabel.CITY, a)
                shown++
            }
        }
        return out
    }

    private fun pxPerMetreAtUnitW(fov: Double) = (height / (2.0 * kotlin.math.tan(Math.toRadians(fov) / 2))).toFloat()

    /** Draws point sprites: x y z r g b a size(m) per point, [additive] for lights. */
    private fun drawPoints(data: FloatArray, matrix: FloatArray, fov: Double, additive: Boolean) {
        if (data.isEmpty()) return
        if (ptsVbo == 0) { val x = IntArray(1); GLES30.glGenBuffers(1, x, 0); ptsVbo = x[0] }
        GLES30.glUseProgram(progPts)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progPts, "uMVP"), 1, false, matrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progPts, "uPx"), pxPerMetreAtUnitW(fov))
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ptsVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb(data), GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 32, 12)
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, 32, 28)
        GLES30.glEnable(GLES30.GL_BLEND)
        if (additive) GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE) else GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, data.size / 8)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /**
     * Nav lights (port red, starboard green, tail white), red anti-collision beacons (top/bottom,
     * alternating 1 Hz), white double-flash wingtip strobes and landing lights below 2,500 m AGL.
     * Glow sizes are in metres, bigger at night when they matter.
     */
    private fun drawLights(p: SpotView.Pose, agl: Double, fov: Double, tS: Double, sunEl: Double) {
        val L = lightsAt ?: return
        val nightK = (1.0 - ((sunEl + 4) / 12).coerceIn(0.0, 1.0)).toFloat()   // 0 day .. 1 night
        val base = L.len / 38f
        val out = ArrayList<Float>(96)
        // Aircraft lights at about half the glow and half the brightness (Aditya, 16 Dec: nav lights and strobes
        // "a bit overpowering"). Airport lighting is drawn elsewhere and unchanged.
        val k = AIRCRAFT_LIGHT_K
        fun put(b: FloatArray, r: Float, g: Float, bl: Float, a: Float, size: Float) {
            out += b[0]; out += b[1]; out += b[2]; out += r; out += g; out += bl; out += a * k; out += size * k
        }
        val nav = (1.4f + 2.6f * nightK) * base
        put(L.navLeft, 1f, 0.12f, 0.10f, 1f, nav)
        put(L.navRight, 0.15f, 1f, 0.35f, 1f, nav)
        put(L.navTail, 1f, 1f, 1f, 0.9f, nav * 0.8f)
        val beat = tS % 1.0
        if (beat < 0.12) put(L.beaconTop, 1f, 0.10f, 0.05f, 1f, (2.2f + 3.5f * nightK) * base)
        if (beat in 0.5..0.62) put(L.beaconBottom, 1f, 0.10f, 0.05f, 1f, (2.2f + 3.5f * nightK) * base)
        val sb = tS % 1.2
        if (sb < 0.05 || sb in 0.15..0.20) {
            put(L.strobeLeft ?: L.navLeft, 1f, 1f, 1f, 1f, (3.0f + 5f * nightK) * base)
            put(L.strobeRight ?: L.navRight, 1f, 1f, 1f, 1f, (3.0f + 5f * nightK) * base)
            L.strobeTail?.let { put(it, 1f, 1f, 1f, 0.9f, (2.4f + 4f * nightK) * base) }
        }
        if (p.onGround || agl < 2500.0) L.landing.forEach { put(it, 1f, 0.97f, 0.88f, 1f, (2.5f + 7f * nightK) * base) }
        drawPoints(out.toFloatArray(), mvp, fov, additive = true)
    }

    private fun updateTrail(p: SpotView.Pose, ax: Double, ay: Double, az: Double, lat0: Double, lon0: Double, tS: Double) {
        while (trail.isNotEmpty() && tS - trail.first()[3] > 18.0) trail.removeFirst()
        val L = lightsAt ?: return
        val jet = p.shape != SpotView.Shape.TURBOPROP && p.shape != SpotView.Shape.GA_SINGLE
        if (!jet || p.onGround || p.altM < 7500.0 || tS - trailLastS < 0.08) return
        trailLastS = tS
        val mx = mPerDegLon(lat0)
        for (e in L.exhausts) {
            val w = bodyDir(p, doubleArrayOf(e[0].toDouble(), e[1].toDouble(), e[2].toDouble()))
            val x = ax + w[0]; val y = ay + w[1]; val z = az + w[2]
            trail.addLast(doubleArrayOf(lat0 - z / mPerDegLat, lon0 + x / mx, y, tS))
        }
        while (trail.size > 1200) trail.removeFirst()
    }

    /** Contrail puffs: thin and bright at the engines, spreading and fading over ~18 s. */
    private fun drawTrail(lat0: Double, lon0: Double, fov: Double, tS: Double, dayL: Float) {
        if (trail.isEmpty()) return
        val mx = mPerDegLon(lat0)
        val span = lightsAt?.span ?: 35f
        val out = FloatArray(trail.size * 8); var i = 0
        for (q in trail) {
            val age = ((tS - q[3]) / 18.0).toFloat().coerceIn(0f, 1f)
            val fadeIn = ((tS - q[3]) / 0.6).toFloat().coerceIn(0f, 1f)
            out[i++] = ((q[1] - lon0) * mx).toFloat(); out[i++] = q[2].toFloat(); out[i++] = (-(q[0] - lat0) * mPerDegLat).toFloat()
            out[i++] = 0.95f * dayL; out[i++] = 0.96f * dayL; out[i++] = 0.98f * dayL
            out[i++] = 0.45f * (1f - age) * (1f - age) * fadeIn
            out[i++] = span * (0.04f + 0.22f * age)
        }
        drawPoints(out, vp, fov, additive = false)
    }

    /** Elliptical soft shadow on the ground under the aircraft (span x length), heading-aligned. */
    private fun drawShadow(ax: Double, groundM: Double, az: Double, hdg: Double, alpha: Double) {
        if (alpha <= 0.01) return
        if (shadowVbo == 0) {
            val x = IntArray(1); GLES30.glGenBuffers(1, x, 0); shadowVbo = x[0]
            val q = floatArrayOf(-1f, 0f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, 1f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, shadowVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, fb(q), GLES30.GL_STATIC_DRAW)
        }
        val L = lightsAt
        Matrix.setIdentityM(tmp, 0)
        Matrix.translateM(tmp, 0, ax.toFloat(), (groundM + 0.25).toFloat(), az.toFloat())
        Matrix.rotateM(tmp, 0, (-hdg).toFloat(), 0f, 1f, 0f)
        Matrix.scaleM(tmp, 0, (L?.span ?: 35f) * 0.5f, 1f, (L?.len ?: 38f) * 0.5f)
        val m = FloatArray(16); Matrix.multiplyMM(m, 0, vp, 0, tmp, 0)
        GLES30.glUseProgram(progShadow)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progShadow, "uMVP"), 1, false, m, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progShadow, "uA"), alpha.toFloat())
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, shadowVbo)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Body (x right, y up, z aft) to world offset, same rotation order as the model matrix. */
    private fun bodyToWorld(p: SpotView.Pose, b: DoubleArray): DoubleArray = bodyDir(p, b)
    private fun bodyDir(p: SpotView.Pose, b: DoubleArray): DoubleArray {
        Matrix.setIdentityM(tmp, 0)
        Matrix.rotateM(tmp, 0, (-p.headingDeg).toFloat(), 0f, 1f, 0f)
        Matrix.rotateM(tmp, 0, p.pitchDeg.toFloat(), 1f, 0f, 0f)
        Matrix.rotateM(tmp, 0, (-p.rollDeg).toFloat(), 0f, 0f, 1f)
        val v = floatArrayOf(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), 0f); val o = FloatArray(4)
        Matrix.multiplyMV(o, 0, tmp, 0, v, 0)
        return doubleArrayOf(o[0].toDouble(), o[1].toDouble(), o[2].toDouble())
    }

    /** Call with the GL thread paused: the draw loop hands work to these threads. */
    fun release() {
        listOf(worker, patchWorker, detailWorker, nightWorker).forEach { it.shutdownNow() }
        clouds.release(); airport.release()
    }

    private fun fb(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
    private fun ib(a: IntArray): IntBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().apply { put(a); position(0) }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { status = "Shader: " + GLES30.glGetShaderInfoLog(s).take(120) }
        return s
    }
    private fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glBindAttribLocation(p, 0, "aPos"); GLES30.glBindAttribLocation(p, 1, "aCol"); GLES30.glBindAttribLocation(p, 2, "aNrm")
        GLES30.glBindAttribLocation(p, 2, "aUv"); GLES30.glBindAttribLocation(p, 3, "aShade")
        GLES30.glBindAttribLocation(p, 3, "aSize")
        GLES30.glLinkProgram(p)
        return p
    }

    companion object {
        /** Terrain height (m) as the 3D view last drew it, for the APPROACH DEMO's glide path; null before any mesh. */
        @Volatile var drawnGround: ((Double, Double) -> Double?)? = null
        private const val RETRY_MS = 20_000L
        private const val NO_POSITION = "No position yet. The view starts with the first GPS fix, or with a demo."
        /** Terrain vertex: position 3, fallback colour 3, satellite uv 2, hill shade 1. */
        private const val VS = 9
        private const val TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        private const val MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF
        private const val TERRAIN_VS = """#version 300 es
in vec3 aPos; in vec3 aCol; in vec2 aUv; in float aShade;
uniform mat4 uVP; uniform vec3 uEye;
out vec3 vCol; out float vDist; out vec2 vUv; out float vShade; out vec2 vXz;
void main() {
  vec2 d = aPos.xz - uEye.xz;
  float dd = dot(d, d);
  vec3 p = vec3(aPos.x, aPos.y - dd / 12742000.0, aPos.z);
  vCol = aCol; vDist = length(p - uEye); vUv = aUv; vShade = aShade; vXz = aPos.xz;
  gl_Position = uVP * vec4(p, 1.0);
}"""
        private const val TERRAIN_FS = """#version 300 es
precision highp float;
in vec3 vCol; in float vDist; in vec2 vUv; in float vShade; in vec2 vXz;
uniform float uFog; uniform vec3 uFogCol; uniform float uLight; uniform float uHasSat; uniform sampler2D uSat;
uniform float uHasDet; uniform sampler2D uDet; uniform vec4 uDetRect;
uniform float uNlK; uniform sampler2D uNl; uniform vec4 uNlRect;
uniform float uHasTex; uniform sampler2D uTx0; uniform sampler2D uTx1; uniform sampler2D uTx2;
out vec4 o;
// Satellite colour, lifted (the composite is a dull median) and lightly relief-shaded.
// The published cells hold red and blue the wrong way round (SatStore), hence .bgr: deserts were drawn blue.
// Bright ground (sand, cities) is rolled off above 0.55, or it burned out to white.
vec3 sat(vec3 t) {
  vec3 c = pow(t.bgr, vec3(0.82)) * 1.12;
  c = mix(c, 0.55 + (c - 0.55) * 0.6, step(0.55, c));
  return clamp(c, 0.0, 1.0) * mix(1.0, vShade, 0.35);
}
void main() {
  vec3 c = vCol;
  if (uHasSat > 0.5) {
    // Strong magnification (a low camera over ~200 m/texel base imagery) smeared texels into stripes:
    // there the base imagery is sampled from a coarser mip level, i.e. soft colour instead of streaks.
    vec2 dUv = fwidth(vUv) * vec2(textureSize(uSat, 0));
    float texPerPx = max(max(dUv.x, dUv.y), 1e-4);
    float lod = clamp(-log2(texPerPx) * 0.5 - 1.0, 0.0, 4.0);
    vec3 t = texPerPx < 0.25 ? textureLod(uSat, vUv, lod).rgb : texture(uSat, vUv).rgb;
    // Black = no imagery (sea, masked cloud/snow): keep the elevation colour there.
    float k = smoothstep(0.02, 0.05, max(t.r, max(t.g, t.b)));
    c = mix(vCol, sat(t), k);
  }
  if (uHasDet > 0.5) {
    vec2 u = (vXz - uDetRect.xy) * uDetRect.zw;
    // Same treatment as the base imagery: a low, narrow tower view magnifies 13.5 m texels into streaks.
    // (Derivatives taken outside the branch: they are undefined in non-uniform control flow.)
    vec2 dD = fwidth(u) * vec2(textureSize(uDet, 0));
    float dPerPx = max(max(dD.x, dD.y), 1e-4);
    if (u.x > 0.0 && u.x < 1.0 && u.y > 0.0 && u.y < 1.0) {
      vec3 t = dPerPx < 0.25 ? textureLod(uDet, u, clamp(-log2(dPerPx) * 0.5 - 1.0, 0.0, 4.0)).rgb : texture(uDet, u).rgb;
      float e = min(min(u.x, 1.0 - u.x), min(u.y, 1.0 - u.y));
      float k = smoothstep(0.02, 0.05, max(t.r, max(t.g, t.b))) * smoothstep(0.0, 0.04, e);
      c = mix(c, sat(t), k);
    }
  }
  if (uHasTex > 0.5) {
    // Ground detail near the camera (Grok's terrain textures): the class comes from the ground colour.
    vec3 A = texture(uTx0, vXz / 120.0).rgb / vec3(0.4645, 0.5003, 0.5004);
    vec3 B = texture(uTx1, vXz / 90.0).rgb / vec3(0.4973, 0.519, 0.56);
    vec3 C = texture(uTx2, vXz / 80.0).rgb / vec3(0.4798, 0.4897, 0.4699);
    float lum = dot(c, vec3(0.299, 0.587, 0.114));
    float mx = max(c.r, max(c.g, c.b)); float sat = mx - min(c.r, min(c.g, c.b));
    // Soft class edges (hard steps outlined every imagery pixel as patches, Fold test build 285) and a gentle
    // luminance-only detail; cropland rows at half weight (they read as stripes from the air).
    float green = smoothstep(-0.02, 0.03, c.g - max(c.r, c.b));
    float water = smoothstep(0.0, 0.04, c.b - max(c.r, c.g) - 0.02);
    float warm = (1.0 - green) * smoothstep(-0.02, 0.02, c.r - c.b);
    float bright = smoothstep(0.16, 0.24, lum); float sats = smoothstep(0.06, 0.14, sat); float grey = 1.0 - smoothstep(0.04, 0.1, sat);
    vec3 wa = green * vec3(1.0 - bright, bright * (1.0 - sats), bright * sats * 0.5);
    vec3 wb = vec3((1.0 - green) * grey * bright, warm * (1.0 - grey) * (1.0 - smoothstep(0.4, 0.5, lum)), warm * (1.0 - grey) * smoothstep(0.4, 0.5, lum));
    vec3 wc = vec3((1.0 - green) * grey * (1.0 - bright), 0.0, green * smoothstep(-0.02, 0.02, c.b - c.r) * 0.5);
    float tot = dot(wa, vec3(1.0)) + dot(wb, vec3(1.0)) + dot(wc, vec3(1.0));
    float det = tot > 0.01 ? (dot(wa, A) + dot(wb, B) + dot(wc, C)) / tot : 1.0;
    float k = (1.0 - smoothstep(1500.0, 7000.0, vDist)) * (1.0 - water) * 0.4;
    c *= mix(1.0, clamp(det, 0.72, 1.35), k);
  }
  vec3 lit = c * uLight;
  if (uNlK > 0.0) {
    // Night city lights (Fold 281: a plain glow flooded Chennai yellow, like day). Black Marble radiance (~1 km/px,
    // cores saturate) only sets how many street lights a 45 m cell holds: sparse points on dark ground, plus a faint
    // haze. Far away a point is smaller than a pixel: its light is spread over the pixel instead (no shimmer).
    vec2 u = (vXz - uNlRect.xy) * uNlRect.zw;
    float px = max(fwidth(vXz.x), fwidth(vXz.y));   // metres per pixel (derivatives before the branch)
    float L = texture(uNl, u).r;
    if (u.x > 0.0 && u.x < 1.0 && u.y > 0.0 && u.y < 1.0) {
      vec2 g = vXz / 45.0; vec2 cell = floor(g);
      float h = fract(sin(dot(cell, vec2(12.9898, 78.233))) * 43758.5453);
      vec2 c0 = vec2(fract(h * 7.13), fract(h * 3.71)) * 0.6 + 0.2;
      float r = length(fract(g) - c0) * 45.0;
      float rad = max(2.5, px * 0.7);
      float on = step(h, L * L * 0.5);
      float pt = on * (1.0 - smoothstep(rad * 0.4, rad, r)) * min(1.0, 6.25 / (rad * rad) + 0.15);
      pt = mix(pt, L * L * 0.12, smoothstep(15.0, 45.0, px));
      lit += (vec3(1.0, 0.78, 0.48) * pt * 1.2 + vec3(0.9, 0.55, 0.25) * L * L * 0.05) * uNlK;
    }
  }
  float f = 1.0 - exp(-vDist / uFog);
  o = vec4(mix(lit, uFogCol, clamp(f, 0.0, 1.0) * (1.0 - 0.3 * uNlK)), 1.0);
}"""
        private const val PLANE_VS = """#version 300 es
in vec3 aPos; in vec3 aCol; in vec3 aNrm;
uniform mat4 uMVP; uniform mat4 uModel;
out vec3 vCol; out vec3 vN; out vec3 vW;
void main() { vCol = aCol; vN = mat3(uModel) * aNrm; vW = (uModel * vec4(aPos, 1.0)).xyz; gl_Position = uMVP * vec4(aPos, 1.0); }"""
        // Blinn-Phong with a hemisphere sky/ground ambient, Fresnel-ish rim and a metallic highlight.
        // highp: vW and uEye are tens of km from the grid origin; in mediump (fp16 on Adreno) their difference was
        // noise, so the view-dependent fill/rim went black-centred with hot edges at night (Fold, builds 232-240).
        private const val PLANE_FS = """#version 300 es
precision highp float;
in vec3 vCol; in vec3 vN; in vec3 vW;
uniform vec3 uSun; uniform float uLight; uniform vec3 uEye; uniform vec3 uSunCol; uniform vec3 uSky; uniform vec3 uHor;
uniform float uFlood;
out vec4 o;
void main() {
  vec3 n = normalize(vN);
  if (!gl_FrontFacing) n = -n;
  vec3 l = normalize(uSun);
  vec3 v = normalize(uEye - vW);
  vec3 h = normalize(l + v);
  float diff = max(dot(n, l), 0.0);
  vec3 ground = vec3(0.32, 0.29, 0.25) * uLight;
  vec3 hemi = mix(ground, mix(uHor, uSky, 0.5), n.y * 0.5 + 0.5);
  float lum = dot(vCol, vec3(0.299, 0.587, 0.114));
  float shininess = mix(140.0, 48.0, lum);          // glass/metal tighter, paint broader
  float specK = mix(0.9, 0.45, lum);
  float spec = pow(max(dot(n, h), 0.0), shininess) * specK * step(0.0, diff);
  float rim = pow(1.0 - max(dot(n, v), 0.0), 3.0) * 0.22;
  // Camera-side fill (a spotter's view against the sun was a black silhouette in TOWER).
  float fill = max(dot(n, v), 0.0) * 0.30;
  vec3 c = vCol * (hemi * 0.62 + uSunCol * diff * 0.80 + vec3(fill) + vec3(uFlood)) + uSunCol * spec + uHor * rim;
  o = vec4(c * mix(0.75, 1.0, uLight), 1.0);
}"""
        private const val PTS_VS = """#version 300 es
in vec3 aPos; in vec4 aCol; in float aSize;
uniform mat4 uMVP; uniform float uPx;
out vec4 vCol;
void main() { vCol = aCol; gl_Position = uMVP * vec4(aPos, 1.0); gl_PointSize = clamp(aSize * uPx / max(gl_Position.w, 0.1), 1.5, 220.0); }"""
        // Soft round sprite: bright core with a gaussian halo.
        private const val PTS_FS = """#version 300 es
precision mediump float;
in vec4 vCol; out vec4 o;
void main() {
  vec2 d = gl_PointCoord * 2.0 - 1.0; float r2 = dot(d, d);
  if (r2 > 1.0) discard;
  float a = exp(-r2 * 4.0) + 0.6 * exp(-r2 * 40.0);
  o = vec4(vCol.rgb, vCol.a * clamp(a, 0.0, 1.0));
}"""
        private const val SHADOW_VS = """#version 300 es
in vec3 aPos; uniform mat4 uMVP; out vec2 vUv;
void main() { vUv = aPos.xz; gl_Position = uMVP * vec4(aPos, 1.0); }"""
        private const val SHADOW_FS = """#version 300 es
precision mediump float;
in vec2 vUv; uniform float uA; out vec4 o;
void main() { float r = length(vUv); o = vec4(0.0, 0.0, 0.0, uA * (1.0 - smoothstep(0.25, 1.0, r))); }"""
        private const val SKY_VS = """#version 300 es
out vec2 vNdc;
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
  vNdc = p; gl_Position = vec4(p, 0.999, 1.0);
}"""
        private const val SKY_FS = """#version 300 es
precision highp float;
in vec2 vNdc;
uniform mat4 uInv; uniform vec3 uZen; uniform vec3 uHor; uniform vec3 uSun;
uniform float uStarK; uniform sampler2D uStars; uniform mat3 uEq;
out vec4 o;
void main() {
  vec4 a = uInv * vec4(vNdc, -1.0, 1.0); vec4 b = uInv * vec4(vNdc, 1.0, 1.0);
  vec3 d = normalize(b.xyz / b.w - a.xyz / a.w);
  float e = clamp(d.y, -0.2, 1.0);
  vec3 c = e > 0.0 ? mix(uHor, uZen, pow(e, 0.55)) : uHor * (1.0 + e);
  // Aerial haze: a bright, slightly sun-tinted band hugging the horizon.
  float sunSide = max(dot(normalize(vec3(d.x, 0.0, d.z)), normalize(vec3(uSun.x, 0.0, uSun.z))), 0.0);
  c = mix(c, uHor * 1.06 + vec3(0.06, 0.04, 0.0) * sunSide * step(-0.1, uSun.y), exp(-abs(e) * 18.0) * 0.55);
  float s = max(dot(d, normalize(uSun)), 0.0);
  c += vec3(1.0, 0.9, 0.7) * (pow(s, 900.0) * 1.5 + pow(s, 12.0) * 0.18) * step(-0.05, uSun.y);
  if (uStarK > 0.0 && d.y > 0.0) {
    // Stars (J2000 equirect, u = RA / 360, v = (90 - Dec) / 180), turned to the local sky by sidereal time.
    vec3 q = uEq * d;
    vec2 su = vec2(fract(atan(q.y, q.x) / 6.2831853), acos(clamp(q.z, -1.0, 1.0)) / 3.1415927);
    c += texture(uStars, su).rgb * uStarK * smoothstep(0.0, 0.12, d.y);
  }
  o = vec4(c, 1.0);
}"""
    }
}

/** Scale of the aircraft's own light glows (size and brightness); 1 = the 2.19.0 look. */
const val AIRCRAFT_LIGHT_K = 0.5f
