package com.adityaapte.virtualcockpit

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.Ad2Data
import com.adityaapte.virtualcockpit.navmath.GeoPoint
import com.adityaapte.virtualcockpit.navmath.LocalProjection
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import com.adityaapte.virtualcockpit.navmath.destinationPoint
import com.adityaapte.virtualcockpit.navmath.nearestSegmentBearing
import com.adityaapte.virtualcockpit.navmath.niceStep
import com.adityaapte.virtualcockpit.navmath.pointAlong
import com.adityaapte.virtualcockpit.navmath.polygonArea
import com.adityaapte.virtualcockpit.navmath.polygonCentroid
import com.adityaapte.virtualcockpit.navmath.polylineLength
import com.adityaapte.virtualcockpit.navmath.rectsOverlap
import com.adityaapte.virtualcockpit.navmath.runwayStrips
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import com.adityaapte.virtualcockpit.navmath.uprightAngleDeg
import com.adityaapte.virtualcockpit.navmath.wrap360
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Colours of an airport diagram; day is printed-chart style, night is cockpit dark. */
class DiagramPalette(
    val bg: Color, val apron: Color, val building: Color, val buildingEdge: Color,
    val taxiway: Color, val taxiLine: Color, val runway: Color, val runwayEdge: Color, val marking: Color,
    val text: Color, val dim: Color, val signBg: Color, val signText: Color, val stand: Color,
    val hold: Color, val navaid: Color, val ownship: Color, val ownshipEdge: Color,
) {
    companion object {
        /** Dark-adapted red/amber variant of NIGHT for the NIGHT_NVG theme. */
        val NVG = DiagramPalette(
            bg = Color(0xFF020101), apron = Color(0xFF0E0705), building = Color(0xFF1E0E0A), buildingEdge = Color(0xFF3A1D14),
            taxiway = Color(0xFF1A0D09), taxiLine = Color(0xFFB8782E), runway = Color(0xFF3A221A), runwayEdge = Color(0xFFB88A70),
            marking = Color(0xFFD09A7C), text = Color(0xFFE8A27C), dim = Color(0xFF9A5E46), signBg = Color(0xFF000000),
            signText = Color(0xFFFFB347), stand = Color(0xFFFFA347), hold = Color(0xFFFF3B2F), navaid = Color(0xFFC2B856),
            ownship = Color(0xFFE8708C), ownshipEdge = Color(0xFF000000),
        )
        val NIGHT = DiagramPalette(
            bg = Color(0xFF080A0D), apron = Color(0xFF161B22), building = Color(0xFF243246), buildingEdge = Color(0xFF3B4E68),
            taxiway = Color(0xFF2B3038), taxiLine = Color(0xFFE0B83A), runway = Color(0xFF5C6370), runwayEdge = Color(0xFFDDE3EA),
            marking = Color(0xFFF2F5F8), text = Color(0xFFE6EDF3), dim = Color(0xFF8A96A3), signBg = Color(0xFF000000),
            signText = Color(0xFFFFD23F), stand = Color(0xFF3FD6FF), hold = Color(0xFFFF4A4A), navaid = Color(0xFF45E07C),
            ownship = Color(0xFFFF5AD9), ownshipEdge = Color.Black,
        )
        val DAY = DiagramPalette(
            bg = Color(0xFFF5F2EA), apron = Color(0xFFDCD8CD), building = Color(0xFFA9BCD0), buildingEdge = Color(0xFF6E829A),
            taxiway = Color(0xFFBDBAB2), taxiLine = Color(0xFFC79A00), runway = Color(0xFF2E3033), runwayEdge = Color(0xFF2E3033),
            marking = Color(0xFFFFFFFF), text = Color(0xFF111418), dim = Color(0xFF55606B), signBg = Color(0xFFFFD23F),
            signText = Color(0xFF000000), stand = Color(0xFF00598C), hold = Color(0xFFD0021B), navaid = Color(0xFF0B7A3B),
            ownship = Color(0xFFB0008E), ownshipEdge = Color.White,
        )
    }
}

private class DiagramText {
    val bold: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD) }
    val plain: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL) }
    val fill: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
}

/**
 * Airport diagram: runways from the official AIP threshold coordinates (AD 2.12) when parsed,
 * otherwise from OpenStreetMap; taxiways, aprons, stands, holding points and terminals from
 * OpenStreetMap. North-up, or track-up while moving; pinch to zoom, drag to pan; own-ship drawn
 * from GPS. Everything is drawn from data saved on the phone.
 */
@Composable
fun AirportDiagram(
    icao: String,
    aip: Ad2Data?,
    ground: GroundData?,
    nav: NavData?,
    modifier: Modifier = Modifier,
    amendment: String? = null,
    startNight: Boolean = AvThemeState.mode != AvThemeMode.DAYLIGHT,
    startFollow: Boolean = false,
) {
    Recomp.hit("diagram")
    // Re-seeds when the app theme changes; DAY/NIGHT chip still overrides locally.
    var night by remember(AvThemeState.mode) { mutableStateOf(startNight) }
    var zoom by remember { mutableStateOf(if (startFollow) 2.5f else 1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var follow by remember { mutableStateOf(startFollow) }
    var trackUp by remember { mutableStateOf(true) }
    // Where the view stays when a drag stops following own-ship (so it doesn't jump).
    var frozen by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var hereNow by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    // Pinch zooms around the fingers (Aditya, 10 Dec); with FOLLOW it zooms around own-ship.
    // Pinch keeps FOLLOW; a drag pans and stops following from where the view is now.
    val onTransform: (androidx.compose.ui.unit.IntSize, Offset, Offset, Float) -> Unit = { sz, centroid, p, z ->
        val newZoom = (zoom * z).coerceIn(0.25f, 40f)
        val k = newZoom / zoom
        if (p.getDistance() > 2f && follow) { frozen = hereNow; pan = Offset.Zero; follow = false }
        if (!follow) {
            val base = Offset(sz.width / 2f, sz.height / 2f)
            // pivot' = f - k (f - pivot), pivot = base + pan
            pan = centroid - (centroid - base - pan) * k - base + p
        }
        zoom = newZoom
    }
    val txt = remember { DiagramText() }
    val pal = when { !night -> DiagramPalette.DAY; AvThemeState.mode == AvThemeMode.NIGHT_NVG -> DiagramPalette.NVG; else -> DiagramPalette.NIGHT }

    val origin = aip?.arp ?: ground?.let { GeoPoint(it.lat, it.lon) } ?: return
    val proj = remember(origin) { LocalProjection(origin) }
    val year = remember { Calendar.getInstance().let { it.get(Calendar.YEAR) + it.get(Calendar.DAY_OF_YEAR) / 366.0 } }
    val magVar = aip?.magVarAt(year)
    val model = remember(aip, ground) { DiagramModel.build(proj, aip, ground) }

    val la = nav?.lat; val lo = nav?.lon
    val here = if (la != null && lo != null && nav?.gpsValid == true) proj.toXYFast(la, lo) else null
    val onField = here != null && hypot(here.first, here.second) < 6000.0
    hereNow = here
    // 1 Hz GPS drawn at display rate (Aditya, 15 Dec: "very jerky"): position and track are dead-reckoned
    // between fixes and blended into each new fix (NavSmoother), redrawn ~30 times a second.
    val smoother = remember { NavSmoother() }
    val geoCache = remember(model, pal) { DiagramGeoCache() }
    val tick = rememberFrameTick(active = nav?.gpsValid == true, minFrameMs = 33L)
    // Track-up needs a direction even when slow or not following: last valid track, else the heading.
    var lastUp by remember { mutableStateOf<Double?>(null) }
    nav?.validTrackDeg?.let { lastUp = it }
    val hasTaxiNames = ground?.features?.any { (it.kind == "taxiway" || it.kind == "taxilane") && !it.ref.isNullOrBlank() } == true

    Column(modifier.fillMaxSize().background(pal.bg)) {
        Row(
            Modifier.fillMaxWidth().background(Av.panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            AvChip("−") { zoom = (zoom / 2f).coerceAtLeast(0.25f) }
            AvChip("+") { zoom = (zoom * 2f).coerceAtMost(40f) }
            AvChip("FIT", selected = !follow && zoom == 1f && pan == Offset.Zero && frozen == null) { follow = false; zoom = 1f; pan = Offset.Zero; frozen = null }
            AvChip("ME", selected = follow, enabled = onField) { follow = true; pan = Offset.Zero; frozen = null; if (zoom < 2.5f) zoom = 2.5f }
            AvChip(if (trackUp) "TRK UP" else "N UP", selected = trackUp) { trackUp = !trackUp }
            AvChip(if (night) "NIGHT" else "DAY", selected = night) { night = !night }
        }
        Canvas(Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(Unit) {
            detectTransformGestures { centroid, p, z, _ -> onTransform(size, centroid, p, z) }
        }) {
            val fitPpm = model.fitPpm(size.width, size.height, 58 * density)
            val ppm = fitPpm * zoom
            tick.value // redraw at display rate while GPS is valid
            val sn = nav?.let { if (it.gpsValid) smoother.sample(it) else it }
            val sla = sn?.lat; val slo = sn?.lon
            val hereS = if (sla != null && slo != null && sn.gpsValid) proj.toXYFast(sla, slo) else null
            val moving = (sn?.groundSpeedKt ?: 0.0) > 3.0 && sn?.validTrackDeg != null
            val upDeg = if (moving) sn?.validTrackDeg else (lastUp ?: sn?.displayHeadingMagDeg?.let { it + (sn.declinationDeg ?: 0.0) })
            val centre = if (follow && hereS != null) hereS else frozen ?: model.centre
            val rot = if (trackUp && upDeg != null) -upDeg else 0.0
            val pivot = Offset(size.width / 2, size.height * (if (follow && trackUp && upDeg != null) 0.62f else 0.5f)) + if (follow) Offset.Zero else pan
            val view = DiagramView(centre, ppm.toDouble(), Math.toRadians(rot), pivot)
            val t0 = System.nanoTime()
            android.os.Trace.beginSection("VC:diagram")
            try { drawDiagram(model, view, pal, txt, magVar, aip, hereS, sn?.validTrackDeg ?: lastUp, moving, geoCache) }
            finally { android.os.Trace.endSection() }
            if (BuildConfig.DEBUG) geoCache.stat(System.nanoTime() - t0)
        }
        // One short line (attribution + not for navigation); the rest only on demand.
        Accordion(
            (if (ground != null) "© OpenStreetMap · not for nav" else "Not for nav · no taxiways saved"),
            color = if (ground == null) Av.amber else pal.dim,
            modifier = Modifier.fillMaxWidth().background(pal.bg),
        ) {
            Text(
                buildString {
                    if (aip != null) append("Runways: AAI eAIP AD 2${amendment?.let { " ($it)" } ?: ""}. ")
                    if (ground == null) append("Taxiways not saved: download the flight pack in Plan. ")
                    else if (!hasTaxiNames) append("OpenStreetMap has no taxiway names mapped here, so letters are not shown. ")
                    if (ground != null) append("Taxiways, stands, buildings: © OpenStreetMap contributors (ODbL). ")
                    append("Drawn on this phone. Not an official chart.")
                },
                color = pal.dim, fontSize = AvType.md,
            )
        }
    }
}

/** Metres to screen pixels: x east, y north, rotated about [pivot]. */
private class DiagramView(val centre: Pair<Double, Double>, val ppm: Double, val rotRad: Double, val pivot: Offset) {
    private val c = cos(rotRad); private val s = sin(rotRad)
    fun pt(x: Double, y: Double): Offset {
        val dx = (x - centre.first) * ppm
        val dy = -(y - centre.second) * ppm
        return Offset((pivot.x + dx * c - dy * s).toFloat(), (pivot.y + dx * s + dy * c).toFloat())
    }
    fun pt(p: Pair<Double, Double>) = pt(p.first, p.second)
    /** Screen angle (degrees clockwise from screen-up) of a true bearing. */
    fun screenBearing(trueDeg: Double) = trueDeg + Math.toDegrees(rotRad)
}

/** Feature geometry in local metres, built once per airport. */
private class DiagramModel(
    val aprons: List<List<Pair<Double, Double>>>,
    val buildings: List<Pair<List<Pair<Double, Double>>, String?>>,
    val taxiways: List<Triple<List<Pair<Double, Double>>, String?, Double>>,
    val osmRunways: List<Pair<List<Pair<Double, Double>>, Double>>,
    val strips: List<Strip>,
    val holds: List<Pair<Pair<Double, Double>, String?>>,
    val stands: List<Pair<Pair<Double, Double>, String?>>,
    val aids: List<Triple<Pair<Double, Double>, String, String>>,
    val bounds: DoubleArray,
) {
    class Strip(
        val desA: String, val desB: String, val a: Pair<Double, Double>, val b: Pair<Double, Double>,
        val thrA: Pair<Double, Double>, val thrB: Pair<Double, Double>, val trueBrgA: Double, val widthM: Double,
        val lengthM: Double, val elevA: Double?, val elevB: Double?, val declaredLen: Int?, val declaredWid: Int?,
    )

    val centre get() = ((bounds[0] + bounds[2]) / 2) to ((bounds[1] + bounds[3]) / 2)

    // Per-frame cost (Fold test, build 225: TAXI 27% / CHARTS 32% janky frames at 30 Hz): every frame rebuilt
    // thousands of screen-space paths, searched every taxiway segment for each holding point and re-sorted the
    // taxiways. Geometry is now built once in metres (y flipped) and drawn under one canvas transform; the
    // per-feature searches are done once per airport.
    private fun metrePath(pts: List<Pair<Double, Double>>, close: Boolean) = Path().apply {
        pts.forEachIndexed { i, p -> if (i == 0) moveTo(p.first.toFloat(), -p.second.toFloat()) else lineTo(p.first.toFloat(), -p.second.toFloat()) }
        if (close) close()
    }
    val apronPaths by lazy { aprons.map { metrePath(it, true) } }
    val buildingPaths by lazy { buildings.map { metrePath(it.first, true) } }
    val taxiPaths by lazy { taxiways.map { metrePath(it.first, false) } }
    val osmRunwayPaths by lazy { osmRunways.map { metrePath(it.first, false) } }
    val taxiByLen by lazy { taxiways.map { it to polylineLength(it.first) }.sortedByDescending { it.second } }
    val holdBearings by lazy { val lines = taxiways.map { it.first }; holds.map { (p, _) -> nearestSegmentBearing(p.first, p.second, lines) } }

    /** Pixels per metre that fit the runways in the view with [marginPx] free on every side for labels. */
    fun fitPpm(w: Float, h: Float, marginPx: Float): Float {
        val spanX = max(bounds[2] - bounds[0], 400.0)
        val spanY = max(bounds[3] - bounds[1], 400.0)
        val aw = max(w - 2 * marginPx, w * 0.4f); val ah = max(h - 2 * marginPx, h * 0.4f)
        return min(aw / spanX, ah / spanY).toFloat()
    }

    companion object {
        fun build(proj: LocalProjection, aip: Ad2Data?, g: GroundData?): DiagramModel {
            fun xy(p: Pair<Double, Double>) = proj.toXYFast(p.first, p.second)
            fun xy(p: GeoPoint) = proj.toXYFast(p.lat, p.lon)
            val feats = g?.features.orEmpty()
            val aprons = feats.filter { it.kind == "apron" && it.closed }.map { f -> f.pts.map { xy(it) } }
            val buildings = feats.filter { it.closed && it.kind in setOf("terminal", "hangar") }.map { f -> f.pts.map { xy(it) } to (f.name ?: f.ref) }
            val taxiways = feats.filter { (it.kind == "taxiway" || it.kind == "taxilane") && !it.closed }
                .map { f -> Triple(f.pts.map { xy(it) }, f.ref, f.widthM ?: if (f.kind == "taxilane") 12.0 else 23.0) }
            val strips = aip?.let { runwayStrips(it.runways) }.orEmpty().map { s ->
                val ra = aip!!.runway(s.desA); val rb = aip.runway(s.desB)
                Strip(s.desA, s.desB, xy(s.endA), xy(s.endB), xy(s.thrA), xy(s.thrB), s.trueBrgA, s.widthM, s.lengthM,
                    ra?.thrElevFt, rb?.thrElevFt, ra?.lengthM, ra?.widthM)
            }
            val osmRunways = if (strips.isNotEmpty()) emptyList() else
                feats.filter { it.kind == "runway" && !it.closed }.map { f -> f.pts.map { xy(it) } to (f.widthM ?: 45.0) }
            val holds = feats.filter { it.kind == "holding_position" && it.pts.size == 1 }.map { xy(it.pts[0]) to it.ref }
            val stands = feats.filter { (it.kind == "parking_position" || it.kind == "gate") }.map { f ->
                (if (f.pts.size == 1) xy(f.pts[0]) else xy(f.pts[f.pts.size / 2])) to f.ref
            }
            val aids = aip?.navaids.orEmpty().filter { it.position != null && it.type != "DME" }.map { a ->
                Triple(xy(a.position!!), a.type, listOfNotNull(a.ident, a.runway?.let { r -> if (a.type == "LOC" || a.type == "GP") r else null }).joinToString(" "))
            }
            // Fit to runways (and aprons), not to every far-away OSM fragment.
            val core = strips.flatMap { listOf(it.a, it.b) } + osmRunways.flatMap { it.first } + aprons.flatten()
            val all = core.ifEmpty { taxiways.flatMap { it.first } }.ifEmpty { listOf(0.0 to 0.0) }
            val b = doubleArrayOf(all.minOf { it.first }, all.minOf { it.second }, all.maxOf { it.first }, all.maxOf { it.second })
            return DiagramModel(aprons, buildings, taxiways, osmRunways, strips, holds, stands, aids, b)
        }
    }
}

private fun DrawScope.drawDiagram(
    m: DiagramModel, v: DiagramView, pal: DiagramPalette, t: DiagramText, magVar: Double?, aip: Ad2Data?,
    here: Pair<Double, Double>?, trackDeg: Double?, moving: Boolean, geo: DiagramGeoCache,
) {
    val ppm = v.ppm
    fun path(pts: List<Pair<Double, Double>>, close: Boolean) = Path().apply {
        pts.forEachIndexed { i, p -> val o = v.pt(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
        if (close) close()
    }
    val placed = LabelGrid(48f * density)
    fun free(r: DoubleArray): Boolean {
        // Whole label inside the view (nothing clipped at the edges), and on nothing already placed.
        if (r[0] < 2 || r[1] < 2 || r[2] > size.width - 2 || r[3] > size.height - 2) return false
        if (placed.overlaps(r)) return false
        placed += r; return true
    }
    val nc = drawContext.canvas.nativeCanvas
    fun paintFor(bold: Boolean, sizePx: Float, col: Color) = (if (bold) t.bold else t.plain).apply {
        textSize = sizePx; color = col.toArgb(); textAlign = Paint.Align.CENTER
    }
    val dens = density

    // Perfetto sections (atrace app tag): where a CHARTS frame spends its time (Fold test, builds 225-244).
    android.os.Trace.beginSection("VC:diag.cache")
    // 1-3. Aprons, buildings, taxiways, OSM runways: from the bitmap cache (see DiagramGeoCache).
    geo.draw(this, m, pal, v)
    android.os.Trace.endSection()
    android.os.Trace.beginSection("VC:diag.strips")
    m.strips.forEach { s -> drawStrip(s, v, pal, ppm) }
    android.os.Trace.endSection()
    android.os.Trace.beginSection("VC:diag.holds+navaids")

    // 4. Holding points: red bar across the taxiway, ICAO pattern A (solid + dashed).
    // Only once a taxiway is a few dp wide on screen: zoomed out (a whole big airport such as KJFK, with
    // hundreds of holding points) fixed-size bars covered the diagram in red.
    // 4 dp hid them on the S23 FE two zoom steps in (taxiway ~11 px at density ~3): 2.5 dp.
    val showHolds = 23.0 * ppm >= 2.5 * dens
    val drawnHolds = ArrayList<Offset>()
    if (showHolds) m.holds.forEachIndexed { i, (p, _) ->
        val (brg, d) = m.holdBearings[i] ?: return@forEachIndexed
        if (d > 40) return@forEachIndexed
        val c = v.pt(p)
        if (drawnHolds.any { (it - c).getDistance() < 10f * dens }) return@forEachIndexed
        drawnHolds += c
        val half = max(23.0 * ppm / 2 + 2 * dens, 5.0 * dens) / ppm
        val across = Math.toRadians(brg + 90)
        val a = p.first + half * sin(across) to p.second + half * cos(across)
        val b = p.first - half * sin(across) to p.second - half * cos(across)
        val o1 = v.pt(a); val o2 = v.pt(b)
        drawLine(pal.hold, o1, o2, strokeWidth = 3f * dens / 2)
        // Dashed partner line, one bar-width along the taxiway.
        val step = 2.5 * dens / ppm
        val sh = Math.toRadians(brg)
        val o3 = v.pt(a.first + step * sin(sh), a.second + step * cos(sh)); val o4 = v.pt(b.first + step * sin(sh), b.second + step * cos(sh))
        val n = 6
        for (k in 0 until n step 2) {
            val f1 = k / n.toFloat(); val f2 = (k + 1) / n.toFloat()
            drawLine(pal.hold, o3 + (o4 - o3) * f1, o3 + (o4 - o3) * f2, strokeWidth = 2f * dens / 2)
        }
    }

    // 5. Stands.
    val showStands = ppm > 0.35
    m.stands.forEach { (p, _) -> if (showStands) drawCircle(pal.stand, 2.2f * dens, v.pt(p)) }

    // 6. Navaids from the AIP.
    m.aids.forEach { (p, type, _) ->
        val o = v.pt(p)
        when {
            type.contains("VOR") -> {
                val hex = Path().apply { for (k in 0..5) { val a = Math.toRadians(60.0 * k); val x = o.x + 7 * dens / 2 * cos(a).toFloat(); val y = o.y + 7 * dens / 2 * sin(a).toFloat(); if (k == 0) moveTo(x, y) else lineTo(x, y) }; close() }
                drawPath(hex, pal.navaid, style = Stroke(1.6f))
                drawCircle(pal.navaid, 1.5f, o)
            }
            else -> drawRect(pal.navaid, o - Offset(3f, 3f), androidx.compose.ui.geometry.Size(6f, 6f))
        }
    }

    android.os.Trace.endSection()
    android.os.Trace.beginSection("VC:diag.labels")
    // ---- Labels, highest priority first, never overlapping ----
    // Runway pavement counts as occupied, so no label is printed on a runway.
    m.strips.forEach { s ->
        val o1 = v.pt(s.a); val o2 = v.pt(s.b)
        val len = hypot((o2.x - o1.x).toDouble(), (o2.y - o1.y).toDouble())
        val half = max(3.0, s.widthM * ppm / 2)
        val n = (len / 12.0).toInt().coerceIn(1, 600)
        for (k in 0..n) {
            val x = o1.x + (o2.x - o1.x) * k / n; val y = o1.y + (o2.y - o1.y) * k / n
            placed += doubleArrayOf(x - half, y - half, x + half, y + half)
        }
    }
    // Navaid symbols are occupied too, so no label lands on a VOR/LOC/GP symbol.
    m.aids.forEach { (p, _, _) ->
        val o = v.pt(p); val r = 6.0 * dens
        placed += doubleArrayOf(o.x - r, o.y - r, o.x + r, o.y + r)
    }
    // Runway ends: designator + magnetic heading outside each end, upright.
    val leader = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
    m.strips.forEach { s ->
        listOf(Triple(s.desA, s.a, s.trueBrgA) to s.elevA, Triple(s.desB, s.b, s.trueBrgA + 180) to s.elevB).forEach { (e, elev) ->
            val (des, end, brg) = e
            // Every runway end gets its own label, on the extended centreline just beyond its threshold: further
            // out if the near spot is taken, and drawn anyway at the nearest spot rather than dropped (CHARTS showed
            // "30" beside the 25 threshold while 07/25 had no labels at all, Fold test build 237).
            val big = paintFor(true, 15 * dens, pal.text)
            val small = paintFor(false, 10.5f * dens, pal.dim)
            val mag = magVar?.let { "%03.0f°".format(wrap360(trueToMagnetic(brg, it))) }
            val w = max(big.measureText(des), small.measureText(mag ?: "")) / 2 + 4
            fun spot(gapDp: Double): Pair<Offset, DoubleArray> {
                val gap = gapDp * dens / ppm
                val p = v.pt(end.first - gap * sin(Math.toRadians(brg)), end.second - gap * cos(Math.toRadians(brg)))
                return p to doubleArrayOf((p.x - w).toDouble(), (p.y - 16 * dens).toDouble(), (p.x + w).toDouble(), (p.y + 14 * dens).toDouble())
            }
            val tries = listOf(34.0, 52.0, 72.0, 96.0).map { spot(it) }
            val chosen = tries.firstOrNull { free(it.second) } ?: tries.first().also { placed += it.second }
            val lp = chosen.first
            // Leader line from the threshold to its label, so a label pushed out (or crowded by a crossing
            // runway's end) is never read against the wrong runway ("30 299°" by the 25 end, build 244).
            run {
                val pe = v.pt(end)
                val dx = lp.x - pe.x; val dy = (lp.y - 6 * dens) - pe.y
                val d = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                val stop = 18 * dens
                if (d > stop + 4 * dens) {
                    val k = (d - stop) / d
                    leader.color = pal.dim.toArgb()
                    leader.strokeWidth = 1.2f * dens
                    nc.drawLine(pe.x, pe.y, pe.x + dx * k, pe.y + dy * k, leader)
                }
            }
            run {
                nc.drawText(des, lp.x, lp.y, big)
                mag?.let { nc.drawText(it, lp.x, lp.y + 11.5f * dens, small) }
                elev?.let { nc.drawText("${it.roundToInt()}", lp.x, lp.y - 16 * dens, paintFor(false, 9.5f * dens, pal.dim)) }
            }
        }
        // Length x width along the runway, if it fits.
        val o1 = v.pt(s.a); val o2 = v.pt(s.b)
        val lenPx = hypot((o2.x - o1.x).toDouble(), (o2.y - o1.y).toDouble())
        val label = "${s.declaredLen ?: s.lengthM.roundToInt()} x ${s.declaredWid ?: s.widthM.roundToInt()} M"
        val lp = paintFor(false, 10.5f * dens, pal.dim)
        if (lenPx > lp.measureText(label) + 80 * dens) {
            val ang = uprightAngleDeg((o2.x - o1.x).toDouble(), (o2.y - o1.y).toDouble())
            val mid = Offset((o1.x + o2.x) / 2, (o1.y + o2.y) / 2)
            val off = (s.widthM * ppm / 2 + 9 * dens).toFloat()
            val nx = -sin(Math.toRadians(ang)).toFloat(); val ny = cos(Math.toRadians(ang)).toFloat()
            val at = mid + Offset(nx * off, ny * off)
            nc.save(); nc.rotate(ang.toFloat(), at.x, at.y); nc.drawText(label, at.x, at.y + 4 * dens, lp); nc.restore()
        }
    }

    // Taxiway letters in location-sign style, repeated along long taxiways.
    if (ppm > 0.12) {
        val sign = paintFor(true, 11.5f * dens, pal.signText)
        val seen = HashMap<String, MutableList<Offset>>()
        m.taxiByLen.forEach { (tw, lenM) ->
            val (pts, ref, _) = tw
            if (ref.isNullOrBlank() || ref.length > 6) return@forEach
            val lenPx = lenM * ppm
            if (lenPx < 40 * dens) return@forEach
            val count = (lenPx / (260 * dens)).toInt().coerceIn(1, 4)
            for (k in 0 until count) {
                val q = pointAlong(pts, (k + 0.5) / count)
                val o = v.pt(q[0], q[1])
                val near = seen[ref].orEmpty().any { hypot((it.x - o.x).toDouble(), (it.y - o.y).toDouble()) < 150 * dens }
                if (near) continue
                val w = sign.measureText(ref) / 2 + 4 * dens
                val r = doubleArrayOf((o.x - w).toDouble(), (o.y - 8 * dens).toDouble(), (o.x + w).toDouble(), (o.y + 8 * dens).toDouble())
                if (!free(r)) continue
                t.fill.color = pal.signBg.toArgb()
                nc.drawRoundRect(RectF(r[0].toFloat(), r[1].toFloat(), r[2].toFloat(), r[3].toFloat()), 2.5f * dens, 2.5f * dens, t.fill)
                t.stroke.color = pal.signText.toArgb(); t.stroke.strokeWidth = 1f
                nc.drawRoundRect(RectF(r[0].toFloat(), r[1].toFloat(), r[2].toFloat(), r[3].toFloat()), 2.5f * dens, 2.5f * dens, t.stroke)
                nc.drawText(ref, o.x, o.y + 4 * dens, sign)
                seen.getOrPut(ref) { ArrayList() } += o
            }
        }
    }

    // Terminal names.
    if (ppm > 0.2) m.buildings.forEach { (pts, name) ->
        if (name.isNullOrBlank() || abs(polygonArea(pts)) * ppm * ppm < 1500 * dens) return@forEach
        val c = v.pt(polygonCentroid(pts))
        val p = paintFor(true, 10.5f * dens, pal.text)
        val label = name.uppercase().take(28)
        val w = p.measureText(label) / 2
        if (free(doubleArrayOf((c.x - w).toDouble(), (c.y - 9 * dens).toDouble(), (c.x + w).toDouble(), (c.y + 4 * dens).toDouble()))) nc.drawText(label, c.x, c.y, p)
    }

    // Holding point names and stand numbers when zoomed in.
    if (ppm > 0.9) m.holds.forEach { (p, ref) ->
        if (ref.isNullOrBlank()) return@forEach
        val o = v.pt(p) + Offset(0f, -9 * dens)
        val pp = paintFor(true, 9.5f * dens, pal.hold)
        val w = pp.measureText(ref) / 2
        if (free(doubleArrayOf((o.x - w).toDouble(), (o.y - 9 * dens).toDouble(), (o.x + w).toDouble(), o.y.toDouble() + 2))) nc.drawText(ref, o.x, o.y, pp)
    }
    if (ppm > 1.2) m.stands.forEach { (p, ref) ->
        if (ref.isNullOrBlank()) return@forEach
        val o = v.pt(p) + Offset(0f, -5 * dens)
        val pp = paintFor(false, 9f * dens, pal.stand)
        val w = pp.measureText(ref) / 2
        if (free(doubleArrayOf((o.x - w).toDouble(), (o.y - 9 * dens).toDouble(), (o.x + w).toDouble(), o.y.toDouble() + 1))) nc.drawText(ref, o.x, o.y, pp)
    }
    m.aids.forEach { (p, _, label) ->
        val pp = paintFor(false, 9.5f * dens, pal.navaid)
        val w = pp.measureText(label) / 2
        val base = v.pt(p)
        // Below, above, right, left, diagonals, then further out: the first spot that is free.
        listOf(Offset(0f, 16 * dens), Offset(0f, -8 * dens), Offset(w + 10 * dens, 4 * dens), Offset(-w - 10 * dens, 4 * dens),
            Offset(w + 8 * dens, 16 * dens), Offset(-w - 8 * dens, 16 * dens), Offset(w + 8 * dens, -8 * dens), Offset(-w - 8 * dens, -8 * dens),
            Offset(0f, 29 * dens), Offset(0f, -21 * dens)).firstOrNull { d ->
            val o = base + d
            free(doubleArrayOf((o.x - w).toDouble(), (o.y - 9 * dens).toDouble(), (o.x + w).toDouble(), o.y.toDouble() + 2))
        }?.let { d -> val o = base + d; nc.drawText(label, o.x, o.y, pp) }
    }

    android.os.Trace.endSection()
    // Own-ship.
    if (here != null) {
        val o = v.pt(here)
        val ang = if (moving && trackDeg != null) v.screenBearing(trackDeg).toFloat() else 0f
        val sz = 13 * dens / 2
        val shape = Path().apply {
            moveTo(o.x, o.y - 2.0f * sz); lineTo(o.x + 0.35f * sz, o.y - 0.6f * sz); lineTo(o.x + 1.6f * sz, o.y + 0.2f * sz)
            lineTo(o.x + 1.6f * sz, o.y + 0.55f * sz); lineTo(o.x + 0.35f * sz, o.y + 0.25f * sz); lineTo(o.x + 0.25f * sz, o.y + 1.2f * sz)
            lineTo(o.x + 0.7f * sz, o.y + 1.6f * sz); lineTo(o.x - 0.7f * sz, o.y + 1.6f * sz); lineTo(o.x - 0.25f * sz, o.y + 1.2f * sz)
            lineTo(o.x - 0.35f * sz, o.y + 0.25f * sz); lineTo(o.x - 1.6f * sz, o.y + 0.55f * sz); lineTo(o.x - 1.6f * sz, o.y + 0.2f * sz)
            lineTo(o.x - 0.35f * sz, o.y - 0.6f * sz); close()
        }
        rotate(ang, o) {
            drawPath(shape, pal.ownshipEdge, style = Stroke(4f))
            drawPath(shape, pal.ownship)
        }
    }

    drawNorthArrow(v, pal, t, magVar, dens)
    drawScaleBar(ppm, pal, t, dens)
}

private fun DrawScope.drawStrip(s: DiagramModel.Strip, v: DiagramView, pal: DiagramPalette, ppm: Double) {
    val brg = Math.toRadians(s.trueBrgA)
    val ux = sin(brg); val uy = cos(brg)        // along runway (A -> B), metres
    val nx = uy; val ny = -ux                   // to the right of A -> B
    val hw = s.widthM / 2
    fun off(p: Pair<Double, Double>, along: Double, across: Double) = (p.first + ux * along + nx * across) to (p.second + uy * along + ny * across)
    val poly = listOf(off(s.a, 0.0, -hw), off(s.b, 0.0, -hw), off(s.b, 0.0, hw), off(s.a, 0.0, hw))
    val path = Path().apply { poly.forEachIndexed { i, p -> val o = v.pt(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }; close() }
    drawPath(path, pal.runway)
    drawPath(path, pal.runwayEdge, style = Stroke(1.2f))
    val wPx = s.widthM * ppm
    if (wPx < 6) return
    // Centreline: 30 m dashes, 20 m gaps, between the thresholds.
    val start = hypot(s.thrA.first - s.a.first, s.thrA.second - s.a.second)
    val stop = s.lengthM - hypot(s.thrB.first - s.b.first, s.thrB.second - s.b.second)
    val lw = max(1f, (0.9 * ppm).toFloat())
    var d = start + 60.0
    while (d + 30 < stop - 60) {
        drawLine(pal.marking, v.pt(off(s.a, d, 0.0)), v.pt(off(s.a, d + 30, 0.0)), strokeWidth = lw)
        d += 50.0
    }
    // Threshold bars (piano keys) at each landing threshold, and arrows over displaced sections.
    fun thresholdMarks(thrAlong: Double, dir: Double, displaced: Double) {
        val bars = 8
        for (k in 0 until bars) {
            val across = -hw + 3 + (k + 0.5) * (s.widthM - 6) / bars
            if (abs(across) < 2.5) continue
            drawLine(pal.marking, v.pt(off(s.a, thrAlong + dir * 6, across)), v.pt(off(s.a, thrAlong + dir * 36, across)), strokeWidth = max(1f, (1.8 * ppm).toFloat()))
        }
        drawLine(pal.marking, v.pt(off(s.a, thrAlong, -hw)), v.pt(off(s.a, thrAlong, hw)), strokeWidth = max(1.2f, (1.2 * ppm).toFloat()))
        if (displaced > 30) {
            var a = thrAlong - dir * 40
            while ((thrAlong - a) * dir < displaced - 10) {
                val tip = v.pt(off(s.a, a, 0.0)); val back = off(s.a, a - dir * 20, 0.0)
                drawLine(pal.marking, v.pt(back), tip, strokeWidth = lw)
                drawLine(pal.marking, v.pt(off(s.a, a - dir * 9, -4.0)), tip, strokeWidth = lw)
                drawLine(pal.marking, v.pt(off(s.a, a - dir * 9, 4.0)), tip, strokeWidth = lw)
                a -= dir * 60
            }
        }
    }
    thresholdMarks(start, 1.0, start)
    thresholdMarks(stop, -1.0, s.lengthM - stop)
    // Designators painted on the pavement, readable from the approach.
    if (wPx >= 26) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); color = pal.marking.toArgb(); textAlign = Paint.Align.CENTER
            textSize = (s.widthM * 0.55 * ppm).toFloat().coerceAtMost(60f)
        }
        val nc = drawContext.canvas.nativeCanvas
        listOf(Triple(s.desA, start + 70, s.trueBrgA), Triple(s.desB, stop - 70, s.trueBrgA + 180)).forEach { (des, along, b) ->
            val o = v.pt(off(s.a, along, 0.0))
            nc.save(); nc.rotate(v.screenBearing(b).toFloat(), o.x, o.y); nc.drawText(des, o.x, o.y + p.textSize / 2.8f, p); nc.restore()
        }
    }
}

private fun DrawScope.drawNorthArrow(v: DiagramView, pal: DiagramPalette, t: DiagramText, magVar: Double?, dens: Float) {
    val c = Offset(size.width - 30 * dens, 40 * dens)
    val len = 22 * dens
    fun arrow(bearing: Double, col: Color, label: String, dashed: Boolean) {
        val a = Math.toRadians(v.screenBearing(bearing))
        val tip = c + Offset((sin(a) * len).toFloat(), (-cos(a) * len).toFloat())
        val tail = c - Offset((sin(a) * len * 0.6).toFloat(), (-cos(a) * len * 0.6).toFloat())
        drawLine(col, tail, tip, strokeWidth = 2f, pathEffect = if (dashed) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5f, 4f)) else null)
        val l = Offset((sin(a - 2.7) * 7 * dens).toFloat(), (-cos(a - 2.7) * 7 * dens).toFloat())
        val r = Offset((sin(a + 2.7) * 7 * dens).toFloat(), (-cos(a + 2.7) * 7 * dens).toFloat())
        drawPath(Path().apply { moveTo(tip.x, tip.y); lineTo(tip.x + l.x, tip.y + l.y); lineTo(tip.x + r.x, tip.y + r.y); close() }, col)
        val p = t.bold.apply { textSize = 9.5f * dens; color = col.toArgb(); textAlign = Paint.Align.CENTER }
        val lp = c + Offset((sin(a) * (len + 9 * dens)).toFloat(), (-cos(a) * (len + 9 * dens)).toFloat() + 3 * dens)
        drawContext.canvas.nativeCanvas.drawText(label, lp.x, lp.y, p)
    }
    arrow(0.0, pal.text, "N", false)
    if (magVar != null) {
        val p = t.plain.apply { textSize = 9f * dens; color = pal.dim.toArgb(); textAlign = Paint.Align.CENTER }
        drawContext.canvas.nativeCanvas.drawText("VAR %.1f°%s".format(abs(magVar), if (magVar >= 0) "E" else "W"), c.x, c.y + len + 16 * dens, p)
    }
}

private fun DrawScope.drawScaleBar(ppm: Double, pal: DiagramPalette, t: DiagramText, dens: Float) {
    val maxPx = size.width * 0.28
    val m = niceStep(maxPx / ppm)
    if (m <= 0) return
    val px = (m * ppm).toFloat()
    val ft = niceStep(maxPx / ppm * M_TO_FT)
    val pxFt = (ft / M_TO_FT * ppm).toFloat()
    val x0 = 12 * dens; val y = size.height - 14 * dens
    val p = t.plain.apply { textSize = 9.5f * dens; color = pal.text.toArgb(); textAlign = Paint.Align.LEFT }
    drawLine(pal.text, Offset(x0, y), Offset(x0 + px, y), strokeWidth = 2f)
    drawLine(pal.text, Offset(x0, y - 4 * dens), Offset(x0, y + 1), strokeWidth = 2f)
    drawLine(pal.text, Offset(x0 + px, y - 4 * dens), Offset(x0 + px, y + 1), strokeWidth = 2f)
    drawContext.canvas.nativeCanvas.drawText(if (m >= 1000) "${(m / 1000).let { if (it % 1.0 == 0.0) it.toInt() else it }} km" else "${m.toInt()} m", x0 + px + 4 * dens, y + 3 * dens, p)
    val y2 = y - 12 * dens
    drawLine(pal.dim, Offset(x0, y2), Offset(x0 + pxFt, y2), strokeWidth = 2f)
    drawLine(pal.dim, Offset(x0, y2 - 4 * dens), Offset(x0, y2 + 1), strokeWidth = 2f)
    drawLine(pal.dim, Offset(x0 + pxFt, y2 - 4 * dens), Offset(x0 + pxFt, y2 + 1), strokeWidth = 2f)
    p.color = pal.dim.toArgb()
    drawContext.canvas.nativeCanvas.drawText("${ft.toInt()} ft", x0 + pxFt + 4 * dens, y2 + 3 * dens, p)
}

/** Point [distM] along [brgDeg] from a local-metre point (helper for callers outside this file). */
fun offsetLocal(p: Pair<Double, Double>, brgDeg: Double, distM: Double) =
    (p.first + distM * sin(Math.toRadians(brgDeg))) to (p.second + distM * cos(Math.toRadians(brgDeg)))

/** Geographic helper re-exported for approach drawings. */
fun extendedCentrePoint(thr: GeoPoint, finalTrueDeg: Double, distNm: Double) = destinationPoint(thr.lat, thr.lon, finalTrueDeg + 180.0, distNm * 1852.0)

/** Occupied screen rectangles bucketed by cell, so a label test looks at its neighbours only, not at every rect. */
private class LabelGrid(private val cell: Float) {
    private val cells = HashMap<Long, MutableList<DoubleArray>>()
    private inline fun each(r: DoubleArray, f: (Long) -> Unit) {
        val x0 = kotlin.math.floor(r[0] / cell).toInt(); val x1 = kotlin.math.floor(r[2] / cell).toInt()
        val y0 = kotlin.math.floor(r[1] / cell).toInt(); val y1 = kotlin.math.floor(r[3] / cell).toInt()
        for (x in x0..x1) for (y in y0..y1) f((x.toLong() shl 32) or (y.toLong() and 0xffffffffL))
    }
    operator fun plusAssign(r: DoubleArray) { each(r) { cells.getOrPut(it) { ArrayList(4) } += r } }
    fun overlaps(r: DoubleArray): Boolean { each(r) { k -> if (cells[k]?.any { rectsOverlap(it, r) } == true) return true }; return false }
}

/**
 * The pavement and buildings drawn once into a bitmap (in the unrotated view at the current scale), then drawn
 * each frame as one image under the view's rotation and offset. Stroking thousands of paths every frame under a
 * changing rotation kept TAXI/CHARTS at 14-22% janky frames on the Fold (build 227) even with cached paths.
 * Redrawn only when the scale changes or the view centre moves out of the margin.
 */
private class DiagramGeoCache {
    private var bmp: androidx.compose.ui.graphics.ImageBitmap? = null
    private var ppm = 0.0
    private var cx = 0.0; private var cy = 0.0
    private var side = 0

    fun draw(scope: DrawScope, m: DiagramModel, pal: DiagramPalette, v: DiagramView) = with(scope) {
        // Farthest screen corner from the pivot: the image must cover it under any rotation.
        val r = listOf(Offset.Zero, Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height))
            .maxOf { (it - v.pivot).getDistance() }
        // The image is reused at another scale (k) within 0.8-1.25x: a pane resize, a pinch or a banner changing
        // the canvas height no longer redraws the whole bitmap every frame (suspected cause of CHARTS 64% janky).
        val k = if (ppm > 0) v.ppm / ppm else 1.0
        val rImg = r / k   // the corner radius in image pixels
        val shiftPx = hypot(v.centre.first - cx, v.centre.second - cy) * ppm
        val stale = bmp == null || k < 0.8 || k > 1.25 || shiftPx > (side / 2.0 - rImg)
        if (stale) render(m, pal, v, (2.5f * r + 2 * MARGIN_PX).toInt().coerceAtMost(4096))
        val img = bmp ?: return@with
        val kk = (v.ppm / ppm).toFloat()
        val dx = ((cx - v.centre.first) * ppm).toFloat()
        val dy = (-(cy - v.centre.second) * ppm).toFloat()
        withTransform({
            translate(v.pivot.x, v.pivot.y)
            rotate(Math.toDegrees(v.rotRad).toFloat(), Offset.Zero)
            scale(kk, kk, Offset.Zero)
        }) {
            drawImage(img, topLeft = Offset(dx - side / 2f, dy - side / 2f))
        }
    }

    // Debug timing (VCSmoke): frames, mean/max draw ms and bitmap renders, every 3 s.
    private var nFrames = 0; private var sumNs = 0L; private var maxNs = 0L; private var renders = 0; private var lastLog = 0L
    fun stat(ns: Long) {
        nFrames++; sumNs += ns; if (ns > maxNs) maxNs = ns
        val now = System.nanoTime()
        if (lastLog == 0L) lastLog = now
        if (now - lastLog > 3_000_000_000L) {
            android.util.Log.i("VCSmoke", "diagram frames=$nFrames meanMs=${"%.1f".format(sumNs / 1e6 / nFrames)} maxMs=${"%.1f".format(maxNs / 1e6)} renders=$renders side=$side")
            nFrames = 0; sumNs = 0; maxNs = 0; renders = 0; lastLog = now
        }
    }

    private fun DrawScope.render(m: DiagramModel, pal: DiagramPalette, v: DiagramView, need: Int) {
        renders++
        if (bmp == null || side < need || side > need * 3 / 2) {
            bmp = androidx.compose.ui.graphics.ImageBitmap(need, need, androidx.compose.ui.graphics.ImageBitmapConfig.Rgb565)
            side = need
        }
        ppm = v.ppm; cx = v.centre.first; cy = v.centre.second
        val px = (1.0 / ppm).toFloat()
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
            this, layoutDirection, androidx.compose.ui.graphics.Canvas(bmp!!), androidx.compose.ui.geometry.Size(side.toFloat(), side.toFloat()),
        ) {
            drawRect(pal.bg)
            withTransform({
                translate(side / 2f, side / 2f)
                scale(ppm.toFloat(), ppm.toFloat(), Offset.Zero)
                translate(-cx.toFloat(), cy.toFloat())
            }) {
                m.apronPaths.forEach { drawPath(it, pal.apron) }
                m.buildingPaths.forEach { p ->
                    drawPath(p, pal.building)
                    drawPath(p, pal.buildingEdge, style = Stroke(px))
                }
                m.taxiPaths.forEachIndexed { i, p ->
                    val w = m.taxiways[i].third
                    drawPath(p, pal.taxiway, style = Stroke(max(w, 2.0 / ppm).toFloat(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                m.taxiPaths.forEachIndexed { i, p ->
                    val w = m.taxiways[i].third
                    if (w * ppm >= 5) drawPath(p, pal.taxiLine, style = Stroke(max(1.2f, (0.15 * ppm).toFloat().coerceAtMost(2.5f)) * px, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                m.osmRunwayPaths.forEachIndexed { i, p ->
                    drawPath(p, pal.runway, style = Stroke(max(m.osmRunways[i].second, 3.0 / ppm).toFloat(), cap = StrokeCap.Butt))
                }
            }
        }
    }

    companion object { const val MARGIN_PX = 384f }
}
