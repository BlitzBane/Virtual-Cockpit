package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.adityaapte.virtualcockpit.navmath.FlightTrack
import com.adityaapte.virtualcockpit.navmath.TrackPoint
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.max

/* ------------------------------------------------------------------------------------------------
 * Relive replay over a styled MapLibre map.
 * Uses the same style chain as the Map tab: the offline Protomaps style when a pack is installed,
 * else the bundled dark style (CARTO tiles, which need a network or a cached corridor). When neither
 * can draw (no pack and offline) or the style fails to load, the caller falls back to the vector view.
 * ---------------------------------------------------------------------------------------------- */

private const val REPLAY_STYLE_ASSET = "asset://styles/offlinedarkstyle.json"

/** True when a styled replay map can actually show tiles: an offline pack is installed, or the phone is online. */
fun replayMapUsable(ctx: Context): Boolean {
    if (runCatching { BasemapPacks.styleJson(ctx) }.getOrNull() != null) return true
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
    val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
    return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

private fun lineOf(points: List<TrackPoint>, idx: IntArray, upTo: Int = Int.MAX_VALUE, tail: TrackPoint? = null): LineString {
    val lons = FlightReplay.unwrap(points.map { it.lon })
    val pts = ArrayList<Point>()
    for (i in idx) { if (i > upTo) break; pts += Point.fromLngLat(lons[i], points[i].lat) }
    tail?.let { t -> val i = points.indexOf(t).takeIf { it >= 0 }; pts += Point.fromLngLat(i?.let { lons[it] } ?: t.lon, t.lat) }
    if (pts.size == 1) pts += pts[0]
    return LineString.fromLngLats(pts)
}

/**
 * Styled map replay: full track (magenta, dim), the flown part (bright), origin/destination
 * beacons and the aircraft at [idx]. [follow] keeps the aircraft centred; [fitKey] changes re-fit
 * the whole track. [onFailed] is called once if the style cannot load, so the caller can fall back.
 */
@Composable
fun ReplayMap(
    points: List<TrackPoint>,
    idx: Int,
    follow: Boolean,
    fitKey: Int,
    traffic: List<AdsbStore.Traffic>,
    modifier: Modifier = Modifier,
    onFailed: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val mapView: MapView = rememberMapViewWithLifecycle()
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val dec = remember(points) { FlightReplay.decimate(points.size, 1500) }
    val lonsUnwrapped = remember(points) { FlightReplay.unwrap(points.map { it.lon }) }
    val magenta = Av.magenta.toArgb(); val cyan = Av.cyan.toArgb(); val text = Av.text.toArgb()
    val green = Av.green.toArgb(); val amber = Av.amber.toArgb(); val bg = Av.bg.toArgb()

    LaunchedEffect(mapView) {
        mapView.addOnDidFailLoadingMapListener { msg -> onFailed(msg ?: "map style failed") }
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.apply {
                isRotateGesturesEnabled = false; isTiltGesturesEnabled = false
                isCompassEnabled = false; isAttributionEnabled = true; isLogoEnabled = false
            }
            val pm = runCatching { BasemapPacks.styleJson(ctx) }.getOrNull()
            val builder = if (pm != null) Style.Builder().fromJson(pm) else Style.Builder().fromUri(REPLAY_STYLE_ASSET)
            m.setStyle(builder) { st ->
                runCatching {
                    st.addSource(GeoJsonSource("rp_track", lineOf(points, dec)))
                    st.addSource(GeoJsonSource("rp_flown", lineOf(points, dec, 0)))
                    st.addSource(GeoJsonSource("rp_traffic"))
                    st.addSource(GeoJsonSource("rp_ends", FeatureCollection.fromFeatures(listOf(
                        Feature.fromGeometry(Point.fromLngLat(lonsUnwrapped.first(), points.first().lat)).apply { addStringProperty("k", "from") },
                        Feature.fromGeometry(Point.fromLngLat(lonsUnwrapped.last(), points.last().lat)).apply { addStringProperty("k", "to") },
                    ))))
                    st.addSource(GeoJsonSource("rp_ac"))
                    val round = arrayOf(PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
                    st.addLayer(LineLayer("rp_track_glow", "rp_track").withProperties(PropertyFactory.lineColor(magenta), PropertyFactory.lineWidth(8f), PropertyFactory.lineOpacity(0.15f), PropertyFactory.lineBlur(4f), *round))
                    st.addLayer(LineLayer("rp_track_line", "rp_track").withProperties(PropertyFactory.lineColor(magenta), PropertyFactory.lineWidth(2.5f), PropertyFactory.lineOpacity(0.6f), *round))
                    st.addLayer(LineLayer("rp_flown_line", "rp_flown").withProperties(PropertyFactory.lineColor(cyan), PropertyFactory.lineWidth(4f), *round))
                    st.addLayer(LineLayer("rp_traffic_trail", "rp_traffic").withProperties(PropertyFactory.lineColor(amber), PropertyFactory.lineWidth(1.5f), PropertyFactory.lineOpacity(0.6f)))
                    st.addLayer(CircleLayer("rp_traffic_dot", "rp_traffic").withProperties(PropertyFactory.circleColor(amber), PropertyFactory.circleRadius(4f)))
                    st.addLayer(CircleLayer("rp_ends_halo", "rp_ends").withProperties(PropertyFactory.circleColor(text), PropertyFactory.circleOpacity(0.18f), PropertyFactory.circleRadius(13f)))
                    st.addLayer(CircleLayer("rp_ends_dot", "rp_ends").withProperties(
                        PropertyFactory.circleColor(org.maplibre.android.style.expressions.Expression.match(
                            org.maplibre.android.style.expressions.Expression.get("k"),
                            org.maplibre.android.style.expressions.Expression.color(amber),
                            org.maplibre.android.style.expressions.Expression.stop("from", org.maplibre.android.style.expressions.Expression.color(green)))),
                        PropertyFactory.circleRadius(6f), PropertyFactory.circleStrokeColor(bg), PropertyFactory.circleStrokeWidth(2f)))
                    st.addLayer(CircleLayer("rp_ac_halo", "rp_ac").withProperties(PropertyFactory.circleColor(cyan), PropertyFactory.circleOpacity(0.25f), PropertyFactory.circleRadius(16f)))
                    st.addLayer(CircleLayer("rp_ac_dot", "rp_ac").withProperties(PropertyFactory.circleColor(cyan), PropertyFactory.circleRadius(7f), PropertyFactory.circleStrokeColor(text), PropertyFactory.circleStrokeWidth(2.5f)))
                    style = st
                }.onFailure { onFailed(it.message ?: "overlay failed") }
            }
        }
    }
    // Fit the whole track (on load, and on FIT).
    LaunchedEffect(map, style, fitKey) {
        val m = map ?: return@LaunchedEffect; style ?: return@LaunchedEffect
        val pad = (36 * ctx.resources.displayMetrics.density).toInt()
        runCatching {
            val b = LatLngBounds.Builder()
            dec.forEach { b.include(LatLng(points[it].lat, lonsUnwrapped[it])) }
            m.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), pad))
        }.onFailure { m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(points[idx].lat, points[idx].lon), 11.0)) }
    }
    // Replay cursor: flown segment, aircraft, traffic at that moment.
    LaunchedEffect(style, idx, traffic) {
        val st = style ?: return@LaunchedEffect
        val p = points[idx]
        runCatching {
            st.getSourceAs<GeoJsonSource>("rp_flown")?.setGeoJson(lineOf(points, dec, idx, p))
            st.getSourceAs<GeoJsonSource>("rp_ac")?.setGeoJson(Point.fromLngLat(lonsUnwrapped[idx], p.lat))
            if (traffic.isNotEmpty()) {
                val now = p.utcMs
                val feats = traffic.flatMap { tr ->
                    val recent = tr.pts.filter { it.utcMs in (now - 180_000)..now }
                    val cur = recent.lastOrNull()?.takeIf { now - it.utcMs < 90_000 } ?: return@flatMap emptyList()
                    listOfNotNull(
                        Feature.fromGeometry(Point.fromLngLat(cur.lon, cur.lat)),
                        recent.takeIf { it.size >= 2 }?.let { r -> Feature.fromGeometry(LineString.fromLngLats(r.map { Point.fromLngLat(it.lon, it.lat) })) }
                    )
                }
                st.getSourceAs<GeoJsonSource>("rp_traffic")?.setGeoJson(FeatureCollection.fromFeatures(feats))
            }
        }
        if (follow) map?.easeCamera(CameraUpdateFactory.newLatLng(LatLng(p.lat, lonsUnwrapped[idx])), 250)
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

/* ------------------------------------------------------------------------------------------------
 * Altitude / ground-speed profile with phase bands and a scrubbable playhead.
 * ---------------------------------------------------------------------------------------------- */

enum class ProfileSeries(val label: String) { BOTH("ALT + GS"), ALT("ALT"), GS("GS") }

@Composable
fun ProfileChart(
    points: List<TrackPoint>,
    phases: List<FlightTrack.PhaseSpan>,
    idx: Int,
    series: ProfileSeries,
    phaseColor: (FlightTrack.Phase) -> Color,
    modifier: Modifier = Modifier,
    onScrub: (Int) -> Unit,
) {
    val samples = remember(points) { FlightReplay.profile(points, 700) }
    val maxAlt = remember(samples) { max(1000.0, samples.maxOf { it.altFt ?: 0.0 }) }
    val maxGs = remember(samples) { max(50.0, samples.maxOf { it.gsKt ?: 0.0 }) }
    val t0 = points.first().utcMs
    val span = max(1L, points.last().utcMs - t0).toFloat()
    val cyan = Av.cyan; val amber = Av.amber; val grid = Av.lineSubtle; val dim = Av.dim; val text = Av.text; val panel = Av.panel; val bg = Av.bg
    val tnum = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; fontFeatureSettings = "tnum" } }
    fun scrubAt(x: Float, w: Float, left: Float, right: Float) {
        val f = ((x - left) / (w - left - right)).coerceIn(0f, 1f)
        onScrub(FlightReplay.indexAt(points, t0 + (f * span).toLong()))
    }
    Canvas(
        modifier
            .clip(RoundedCornerShape(AvRadius.md))
            .background(panel)
            .border(1.dp, Av.lineSubtle, RoundedCornerShape(AvRadius.md))
            .pointerInput(points) { detectTapGestures { o -> scrubAt(o.x, size.width.toFloat(), 56f * density / 2.6f + 40f, 52f) } }
            .pointerInput(points) { detectHorizontalDragGestures { ch, _ -> scrubAt(ch.position.x, size.width.toFloat(), 56f * density / 2.6f + 40f, 52f) } }
    ) {
        val left = 56f * density / 2.6f + 40f; val right = 52f
        val top = 30f * density / 2.6f + 24f; val bandH = 5.dp.toPx(); val bottom = 18.dp.toPx()
        val plotW = size.width - left - right; val plotH = size.height - top - bottom - bandH - 4.dp.toPx()
        val plotTop = top
        fun x(t: Float) = left + t * plotW
        fun yAlt(a: Double) = plotTop + plotH - (a / maxAlt).toFloat() * plotH
        fun yGs(g: Double) = plotTop + plotH - (g / maxGs).toFloat() * plotH
        tnum.textSize = 10.dp.toPx() * 0.95f
        // Grid + axis labels.
        for (k in 0..4) {
            val y = plotTop + plotH * k / 4f
            drawLine(grid, Offset(left, y), Offset(left + plotW, y), 1f)
            if (series != ProfileSeries.GS) { tnum.color = cyan.copy(alpha = 0.85f).toArgb(); tnum.textAlign = Paint.Align.RIGHT
                drawContext.canvas.nativeCanvas.drawText(FlightReplay.altLabel(maxAlt * (4 - k) / 4).replace(" ft", ""), left - 8f, y + tnum.textSize / 3, tnum) }
            if (series != ProfileSeries.ALT) { tnum.color = amber.copy(alpha = 0.85f).toArgb(); tnum.textAlign = Paint.Align.LEFT
                drawContext.canvas.nativeCanvas.drawText("${(maxGs * (4 - k) / 4).toInt()}", left + plotW + 6f, y + tnum.textSize / 3, tnum) }
        }
        // Phase bands under the plot.
        val bandY = plotTop + plotH + 4.dp.toPx()
        phases.forEach { p ->
            val x0 = x((p.startMs - t0) / span); val x1 = x((p.endMs - t0) / span)
            drawRect(phaseColor(p.phase), Offset(x0, bandY), Size((x1 - x0).coerceAtLeast(1f), bandH))
        }
        // Time axis: start / end local times.
        tnum.color = dim.toArgb(); tnum.textAlign = Paint.Align.LEFT
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault())
        drawContext.canvas.nativeCanvas.drawText(fmt.format(java.time.Instant.ofEpochMilli(t0)), left, size.height - 5.dp.toPx(), tnum)
        tnum.textAlign = Paint.Align.RIGHT
        drawContext.canvas.nativeCanvas.drawText(fmt.format(java.time.Instant.ofEpochMilli(points.last().utcMs)), left + plotW, size.height - 5.dp.toPx(), tnum)
        // Altitude: gradient area + line.
        if (series != ProfileSeries.GS) {
            val line = Path(); val area = Path(); var started = false
            samples.forEach { s -> val a = s.altFt ?: return@forEach
                if (!started) { line.moveTo(x(s.t), yAlt(a)); area.moveTo(x(s.t), plotTop + plotH); area.lineTo(x(s.t), yAlt(a)); started = true }
                else { line.lineTo(x(s.t), yAlt(a)); area.lineTo(x(s.t), yAlt(a)) } }
            if (started) {
                area.lineTo(x(samples.last { it.altFt != null }.t), plotTop + plotH); area.close()
                drawPath(area, Brush.verticalGradient(listOf(cyan.copy(alpha = 0.38f), cyan.copy(alpha = 0.02f)), plotTop, plotTop + plotH))
                drawPath(line, cyan, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        // Ground speed line.
        if (series != ProfileSeries.ALT) {
            val gl = Path(); var st = false
            samples.forEach { s -> val g = s.gsKt ?: return@forEach
                if (!st) { gl.moveTo(x(s.t), yGs(g)); st = true } else gl.lineTo(x(s.t), yGs(g)) }
            if (st) drawPath(gl, amber, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        // Playhead + readout bubble.
        val p = points[idx]; val px = x((p.utcMs - t0) / span)
        drawLine(text.copy(alpha = 0.7f), Offset(px, plotTop), Offset(px, plotTop + plotH + bandH + 4.dp.toPx()), 1.5.dp.toPx())
        p.altM?.let { a -> if (series != ProfileSeries.GS) { val y = yAlt(a * com.adityaapte.virtualcockpit.navmath.M_TO_FT); drawCircle(bg, 6.dp.toPx(), Offset(px, y)); drawCircle(cyan, 4.dp.toPx(), Offset(px, y)) } }
        p.speedMps?.let { g -> if (series != ProfileSeries.ALT) { val y = yGs(g * com.adityaapte.virtualcockpit.navmath.MPS_TO_KT); drawCircle(bg, 5.dp.toPx(), Offset(px, y)); drawCircle(amber, 3.5.dp.toPx(), Offset(px, y)) } }
        val label = listOfNotNull(
            if (series != ProfileSeries.GS) FlightReplay.altLabel(p.altM?.let { it * com.adityaapte.virtualcockpit.navmath.M_TO_FT }) else null,
            if (series != ProfileSeries.ALT) p.speedMps?.let { "${(it * com.adityaapte.virtualcockpit.navmath.MPS_TO_KT).toInt()} kt" } ?: "— kt" else null,
            java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(p.utcMs)),
        ).joinToString("  ·  ")
        tnum.textSize = 11.dp.toPx(); tnum.textAlign = Paint.Align.LEFT; tnum.isFakeBoldText = true
        val tw = tnum.measureText(label); val bw = tw + 16.dp.toPx(); val bh = 20.dp.toPx()
        val bx = (px - bw / 2).coerceIn(4f, (size.width - bw - 4f).coerceAtLeast(4f)); val by = 4.dp.toPx()
        drawRoundRect(bg.copy(alpha = 0.9f), Offset(bx, by), Size(bw, bh), androidx.compose.ui.geometry.CornerRadius(bh / 2))
        drawRoundRect(text.copy(alpha = 0.35f), Offset(bx, by), Size(bw, bh), androidx.compose.ui.geometry.CornerRadius(bh / 2), style = Stroke(1f))
        tnum.color = text.toArgb()
        drawContext.canvas.nativeCanvas.drawText(label, bx + 8.dp.toPx(), by + bh / 2 + tnum.textSize / 3, tnum)
        tnum.isFakeBoldText = false
    }
}

/* ------------------------------------------------------------------------------------------------
 * 1080 x 1350 share card.
 * ---------------------------------------------------------------------------------------------- */

/** Everything the card shows. Optional fields are simply left off the card when null/empty. */
class ShareCardInput(
    val fromIdent: String?, val toIdent: String?,
    val fromName: String?, val toName: String?,
    val dateText: String, val badge: String?,
    val points: List<TrackPoint>,
    val phases: List<FlightTrack.PhaseSpan>,
    val stats: List<FlightReplay.Stat>,
    val phaseArgb: (FlightTrack.Phase) -> Int,
)

/** Draws the card into a new 1080 x 1350 bitmap. Never throws on short or incomplete recordings. */
fun renderShareCard(inp: ShareCardInput): Bitmap {
    val W = 1080f; val H = 1350f
    val bmp = Bitmap.createBitmap(W.toInt(), H.toInt(), Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val ink = 0xFFEAF2FB.toInt(); val dim = 0xFF8C9BB0.toInt(); val faint = 0xFF4A586B.toInt()
    val cyan = 0xFF3FD6FF.toInt(); val magenta = 0xFFFF5AD9.toInt(); val green = 0xFF3DDC97.toInt(); val amber = 0xFFFFB547.toInt()
    val mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); val monoB = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    val sans = Typeface.create("sans-serif", Typeface.NORMAL); val sansB = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun text(t: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface = mono, align: Paint.Align = Paint.Align.LEFT, spacing: Float = 0f) {
        p.reset(); p.isAntiAlias = true; p.typeface = tf; p.textSize = size; p.color = color; p.textAlign = align
        p.letterSpacing = spacing; p.fontFeatureSettings = "tnum"; c.drawText(t, x, y, p)
    }
    fun fit(t: String, maxW: Float, size: Float, tf: Typeface): String {
        p.typeface = tf; p.textSize = size; if (p.measureText(t) <= maxW) return t
        var s = t; while (s.length > 1 && p.measureText("$s…") > maxW) s = s.dropLast(1); return "$s…"
    }

    // Backdrop: obsidian linear wash + cyan/magenta radial glows.
    p.shader = LinearGradient(0f, 0f, 0f, H, intArrayOf(0xFF070B12.toInt(), 0xFF0B1220.toInt(), 0xFF05080D.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    c.drawRect(0f, 0f, W, H, p)
    p.shader = RadialGradient(W * 0.85f, 260f, 700f, 0x3324A8D8, 0x0024A8D8, Shader.TileMode.CLAMP); c.drawRect(0f, 0f, W, H, p)
    p.shader = RadialGradient(W * 0.1f, 900f, 650f, 0x22FF5AD9, 0x00FF5AD9, Shader.TileMode.CLAMP); c.drawRect(0f, 0f, W, H, p)
    p.shader = null

    // Hairline frame with corner ticks.
    val frame = RectF(36f, 36f, W - 36f, H - 36f)
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = 0x33FFFFFF
    c.drawRoundRect(frame, 28f, 28f, p)
    p.color = 0x99FFFFFF.toInt(); p.strokeWidth = 3f
    listOf(frame.left to frame.top, frame.right to frame.top, frame.left to frame.bottom, frame.right to frame.bottom).forEach { (x, y) ->
        val dx = if (x < W / 2) 1 else -1; val dy = if (y < H / 2) 1 else -1
        c.drawLine(x + dx * 14f, y + dy * 48f, x + dx * 14f, y + dy * 14f, p); c.drawLine(x + dx * 14f, y + dy * 14f, x + dx * 48f, y + dy * 14f, p)
    }
    p.style = Paint.Style.FILL

    // Header: wordmark badge (left), date + flight badge (right).
    p.color = 0x1A3FD6FF; c.drawRoundRect(RectF(76f, 80f, 418f, 128f), 24f, 24f, p)
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = 0x663FD6FF; c.drawRoundRect(RectF(76f, 80f, 418f, 128f), 24f, 24f, p); p.style = Paint.Style.FILL
    p.color = cyan; c.drawCircle(102f, 104f, 6f, p)
    text("VIRTUAL COCKPIT", 120f, 114f, 26f, cyan, monoB, spacing = 0.12f)
    text(inp.dateText.uppercase(), W - 76f, 114f, 26f, dim, mono, Paint.Align.RIGHT)

    // Hero route: VOMM ✈ VICG with names beneath.
    val from = inp.fromIdent ?: "ORIGIN"; val to = inp.toIdent ?: "DEST"
    text(from, 76f, 278f, 128f, ink, monoB)
    text(to, W - 76f, 278f, 128f, ink, monoB, Paint.Align.RIGHT)
    p.reset(); p.isAntiAlias = true; p.typeface = monoB; p.textSize = 128f
    val fromEnd = 76f + p.measureText(from); val toStart = W - 76f - p.measureText(to)
    val midY = 236f
    if (toStart - fromEnd > 90f) {
        p.color = 0x55FFFFFF; p.strokeWidth = 2f
        p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 10f), 0f)
        c.drawLine(fromEnd + 24f, midY, toStart - 24f, midY, p); p.pathEffect = null
        text("✈", (fromEnd + toStart) / 2, midY + 18f, 52f, magenta, sans, Paint.Align.CENTER)
    }
    inp.fromName?.let { text(fit(it.uppercase(), W / 2 - 100f, 26f, sansB), 78f, 326f, 26f, dim, sansB, spacing = 0.04f) }
    inp.toName?.let { text(fit(it.uppercase(), W / 2 - 100f, 26f, sansB), W - 78f, 326f, 26f, dim, sansB, Paint.Align.RIGHT, 0.04f) }
    // Flight-number badge sits in the header between the wordmark and the date, so it never meets the names.
    inp.badge?.let { raw ->
        p.reset(); p.isAntiAlias = true; p.typeface = mono; p.textSize = 26f
        val dateW = p.measureText(inp.dateText.uppercase())
        val slotL = 440f; val slotR = W - 76f - dateW - 22f
        val b = fit(raw, slotR - slotL - 40f, 26f, monoB)
        p.typeface = monoB; p.textSize = 26f
        val bw = p.measureText(b) + 40f
        if (bw <= slotR - slotL) {
            val cx = (slotL + slotR) / 2; val r = RectF(cx - bw / 2, 80f, cx + bw / 2, 128f)
            p.color = 0x22FF5AD9; c.drawRoundRect(r, 24f, 24f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = 0x88FF5AD9.toInt(); c.drawRoundRect(r, 24f, 24f, p); p.style = Paint.Style.FILL
            text(b, cx, 114f, 26f, magenta, monoB, Paint.Align.CENTER)
        }
    }

    // Route panel with graticule.
    val box = RectF(76f, 384f, W - 76f, 884f)
    p.color = 0x14FFFFFF; c.drawRoundRect(box, 24f, 24f, p)
    p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f; p.color = 0x22FFFFFF; c.drawRoundRect(box, 24f, 24f, p)
    c.save(); c.clipRect(box)
    p.color = 0x12FFFFFF; p.strokeWidth = 1f
    var gx = box.left + 60f; while (gx < box.right) { c.drawLine(gx, box.top, gx, box.bottom, p); gx += 80f }
    var gy = box.top + 50f; while (gy < box.bottom) { c.drawLine(box.left, gy, box.right, gy, p); gy += 80f }
    val pts = inp.points
    if (pts.size >= 2) {
        val dec = FlightReplay.decimate(pts.size, 1200)
        val xy = FlightReplay.project(dec.map { pts[it].lat to pts[it].lon }, box.width(), box.height(), 70f)
            .map { (x, y) -> box.left + x to box.top + y }
        val path = android.graphics.Path()
        xy.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        // Glow: wide blurred passes, then a crisp gradient core.
        p.maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL); p.strokeWidth = 20f; p.color = 0x55FF5AD9; c.drawPath(path, p)
        p.maskFilter = BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL); p.strokeWidth = 10f; p.color = 0x88FF5AD9.toInt(); c.drawPath(path, p)
        p.maskFilter = null; p.strokeWidth = 5f
        p.shader = LinearGradient(xy.first().first, xy.first().second, xy.last().first, xy.last().second, cyan, magenta, Shader.TileMode.CLAMP)
        c.drawPath(path, p); p.shader = null
        // Tick accents every ~1/8 of the track.
        p.style = Paint.Style.FILL; p.color = 0xCCFFFFFF.toInt()
        for (k in 1..7) { val (x, y) = xy[(xy.size - 1) * k / 8]; c.drawCircle(x, y, 3.5f, p) }
        // Beacons.
        listOf(Triple(xy.first(), green, inp.fromIdent), Triple(xy.last(), amber, inp.toIdent)).forEach { (pt, col, id) ->
            val (x, y) = pt
            p.shader = RadialGradient(x, y, 46f, (col and 0x00FFFFFF) or 0x66000000, col and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, 46f, p); p.shader = null
            p.color = 0xFF05080D.toInt(); c.drawCircle(x, y, 13f, p); p.color = col; c.drawCircle(x, y, 9f, p)
            id?.let {
                val right = x < box.centerX()
                text(it, if (right) x + 24f else x - 24f, y - 18f, 30f, ink, monoB, if (right) Paint.Align.LEFT else Paint.Align.RIGHT)
            }
        }
    } else {
        text("No GPS positions recorded", box.centerX(), box.centerY(), 32f, dim, sans, Paint.Align.CENTER)
    }
    c.restore()

    // Stat grid: up to 8 real values, 4 per row.
    val stats = inp.stats.take(8)
    val cols = 4; val gridTop = 930f; val cellW = (W - 152f) / cols; val rowH = 116f
    stats.forEachIndexed { i, s ->
        val col = i % cols; val row = i / cols
        val x = 76f + col * cellW; val y = gridTop + row * rowH
        if (col > 0) { p.style = Paint.Style.FILL; p.color = 0x22FFFFFF; c.drawRect(x - 1f, y + 6f, x, y + 88f, p) }
        val pad = if (col == 0) 0f else 22f
        text(s.label, x + pad, y + 30f, 22f, dim, mono, spacing = 0.1f)
        // Shrink long values (e.g. "1,750 FPM") to fit the cell rather than cutting them off.
        var size = 42f; p.typeface = monoB
        while (size > 26f) { p.textSize = size; if (p.measureText(s.value) <= cellW - pad - 10f) break; size -= 2f }
        text(fit(s.value, cellW - pad - 10f, size, monoB), x + pad, y + 82f, size, if (i == 0) cyan else ink, monoB)
    }

    // Altitude sparkline, coloured by phase, along the bottom.
    val spark = FlightReplay.sparkline(pts, 220)
    val sTop = 1176f; val sBot = 1250f; val sL = 76f; val sR = W - 76f
    if (spark.size >= 2) {
        val t0 = pts.first().utcMs; val span = max(1L, pts.last().utcMs - t0).toFloat()
        val area = android.graphics.Path(); area.moveTo(sL + spark[0].first * (sR - sL), sBot)
        spark.forEach { (x, y) -> area.lineTo(sL + x * (sR - sL), sBot - y * (sBot - sTop)) }
        area.lineTo(sL + spark.last().first * (sR - sL), sBot); area.close()
        p.style = Paint.Style.FILL; p.shader = LinearGradient(0f, sTop, 0f, sBot, 0x553FD6FF, 0x003FD6FF, Shader.TileMode.CLAMP); c.drawPath(area, p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f; p.strokeCap = Paint.Cap.ROUND
        for (i in 1 until spark.size) {
            val (x0, y0) = spark[i - 1]; val (x1, y1) = spark[i]
            val tMs = t0 + (x1 * span).toLong()
            p.color = inp.phases.firstOrNull { tMs in it.startMs..it.endMs }?.let { inp.phaseArgb(it.phase) } ?: cyan
            c.drawLine(sL + x0 * (sR - sL), sBot - y0 * (sBot - sTop), sL + x1 * (sR - sL), sBot - y1 * (sBot - sTop), p)
        }
        p.style = Paint.Style.FILL
    }
    p.color = 0x22FFFFFF; c.drawRect(sL, sBot + 2f, sR, sBot + 3.5f, p)
    text("ALTITUDE PROFILE", sL, sTop - 14f, 20f, faint, mono, spacing = 0.12f)
    text("Phone GPS · not for navigation", W / 2, H - 62f, 22f, faint, sans, Paint.Align.CENTER)
    return bmp
}
