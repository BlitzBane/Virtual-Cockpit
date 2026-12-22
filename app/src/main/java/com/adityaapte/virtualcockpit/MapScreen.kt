package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.*
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.formatEta
import com.adityaapte.virtualcockpit.navmath.magneticToTrue
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import android.view.View
import kotlin.math.*


private const val WORLD_ZOOM = 1.5
/** How long after the last touch a zoom still counts as the user's (double-tap and pinch run on after it). */
private const val USER_ZOOM_MS = 1500L
private const val AIRCRAFT_ICON_ID = "aircraft_icon"
private const val AIRCRAFT_SRC_ID = "aircraft_src"
private const val AIRCRAFT_LAYER_ID = "aircraft_layer"

private const val TRAIL_SRC_ID = "trail_src"
private const val TRAIL_LAYER_ID = "trail_layer"

/**
 * The basemap label layer just above its last fill/line layer: overlay lines (route, trail, FIR) go below it,
 * so place names draw over them, while every pack's land and roads stay underneath. Null without one.
 */
private fun basemapLabelAnchor(style: Style): String? {
    // Basemap layers read the style's tile sources; every overlay of ours reads a GeoJSON source.
    val geo = style.sources.filterIsInstance<GeoJsonSource>().map { it.id }.toSet()
    fun ours(l: org.maplibre.android.style.layers.Layer): Boolean = when (l) {
        is LineLayer -> l.sourceId in geo
        is SymbolLayer -> l.sourceId in geo
        is CircleLayer -> l.sourceId in geo
        is org.maplibre.android.style.layers.FillLayer -> l.sourceId in geo
        else -> false
    }
    val all = style.layers
    val lastGeo = all.indexOfLast { !ours(it) && it !is SymbolLayer }
    return all.drop(lastGeo + 1).firstOrNull { !ours(it) && it is SymbolLayer }?.id
}

private const val AIRPORT_SRC_ID = "airport_src"

// Split airports into dot + label layers
private const val AIRPORT_DOT_LAYER_ID = "airport_dot_layer"
private const val AIRPORT_LABEL_LAYER_ID = "airport_label_layer"

// Airport label behavior thresholds
private const val ZOOM_SHOW_CODES = 6
private const val ZOOM_ALLOW_NAMES = 8
private const val MAX_ONSCREEN_FOR_NAMES = 15

private const val DIRECT_TO_SOURCE_ID = "direct_to_src"
private const val DIRECT_TO_LAYER_ID = "direct_to_layer"
private const val ROUTE_FIX_LAYER_ID = "route_fix_layer"
private const val ROUTE_FIX_LABEL_LAYER_ID = "route_fix_label_layer"


@Composable
fun MapScreen(
    nav: NavData,
    modifier: Modifier = Modifier,
    isActive: Boolean,
    directTo: DirectToPlan,
    navSource: NavSource,
    onActivateGps: () -> Unit,
    onUseHdg: () -> Unit,
    onClearPlan: () -> Unit,
    onMapViewReady: (org.maplibre.android.maps.MapView) -> Unit,
    /** Space kept free at the bottom (Glass Deck command pill) for the MapLibre logo, credits and RECENTER. */
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
) {

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val repo = remember { AirportRepository.get(ctx) }

    // Dead reckoning (or the in-flight Wi-Fi portal) moves the aircraft while GPS is lost.
    val cabin by CabinSensors.state.collectAsState()
    val drOn = !nav.gpsValid && cabin.drLat != null && cabin.drLon != null
    val lat = if (drOn) cabin.drLat else nav.lat
    val lon = if (drOn) cabin.drLon else nav.lon
    // Aircraft symbol points along the displayed heading (compass or GPS track), converted to TRUE for the north-up map.
    val track = (nav.displayHeadingMagDeg?.let { magneticToTrue(it, nav.declinationDeg ?: 0.0) }
        ?: nav.trackDeg ?: 0.0).toFloat()
    val toWp = directTo.to
    val dtgNm: Double? = if (lat != null && lon != null && toWp != null) {
        // Along the active route (airways / as flown), like the status line; straight line otherwise.
        directTo.remainingNm(lat, lon) ?: distanceNm(lat, lon, toWp.lat, toWp.lon)
    } else null

    val smoothMap = nav.gpsValid && !drOn && nav.lat != null && nav.lon != null
    val gsKtForEta: Double? = nav.groundSpeedKt
    val etaText: String? = dtgNm?.let { formatEta(it, gsKtForEta) }


    // FOLLOW is ON at every app launch and kept for the session (pane swipes, rotation, unfold).
    var follow by MapSession.follow
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    // Airport refresh job (debounce/cancel)
    var airportsJob by remember { mutableStateOf<Job?>(null) }

    // The trail lives in TrailStore (fed by the app root), so it survives switching panes (Aditya, 15 Dec).
    val trailPts by TrailStore.points.collectAsState()
    val mapRef = remember { mutableStateOf<org.maplibre.android.maps.MapLibreMap?>(null) }

    // Selected airport overlay
    var zoomUi by remember { mutableStateOf<Double?>(null) }
    // Zoom the user asked for. The follow camera re-centres on every GPS fix, which used to cancel
    // a running zoom animation part-way (taps gave 0.1-0.2 levels). Every camera move now carries
    // this target, so an interrupted animation still ends at the requested zoom.
    var targetZoom by remember { mutableStateOf<Double?>(null) }
    var pinching by remember { mutableStateOf(false) }
    // Last touch on the map (uptime ms). A double tap or a pinch goes on zooming after the finger lifts: until it
    // settles, its zoom becomes the target and the follow camera waits. It used to pull a double-tap zoom back to
    // the old target within seconds (Fold test, build 366). MapLibre's own "moved by gesture" event can't be used:
    // it is not sent while the follow camera is moving.
    val lastTouch = remember { java.util.concurrent.atomic.AtomicLong(-USER_ZOOM_MS) }
    fun userZooming() = android.os.SystemClock.uptimeMillis() - lastTouch.get() < USER_ZOOM_MS
    // The world view is up because no position was known. The first position zooms in to the aircraft. A tall screen
    // shows the world above WORLD_ZOOM, so the camera's zoom can't tell (Fold test, build 364).
    var worldView by remember { mutableStateOf(nav.lat == null || nav.lon == null) }
    fun leaveWorldView(): Double {
        worldView = false
        return (targetZoom?.takeIf { it > 3.0 } ?: 6.5).also { targetZoom = it }
    }
    val navForStyle by androidx.compose.runtime.rememberUpdatedState(nav)



    Box(modifier = modifier) {

        // Use lifecycle-safe MapView (no manual onCreate/onStart/onResume here)
        val mapView = rememberMapViewWithLifecycle()
        mapViewRef = mapView

        // Notify parent that MapView is ready
        LaunchedEffect(mapView) {
            onMapViewReady(mapView)
        }

        // Cache the MapLibreMap once (so update() doesn't call getMapAsync repeatedly)
        var mapLibre by remember { mutableStateOf<MapLibreMap?>(null) }
        var didInit by remember { mutableStateOf(false) }
        var restyle by remember { mutableStateOf<(() -> Unit)?>(null) }

        // One-time init for MapLibre
        LaunchedEffect(Unit) {
            if (didInit) return@LaunchedEffect
            didInit = true

            // Only notes the time; the map still handles the touch.
            mapView.setOnTouchListener { _, _ -> lastTouch.set(android.os.SystemClock.uptimeMillis()); false }
            mapView.getMapAsync { map ->
                mapLibre = map
                mapRef.value = map


                // Zoom survives tab switches (the MapView is destroyed when its pane is hidden).
                val uiPrefs = ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE)
                uiPrefs.getFloat("map_zoom", -1f).takeIf { it > 0f }?.let { z ->
                    map.moveCamera(CameraUpdateFactory.zoomTo(z.toDouble())); targetZoom = z.toDouble()
                }
                // The world view before the first fix is not a zoom the user chose.
                map.addOnCameraIdleListener { if (!worldView) uiPrefs.edit().putFloat("map_zoom", map.cameraPosition.zoom.toFloat()).apply() }

                // A drag (pan) is the user taking the map away from the aircraft: FOLLOW off.
                // A pinch only changes zoom, so FOLLOW stays and the new zoom becomes the target.
                // Two fingers now both pan and pinch: only a real pan (~25 dp without a pinch) turns FOLLOW off.
                var panPx = 0f
                val panLimit = 25f * ctx.resources.displayMetrics.density
                map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                    override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) { panPx = 0f }
                    override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                        if (pinching) return
                        panPx += kotlin.math.abs(detector.lastDistanceX) + kotlin.math.abs(detector.lastDistanceY)
                        if (panPx > panLimit && follow) follow = false
                    }
                    override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) {}
                })
                map.addOnCameraMoveListener {
                    zoomUi = map.cameraPosition.zoom
                    if (!worldView && userZooming()) targetZoom = map.cameraPosition.zoom
                }
                map.addOnScaleListener(object : MapLibreMap.OnScaleListener {
                    override fun onScaleBegin(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) { pinching = true }
                    override fun onScale(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) {}
                    override fun onScaleEnd(detector: org.maplibre.android.gestures.StandardScaleGestureDetector) {
                        pinching = false
                        targetZoom = map.cameraPosition.zoom
                    }
                })

                map.uiSettings.apply {
                    isCompassEnabled = true
                    isRotateGesturesEnabled = true
                    isZoomGesturesEnabled = true
                    isScrollGesturesEnabled = true
                    // SPEC §5A.2: fling threshold 1000 dp/s, 150 ms fling base time (smooth, cinematic inertia).
                    flingThreshold = (1000 * ctx.resources.displayMetrics.density).toLong()
                    flingAnimationBaseTime = 150L
                    isFlingVelocityAnimationEnabled = true
                    // The logo and (i) sat under the Glass Deck pill (build 271), then on city labels at the bottom left
                    // (build 274). The (i) now sits top right under LAYERS; the logo and the data credits are
                    // listed in the LAYERS menu instead.
                    val d = ctx.resources.displayMetrics.density
                    isLogoEnabled = false
                    attributionGravity = android.view.Gravity.TOP or android.view.Gravity.END
                    setAttributionMargins(0, (64 * d).toInt(), (12 * d).toInt(), 0)
                }

                fun applyStyle() {
                    styleReady = false
                    map.setStyle(Style.Builder().fromJson(BasemapPacks.styleJson(ctx))) { style ->
                        setupStyle(
                            ctx = ctx,
                            scope = scope,
                            map = map,
                            style = style,
                            nav = navForStyle,
                            repo = repo,
                            airportsJobState = { airportsJob },
                            setAirportsJobState = { airportsJob = it },
                            setStyleReady = { styleReady = it }
                        )
                        worldView = navForStyle.lat == null || navForStyle.lon == null
                        // --- Direct-To line source + layer (magenta) ---
                        if (style.getSource(DIRECT_TO_SOURCE_ID) == null) {
                            style.addSource(GeoJsonSource(DIRECT_TO_SOURCE_ID, directToFeatureCollection(directTo)))
                        }
                        if (style.getLayer(DIRECT_TO_LAYER_ID) == null) {
                            val layer = LineLayer(DIRECT_TO_LAYER_ID, DIRECT_TO_SOURCE_ID).withProperties(
                                lineColor("#FF00FF"),
                                lineWidth(4f),
                                lineCap("round"),
                                lineJoin("round")
                            )
                            // Above the basemap's roads and land, below its place names (the line ran through
                            // "Chennai", Fold screenshot build 271).
                            style.addLayerBelow(layer, basemapLabelAnchor(style) ?: AIRCRAFT_LAYER_ID)

                        }
                        // FIR boundaries (bundled, offline): thin dashed lines with the FIR code.
                        if (style.getSource("fir_src") == null && FirStore.available(ctx)) {
                            style.addSource(GeoJsonSource("fir_src", java.net.URI("asset://${FirStore.ASSET}")))
                            style.addLayerBelow(LineLayer("fir_line", "fir_src").withProperties(
                                lineColor("#4FA3C7"), lineWidth(1.2f), lineOpacity(0.7f), lineDasharray(arrayOf(4f, 3f))
                            ), DIRECT_TO_LAYER_ID)
                            style.addLayerBelow(SymbolLayer("fir_label", "fir_src").withProperties(
                                textField(get("id")), textSize(10f), textColor("#4FA3C7"), textHaloColor("#0B0F14"), textHaloWidth(1.2f),
                                symbolPlacement("line"), textAllowOverlap(false)
                            ).also { it.minZoom = 4f }, DIRECT_TO_LAYER_ID)
                        }
                        // Airway fixes on the route: small magenta-ringed dots with their names.
                        if (style.getLayer(ROUTE_FIX_LAYER_ID) == null) {
                            val isFix = Expression.eq(Expression.get("kind"), Expression.literal("fix"))
                            style.addLayerBelow(CircleLayer(ROUTE_FIX_LAYER_ID, DIRECT_TO_SOURCE_ID).withProperties(
                                circleColor("#0B0F14"), circleRadius(3.5f), circleStrokeColor("#FF00FF"), circleStrokeWidth(2f)
                            ).withFilter(isFix), AIRCRAFT_LAYER_ID)
                            style.addLayerBelow(SymbolLayer(ROUTE_FIX_LABEL_LAYER_ID, DIRECT_TO_SOURCE_ID).withProperties(
                                textField(get("label")), textSize(11f), textAnchor("left"), textOffset(arrayOf(0.7f, 0f)),
                                textColor("#FF9CF0"), textHaloColor("#0B0F14"), textHaloWidth(1.6f), textAllowOverlap(false)
                            ).withFilter(isFix), AIRCRAFT_LAYER_ID)
                        }

                    }
                }

                applyStyle()
                restyle = { applyStyle() }
            }
        }

        // A pack installed while the map is open (bundled world map on first launch, a finished
        // download) is used straight away.
        val packsChanged by BasemapPacks.changed.collectAsState()
        LaunchedEffect(packsChanged) { if (packsChanged > 0) restyle?.invoke() }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { mapView },
            update = { mv ->
                // KEY FIX: SurfaceView must be hidden via View visibility (alpha doesn't work reliably)
                mv.visibility = if (isActive) View.VISIBLE else View.GONE
                if (!isActive) return@AndroidView

                val map = mapLibre ?: return@AndroidView
                if (!styleReady) return@AndroidView
                // Also without a position, or a stopped demo's trail would stay on the map.
                map.style?.getSourceAs<GeoJsonSource>(TRAIL_SRC_ID)?.setGeoJson(
                    Feature.fromGeometry(LineString.fromLngLats(trailPts.map { Point.fromLngLat(it.second, it.first) }))
                )
                if (lat == null || lon == null) {
                    // The position went away (a demo stopped): take the aircraft off, and zoom in again at the next one.
                    if (!worldView) {
                        worldView = true
                        map.style?.getSourceAs<GeoJsonSource>(AIRCRAFT_SRC_ID)?.setGeoJson(FeatureCollection.fromFeatures(emptyArray<Feature>()))
                    }
                    return@AndroidView
                }
                zoomUi = map.cameraPosition.zoom


                val p = Point.fromLngLat(lon, lat)

                val style = map.style ?: return@AndroidView

                // With a current GPS fix the frame loop below moves the aircraft and camera smoothly.
                if (smoothMap) return@AndroidView

                style.getSourceAs<GeoJsonSource>(AIRCRAFT_SRC_ID)?.setGeoJson(
                    Feature.fromGeometry(p).also { f ->
                        f.addNumberProperty("bearing", track.toDouble())
                    }
                )

                if (follow && !userZooming()) {
                    val tz = if (worldView) leaveWorldView() else targetZoom
                    map.easeCamera(
                        if (tz != null && !pinching) CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), tz)
                        else CameraUpdateFactory.newLatLng(LatLng(lat, lon)),
                        250
                    )
                }
            }
        )

        // Display-rate aircraft + follow camera between 1 Hz fixes (Aditya: not choppy). ~30 Hz, 15 Hz in
        // battery saver; runs only while the map is shown with a current fix.
        val navNow by androidx.compose.runtime.rememberUpdatedState(nav)
        val smoother = remember { NavSmoother() }
        LaunchedEffect(smoothMap, isActive, styleReady) {
            if (!smoothMap || !isActive || !styleReady) return@LaunchedEffect
            val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            var lastSlot = -1L
            while (true) {
                val frameNs = androidx.compose.runtime.withFrameNanos { it }
                // Same frame-clock slots as the other 30 Hz redraws (UiClock), so they share a vsync.
                val slot = UiClock.slot(frameNs, if (pm.isPowerSaveMode) 66L else 33L)
                if (slot == lastSlot) continue
                lastSlot = slot
                val now = android.os.SystemClock.elapsedRealtime()
                val map = mapLibre ?: continue
                val n = smoother.sample(navNow, now)
                val sLat = n.lat ?: continue
                val sLon = n.lon ?: continue
                val brg = n.displayHeadingMagDeg?.let { magneticToTrue(it, n.declinationDeg ?: 0.0) } ?: n.trackDeg ?: 0.0
                map.style?.getSourceAs<GeoJsonSource>(AIRCRAFT_SRC_ID)?.setGeoJson(
                    Feature.fromGeometry(Point.fromLngLat(sLon, sLat)).also { it.addNumberProperty("bearing", brg) }
                )
                if (follow && !pinching) {
                    // First fix after the world view: go to the aircraft at the user's zoom, not at world zoom.
                    if (worldView) map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(sLat, sLon), leaveWorldView()))
                    else map.moveCamera(CameraUpdateFactory.newLatLng(LatLng(sLat, sLon)))
                }
            }
        }

        // Day/night terminator: night side shaded, refreshed every minute.
        var nightTick by remember { mutableStateOf(0) }
        LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); nightTick++ } }
        val featOff by Features.off.collectAsState()
        var tawsOn by remember { mutableStateOf(ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).getBoolean("taws_map", true)) }
        val nightOn = com.adityaapte.virtualcockpit.AppFeature.NIGHT_MAP.name !in featOff
        val firOn = com.adityaapte.virtualcockpit.AppFeature.FIR.name !in featOff
        val procOn = com.adityaapte.virtualcockpit.AppFeature.PROCEDURES.name !in featOff
        LaunchedEffect(firOn, styleReady) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val vis = org.maplibre.android.style.layers.PropertyFactory.visibility(
                if (firOn) org.maplibre.android.style.layers.Property.VISIBLE else org.maplibre.android.style.layers.Property.NONE)
            listOf("fir_line", "fir_label").forEach { style.getLayer(it)?.setProperties(vis) }
        }
        LaunchedEffect(nightTick, styleReady, nightOn) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val ring = com.adityaapte.virtualcockpit.navmath.Fms.nightPolygon(System.currentTimeMillis()).map { Point.fromLngLat(it.first, it.second) }
            val fc = if (!nightOn) FeatureCollection.fromFeatures(emptyArray<Feature>())
                else FeatureCollection.fromFeatures(arrayOf(Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(ring)))))
            val src = style.getSourceAs<GeoJsonSource>("night_src")
            if (src != null) src.setGeoJson(fc) else {
                style.addSource(GeoJsonSource("night_src", fc))
                val below = listOf("fir_line", DIRECT_TO_LAYER_ID, AIRCRAFT_LAYER_ID).firstOrNull { style.getLayer(it) != null }
                val layer = org.maplibre.android.style.layers.FillLayer("night_fill", "night_src").withProperties(fillColor("#000814"), fillOpacity(0.35f))
                if (below != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
            }
        }

        // Procedures picked on FMS › PROC (one departure, one arrival): published ones (CIFP) in cyan
        // with altitude constraints, typical as-flown tracks dashed magenta with altitudes. Their points
        // are also in the route, so the magenta route line joins them.
        val depPick by ProcSelection.dep.collectAsState()
        val arrPick by ProcSelection.arr.collectAsState()
        val typOn = com.adityaapte.virtualcockpit.AppFeature.TYPICAL_TRACKS.name !in featOff
        LaunchedEffect(depPick, arrPick, styleReady, procOn, typOn, directTo.from?.ident, directTo.to?.ident) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val picks = listOfNotNull(depPick?.takeIf { it.airport == directTo.from?.ident }, arrPick?.takeIf { it.airport == directTo.to?.ident })
            for ((id, src, color, text) in listOf(
                arrayOf("proc", "CIFP", "#3FD6FF", "#9EE9FF"), arrayOf("typ", "TYP", "#FF5AD9", "#FFB3EE"))) {
                val feats = mutableListOf<Feature>()
                picks.filter { it.source == src && (if (src == "CIFP") procOn else typOn) }.forEach { p ->
                    val pts = p.pts.map { Point.fromLngLat(it.lon, it.lat) }
                    if (pts.size >= 2) feats += Feature.fromGeometry(LineString.fromLngLats(pts))
                    pts.forEachIndexed { i, pt ->
                        val label = if (src == "CIFP") p.pts[i].ident + (p.marks.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: "")
                                    else p.marks.getOrNull(i).orEmpty()
                        if (label.isNotBlank()) feats += Feature.fromGeometry(pt).apply { addStringProperty("label", label) }
                    }
                }
                val fc = FeatureCollection.fromFeatures(feats)
                val gs = style.getSourceAs<GeoJsonSource>("${id}_src")
                if (gs != null) { gs.setGeoJson(fc); continue }
                style.addSource(GeoJsonSource("${id}_src", fc))
                val line = LineLayer("${id}_line", "${id}_src").withProperties(lineColor(color), lineWidth(2.5f))
                if (src == "TYP") line.setProperties(org.maplibre.android.style.layers.PropertyFactory.lineDasharray(arrayOf(2f, 1.5f)))
                style.addLayerBelow(line, AIRCRAFT_LAYER_ID)
                val isPt = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
                if (src == "CIFP") style.addLayerBelow(CircleLayer("${id}_pt", "${id}_src").withProperties(circleColor(color), circleRadius(3f)).withFilter(isPt), AIRCRAFT_LAYER_ID)
                style.addLayerBelow(SymbolLayer("${id}_lbl", "${id}_src").withProperties(
                    textField(get("label")), textSize(10f), textAnchor("top-left"), textOffset(arrayOf(0.5f, 0.3f)),
                    textColor(text), textHaloColor("#0B0F14"), textHaloWidth(1.4f)
                ).withFilter(isPt), AIRCRAFT_LAYER_ID)
            }
        }

        // Airport ground layout from the OpenStreetMap data saved for TAXI (Flight Pack airports):
        // aprons, terminals, runways at their real width with designators, taxiways with names, gates.
        // Works at any zoom even when the basemap pack has no airport detail.
        var groundSig by remember { mutableStateOf("") }
        LaunchedEffect(styleReady, nightTick) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val files = java.io.File(ctx.filesDir, "ground").listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: emptyList()
            val sig = files.joinToString { "${it.name}:${it.lastModified()}" }
            if (sig == groundSig && style.getSource("ground_src") != null) return@LaunchedEffect
            groundSig = sig
            val fc = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val feats = ArrayList<Feature>()
                files.forEach { f ->
                    val g = GroundStore.load(ctx, f.nameWithoutExtension) ?: return@forEach
                    g.features.forEach { a ->
                        val pts = a.pts.map { Point.fromLngLat(it.second, it.first) }
                        val feat = when {
                            pts.size == 1 -> Feature.fromGeometry(pts[0])
                            a.closed && pts.size >= 4 -> Feature.fromGeometry(org.maplibre.geojson.Polygon.fromLngLats(listOf(pts)))
                            pts.size >= 2 -> Feature.fromGeometry(LineString.fromLngLats(pts))
                            else -> null
                        } ?: return@forEach
                        feat.addStringProperty("kind", a.kind)
                        (a.ref ?: a.name)?.let { feat.addStringProperty("ref", it) }
                        feat.addNumberProperty("w", a.widthM ?: when (a.kind) { "runway" -> 45.0; "taxiway" -> 18.0; else -> 10.0 })
                        feats += feat
                    }
                }
                FeatureCollection.fromFeatures(feats)
            }
            val src = style.getSourceAs<GeoJsonSource>("ground_src")
            if (src != null) { src.setGeoJson(fc); return@LaunchedEffect }
            style.addSource(GeoJsonSource("ground_src", fc))
            val below = AIRPORT_DOT_LAYER_ID
            val isPoly = Expression.eq(Expression.geometryType(), Expression.literal("Polygon"))
            val isLine = Expression.eq(Expression.geometryType(), Expression.literal("LineString"))
            val isPt = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
            fun kindIn(vararg k: String) = Expression.raw("""["in",["get","kind"],["literal",[${k.joinToString(",") { q -> "\"" + q + "\"" }}]]]""")
            // Metres to screen pixels (512 px tiles, about 20° latitude): px = w * 0.89 * 2^(zoom-16).
            val width = Expression.raw("""["interpolate",["exponential",2],["zoom"],10,["*",["get","w"],0.0139],20,["*",["get","w"],14.24]]""")
            // Pavement and buildings go under every label and under the route, trail and FIR lines (Aditya, 15 Dec:
            // the magenta line and the airport name were hidden under the diagram): below the basemap's first
            // label layer, or below the first of our overlay lines if one comes earlier.
            val overlayIds = setOf(DIRECT_TO_LAYER_ID, TRAIL_LAYER_ID, "fir_line", "fir_label", ROUTE_FIX_LAYER_ID)
            // With several basemap packs (world + a detailed region) each pack has its own fills, lines and labels:
            // go above the LAST basemap fill/line, so no pack's landuse paints over the diagram.
            val all = style.layers
            val ours = { id: String -> id in overlayIds || id.startsWith("ground_") || id.startsWith("airport_") || id.startsWith("aircraft") }
            val firstOurs = all.indexOfFirst { ours(it.id) }.let { if (it < 0) all.size else it }
            val lastGeo = (0 until firstOurs).lastOrNull { all[it] !is SymbolLayer } ?: -1
            val geoBelow = all.getOrNull(lastGeo + 1)?.id ?: below
            style.addLayerBelow(FillLayer("ground_apron", "ground_src").withProperties(fillColor("#3a414c"), fillOpacity(0.95f))
                .withFilter(Expression.all(isPoly, kindIn("apron", "runway", "taxiway", "helipad"))).also { it.minZoom = 11f }, geoBelow)
            style.addLayerBelow(FillLayer("ground_bldg", "ground_src").withProperties(fillColor("#2d4a6e"), fillOpacity(0.95f))
                .withFilter(Expression.all(isPoly, kindIn("terminal", "hangar"))).also { it.minZoom = 12f }, geoBelow)
            style.addLayerBelow(LineLayer("ground_twy", "ground_src").withProperties(lineColor("#646d7b"), lineWidth(width), lineCap("round"), lineJoin("round"))
                .withFilter(Expression.all(isLine, kindIn("taxiway", "taxilane"))).also { it.minZoom = 11f }, geoBelow)
            style.addLayerBelow(LineLayer("ground_rwy", "ground_src").withProperties(lineColor("#a3acb9"), lineWidth(width))
                .withFilter(Expression.all(isLine, kindIn("runway"))).also { it.minZoom = 8f }, geoBelow)
            style.addLayerBelow(LineLayer("ground_rwy_cl", "ground_src").withProperties(lineColor("#ffffff"), lineWidth(1f), lineDasharray(arrayOf(6f, 6f)))
                .withFilter(Expression.all(isLine, kindIn("runway"))).also { it.minZoom = 14f }, geoBelow)
            style.addLayerBelow(SymbolLayer("ground_rwy_lbl", "ground_src").withProperties(
                textField(get("ref")), textSize(13f), textColor("#ffffff"), textHaloColor("#05070a"), textHaloWidth(1.6f),
                symbolPlacement("line-center"), textRotationAlignment("viewport")
            ).withFilter(Expression.all(isLine, kindIn("runway"), Expression.has("ref"))).also { it.minZoom = 12f }, below)
            style.addLayerBelow(SymbolLayer("ground_twy_lbl", "ground_src").withProperties(
                textField(get("ref")), textSize(11f), textColor("#ffd34d"), textHaloColor("#05070a"), textHaloWidth(1.4f),
                symbolPlacement("line"), textMaxAngle(30f)
            ).withFilter(Expression.all(isLine, kindIn("taxiway"), Expression.has("ref"))).also { it.minZoom = 14.5f }, below)
            style.addLayerBelow(SymbolLayer("ground_gate_lbl", "ground_src").withProperties(
                textField(get("ref")), textSize(10f), textColor("#9fd8ff"), textHaloColor("#05070a"), textHaloWidth(1.2f)
            ).withFilter(Expression.all(isPt, kindIn("gate", "parking_position"), Expression.has("ref"))).also { it.minZoom = 16f }, below)
            style.addLayerBelow(SymbolLayer("ground_term_lbl", "ground_src").withProperties(
                textField(get("ref")), textSize(11f), textColor("#cfe3ff"), textHaloColor("#05070a"), textHaloWidth(1.4f)
            ).withFilter(Expression.all(isPoly, kindIn("terminal"), Expression.has("ref"))).also { it.minZoom = 14f }, below)
            if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG) {
                val ids = style.layers.map { it.id }
                android.util.Log.i("VCSmoke", "map layers: geoBelow=$geoBelow apron=${ids.indexOf("ground_apron")} rwy=${ids.indexOf("ground_rwy")} " +
                    "route=${ids.indexOf(DIRECT_TO_LAYER_ID)} trail=${ids.indexOf(TRAIL_LAYER_ID)} aptLabel=${ids.indexOf(AIRPORT_LABEL_LAYER_ID)} " +
                    "rwyLbl=${ids.indexOf("ground_rwy_lbl")} firstSymbol=${style.layers.indexOfFirst { it is SymbolLayer }} total=${ids.size}")
            }
        }

        // North Atlantic Tracks (FAA message saved by the Flight Pack): thin lines with the track letter.
        val natOn = com.adityaapte.virtualcockpit.AppFeature.NAT_TRACKS.name !in featOff
        LaunchedEffect(styleReady, natOn, nightTick / 30) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val nat = if (natOn) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { NatStore.load(ctx) } else null
            val feats = mutableListOf<Feature>()
            val natTag = if (nat != null && natStatus(nat.validFromUtcMs, nat.validToUtcMs) != "VALID NOW") " (not valid now)" else ""
            nat?.tracks?.forEach { t ->
                val pts = t.coords.map { Point.fromLngLat(it.lon!!, it.lat!!) }
                if (pts.size >= 2) {
                    feats += Feature.fromGeometry(LineString.fromLngLats(pts))
                    feats += Feature.fromGeometry(pts.first()).apply { addStringProperty("label", "NAT ${t.letter}$natTag") }
                    feats += Feature.fromGeometry(pts.last()).apply { addStringProperty("label", "NAT ${t.letter}$natTag") }
                }
            }
            val fc = FeatureCollection.fromFeatures(feats)
            val src = style.getSourceAs<GeoJsonSource>("nat_src")
            if (src != null) src.setGeoJson(fc) else {
                style.addSource(GeoJsonSource("nat_src", fc))
                style.addLayerBelow(LineLayer("nat_line", "nat_src").withProperties(lineColor("#7FD7FF"), lineWidth(1.4f), lineOpacity(0.8f)), AIRCRAFT_LAYER_ID)
                val isPt = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
                style.addLayerBelow(SymbolLayer("nat_lbl", "nat_src").withProperties(
                    textField(get("label")), textSize(10f), textColor("#7FD7FF"), textHaloColor("#0B0F14"), textHaloWidth(1.4f)
                ).withFilter(isPt), AIRCRAFT_LAYER_ID)
            }
        }

        // TAWS-style relative terrain colours from the Flight Pack's terrain samples (works offline).
        val tawsFeature = com.adityaapte.virtualcockpit.AppFeature.TAWS_MAP.name !in featOff
        val tawsPts = remember(directTo.to?.ident, directTo.from?.ident, nightTick / 5) { TerrainAwareness.points(ctx, nav) }
        val altBucket = nav.indicatedAltitudeFt?.let { (it / 100).toInt() }
        val airborne = TerrainAwareness.airborne(nav)
        LaunchedEffect(tawsPts, altBucket, airborne, tawsOn, tawsFeature, styleReady) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val alt = nav.indicatedAltitudeFt
            val feats = if (!tawsOn || !tawsFeature || !airborne || alt == null) emptyList() else tawsPts.mapNotNull { (la, lo, ft) ->
                when (TerrainAwareness.level(ft, alt)) {
                    TerrainAwareness.RED -> "#E0201B"
                    TerrainAwareness.AMBER -> "#E6B800"
                    else -> null
                }?.let { c -> Feature.fromGeometry(Point.fromLngLat(lo, la)).apply { addStringProperty("c", c) } }
            }
            val fc = FeatureCollection.fromFeatures(feats)
            val src = style.getSourceAs<GeoJsonSource>("taws_src")
            if (src != null) { src.setGeoJson(fc); return@LaunchedEffect }
            style.addSource(GeoJsonSource("taws_src", fc))
            // A sample stands for about 2 x 4 NM: circles of ~2 NM radius, scaled with zoom (metres -> pixels at ~25 deg lat).
            val radius = Expression.raw("[\"interpolate\",[\"exponential\",2],[\"zoom\"],4,0.42,14,427]")
            val ids = style.layers.map { it.id }
            val below = listOf(AIRPORT_DOT_LAYER_ID, DIRECT_TO_LAYER_ID, AIRCRAFT_LAYER_ID).filter { it in ids }.minByOrNull { ids.indexOf(it) }
            val layer = CircleLayer("taws_layer", "taws_src").withProperties(
                circleColor(get("c")), circleRadius(radius), circleOpacity(0.38f), circleBlur(0.6f))
            if (below != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
        }

        LaunchedEffect(directTo, styleReady) {
            val map = mapRef.value ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val style = map.style ?: return@LaunchedEffect

            val src = style.getSourceAs<GeoJsonSource>(DIRECT_TO_SOURCE_ID) ?: return@LaunchedEffect
            src.setGeoJson(directToFeatureCollection(directTo))
        }



        // Overlay controls + airport details overlay
        if (isActive) {
            Box(Modifier.fillMaxSize()) {

                // Map options in one ⋯ menu (top right), so chips never sit on airport labels.
                var menuOpen by remember { mutableStateOf(false) }
                // Tap anywhere on the map to close the open drawer (only present while it is open,
                // so pan/pinch/rotate are untouched the rest of the time).
                if (menuOpen) Box(
                    Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { menuOpen = false } }
                )
                Column(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalAlignment = Alignment.End) {
                    // Glass pill: layers glyph + label, 48 dp tall.
                    Row(
                        Modifier.height(AvTouch).clip(RoundedCornerShape(AvRadius.pill))
                            .background(if (menuOpen) AvViz.glassSheet else AvViz.glass80)
                            .border(1.dp, if (menuOpen) Av.cyan.copy(alpha = 0.6f) else AvViz.hairline15, RoundedCornerShape(AvRadius.pill))
                            .semantics { contentDescription = "Map options" }
                            .clickable { menuOpen = !menuOpen }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.material3.Icon(
                            androidx.compose.ui.res.painterResource(R.drawable.ic_avionics_layers), contentDescription = null,
                            tint = if (menuOpen) Av.cyan else Av.text, modifier = Modifier.size(20.dp)
                        )
                        Text("LAYERS", color = if (menuOpen) Av.cyan else Av.text, style = AvType.labelSmall)
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = menuOpen,
                        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(160)) +
                            androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(200), expandFrom = Alignment.Top),
                        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) +
                            androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(160), shrinkTowards = Alignment.Top)
                    ) {
                    Column(
                        Modifier.padding(top = 8.dp).width(232.dp)
                            .background(AvViz.glassSheet, RoundedCornerShape(AvRadius.lg))
                            .border(1.dp, AvViz.hairline10, RoundedCornerShape(AvRadius.lg))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("MAP OPTIONS", color = Av.dim, style = AvType.labelSmall, modifier = Modifier.padding(start = 10.dp, top = 2.dp, bottom = 2.dp))
                        MenuRow("Follow aircraft", if (follow) "ON" else "OFF", follow) { follow = !follow }
                        if (tawsFeature && tawsPts.isNotEmpty()) {
                            MenuRow("Terrain colours", if (tawsOn) "ON" else "OFF", tawsOn) {
                                tawsOn = !tawsOn
                                ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean("taws_map", tawsOn).apply()
                            }
                            if (tawsOn && !TerrainAwareness.airborne(nav)) Text(
                                "Shown once airborne (above 50 kt)", color = Av.dim, fontSize = AvType.md,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
                        }
                        Text("Map: MapLibre · © OpenStreetMap contributors · Protomaps basemap", color = Av.dim,
                            fontSize = AvType.sm, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
                        // An action, not an on/off option: it was drawn with a switch (Aditya, 22 Dec). The trail can't be
                        // brought back, so it asks first.
                        if (trailPts.isNotEmpty()) {
                            var confirmClear by remember { mutableStateOf(false) }
                            if (!confirmClear) AvButton("CLEAR TRAIL", modifier = Modifier.fillMaxWidth()) { confirmClear = true }
                            else {
                                Text("Clear the trail? It can't be restored.", color = Av.amber, fontSize = AvType.base,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AvButton("CLEAR", modifier = Modifier.weight(1f), color = Av.red) { TrailStore.clear(ctx); menuOpen = false }
                                    AvButton("KEEP", modifier = Modifier.weight(1f)) { confirmClear = false }
                                }
                            }
                        }
                    }
                    }
                }

                // No offline basemap pack: say so instead of showing a blank map.
                val hasPack = remember(styleReady) { BasemapPacks.installed(ctx).isNotEmpty() }
                if (!hasPack) {
                    Text(
                        "No map pack installed: only airports and your route are drawn. Install one in Settings › Offline maps.",
                        color = Av.amber, fontSize = AvType.base,
                        modifier = Modifier.align(Alignment.TopCenter).padding(start = 16.dp, end = 16.dp, top = 56.dp)
                            .background(AvViz.glass90).padding(10.dp)
                    )
                }

                // Zoom is pinch-only (Aditya, 10 Dec): a small readout fades in while it changes.
                val zoomAlpha = remember { androidx.compose.animation.core.Animatable(0f) }
                val zoomTenth = zoomUi?.let { (it * 10).roundToInt() }
                var firstZoom by remember { mutableStateOf<Int?>(null) }
                LaunchedEffect(zoomTenth) {
                    if (zoomTenth == null) return@LaunchedEffect
                    if (firstZoom == null) { firstZoom = zoomTenth; return@LaunchedEffect }
                    zoomAlpha.animateTo(1f, androidx.compose.animation.core.tween(120))
                    kotlinx.coroutines.delay(1200)
                    zoomAlpha.animateTo(0f, androidx.compose.animation.core.tween(500))
                }
                if (zoomAlpha.value > 0.01f) Text(
                    "Z ${zoomTenth?.let { "%.1f".format(it / 10.0) } ?: "--"}", color = Av.green, fontSize = AvType.base, fontFamily = Av.mono,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp)
                        .graphicsLayer { alpha = zoomAlpha.value }
                        .background(AvViz.glass80, RoundedCornerShape(AvRadius.pill))
                        .border(1.dp, AvViz.hairline15, RoundedCornerShape(AvRadius.pill))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
                // RECENTER only when the map is not following the aircraft.
                androidx.compose.animation.AnimatedVisibility(
                    visible = !follow && !menuOpen,   // it covered KEEP in the open menu (cover landscape, build 372)
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 40.dp + bottomInset),
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.85f),
                    exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.85f)
                ) {
                    ControlChip(label = "RECENTER", modifier = Modifier) {
                        val mv = mapViewRef ?: return@ControlChip
                        if (lat == null || lon == null) return@ControlChip
                        follow = true
                        mv.getMapAsync { map ->
                            map.animateCamera(CameraUpdateFactory.newLatLng(LatLng(lat, lon)))
                        }
                    }
                }

                // DTG / ETA (only when a plan destination exists + we have GPS position)
                if (dtgNm != null && etaText != null) {
                    Text(
                        "DTG ${dtgNm.roundToInt()} NM · ETE $etaText", color = Av.magenta, fontSize = AvType.base, fontFamily = Av.mono,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                            .background(AvViz.glass80, RoundedCornerShape(AvRadius.pill))
                            .border(1.dp, Av.magenta.copy(alpha = 0.35f), RoundedCornerShape(AvRadius.pill))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }

            }
        }
    }

}

private fun setupStyle(
    ctx: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    map: MapLibreMap,
    style: Style,
    nav: NavData,
    repo: AirportRepository,
    airportsJobState: () -> Job?,
    setAirportsJobState: (Job?) -> Unit,
    setStyleReady: (Boolean) -> Unit
) {
    // ---- Icons ----
    style.addImage(AIRCRAFT_ICON_ID, MapIcons.makeAircraftBitmap())

    // ---- Sources ----
    style.addSource(
        GeoJsonSource(
            // Empty until a position is known: it was drawn at 0 N 0 E, off West Africa (Fold test, build 364).
            AIRCRAFT_SRC_ID,
            FeatureCollection.fromFeatures(emptyArray())
        )
    )
    style.addSource(
        GeoJsonSource(
            TRAIL_SRC_ID,
            Feature.fromGeometry(LineString.fromLngLats(emptyList()))
        )
    )
    style.addSource(
        GeoJsonSource(
            AIRPORT_SRC_ID,
            FeatureCollection.fromFeatures(emptyArray())
        )
    )

    // ---- Layers ----
    LineLayer(TRAIL_LAYER_ID, TRAIL_SRC_ID).withProperties(
        lineColor("#00E676"),
        lineWidth(3f),
        lineOpacity(0.85f)
    ).let { trail -> basemapLabelAnchor(style)?.let { style.addLayerBelow(trail, it) } ?: style.addLayer(trail) }

    style.addLayer(
        SymbolLayer(AIRCRAFT_LAYER_ID, AIRCRAFT_SRC_ID).withProperties(
            iconImage(AIRCRAFT_ICON_ID),
            iconAllowOverlap(true),
            iconIgnorePlacement(true),
            iconSize(1.0f),
            iconRotate(get("bearing")),
            iconRotationAlignment("map")
        )
    )

    style.addLayer(
        CircleLayer(AIRPORT_DOT_LAYER_ID, AIRPORT_SRC_ID).withProperties(
            circleColor("#00E676"),
            // Fades out when zoomed in on the airport, so its runways and aprons show.
            circleOpacity(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12, 0.95), Expression.stop(14.5, 0.15))),
            circleStrokeColor("#0B0F14"),
            circleStrokeWidth(1.5f),
            circleRadius(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(3, 2.0),
                    Expression.stop(7, 3.0),
                    Expression.stop(10, 4.0),
                    Expression.stop(13, 6.0),
                    Expression.stop(16, 8.0)
                )
            )
        )
    )

    style.addLayer(
        SymbolLayer(AIRPORT_LABEL_LAYER_ID, AIRPORT_SRC_ID).withProperties(
            textField(Expression.step(Expression.zoom(), get("label"), Expression.stop(ZOOM_ALLOW_NAMES, get("full")))),
            textSize(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(9, 11),
                    Expression.stop(12, 13),
                    Expression.stop(15, 15)
                )
            ),
            textAnchor("top"),
            textOffset(arrayOf(0f, 1.0f)),
            textAllowOverlap(false),
            textIgnorePlacement(false),
            textColor("#E8EDF2"),
            textHaloColor("#0B0F14"),
            textHaloWidth(1.8f)
        ).also { layer ->
            layer.minZoom = ZOOM_SHOW_CODES.toFloat()
        }
    )

    setStyleReady(true)

    // ---- Seed airport DB once (async) ----
    scope.launch(Dispatchers.IO) {
        runCatching { repo.ensureSeededFromAssets() }
    }

    // ---- Set initial view ----
    val known = nav.lat != null && nav.lon != null
    val startLat = nav.lat ?: 20.0
    val startLon = nav.lon ?: 0.0
    // No position yet: the whole world. Else the last zoom the user had (kept across tab switches and restarts), or 6.5.
    val savedZoom = ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).getFloat("map_zoom", -1f)
    map.moveCamera(
        CameraUpdateFactory.newLatLngZoom(LatLng(startLat, startLon), if (!known) WORLD_ZOOM else if (savedZoom > 0f) savedZoom.toDouble() else 6.5)
    )

    // ---- Airports refresh on camera idle ----
    // FOLLOW eases the camera on every position update, so camera-idle fires all the time. Requests
    // go into a StateFlow (newest wins, identical ones dropped) and ONE collector runs them in turn:
    // a running query is never cancelled, and a failed one cannot stop later refreshes.
    data class AirportReq(val s: Double, val w: Double, val n: Double, val e: Double, val zoom: Double)
    val airportReq = kotlinx.coroutines.flow.MutableStateFlow<AirportReq?>(null)
    fun refreshAirports(m: MapLibreMap) {
        val b = m.projection.visibleRegion.latLngBounds
        val zoom = m.cameraPosition.zoom
        // Round to ~1/8 of the view so small FOLLOW moves don't re-query; pad by that much.
        val q = maxOf(b.northEast.latitude - b.southWest.latitude, 0.01) / 8.0
        fun dn(v: Double) = Math.floor(v / q) * q
        fun up(v: Double) = Math.ceil(v / q) * q
        airportReq.value = AirportReq(dn(b.southWest.latitude), dn(b.southWest.longitude), up(b.northEast.latitude), up(b.northEast.longitude),
            Math.round(zoom * 10) / 10.0)
    }
    airportsJobState()?.cancel()
    setAirportsJobState(scope.launch {
        airportReq.collect { r ->
            if (r == null) return@collect
            val s = map.style ?: return@collect
            val zoom = r.zoom
            try {
                val rows = repo.queryVisible(south = r.s, west = r.w, north = r.n, east = r.e, zoom = zoom)

                // Names from z8 always; overlapping labels are dropped by the map's own collision check.
                val allowNames = true

                val features = rows.map { a ->
                    val iata = a.iata?.trim().orEmpty()
                    val icao = a.icao?.trim().orEmpty()

                    val code = when {
                        iata.isNotBlank() && icao.isNotBlank() -> "$iata / $icao"
                        iata.isNotBlank() -> iata
                        icao.isNotBlank() -> icao
                        else -> ""
                    }

                    // Both texts go on the feature; the layer picks by the zoom shown NOW, so a
                    // refresh done at another zoom can no longer leave the labels blank.
                    val short = code.ifBlank { a.name }
                    val full = if (allowNames && code.isNotBlank()) "$code - ${a.name}" else if (allowNames) a.name else short

                    Feature.fromGeometry(Point.fromLngLat(a.lon, a.lat)).also { f ->
                        f.addStringProperty("label", short)
                        f.addStringProperty("full", full)
                        f.addStringProperty("name", a.name)
                        if (iata.isNotBlank()) f.addStringProperty("iata", iata)
                        if (icao.isNotBlank()) f.addStringProperty("icao", icao)
                        a.type?.let { f.addStringProperty("type", it) }
                    }
                }

                withContext(Dispatchers.Main) {
                    s.getSourceAs<GeoJsonSource>(AIRPORT_SRC_ID)
                        ?.setGeoJson(FeatureCollection.fromFeatures(features))
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { android.util.Log.w("MapScreen", "airport refresh failed", e) }
        }
    })

    refreshAirports(map)
    map.addOnCameraIdleListener { refreshAirports(map) }
    // Tapping an airport dot does nothing: origin and destination are set on PLAN only (Aditya, 9 Dec).
}

@Composable
private fun MenuRow(label: String, value: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = AvTouch).clip(RoundedCornerShape(AvRadius.md)).clickable(onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Av.text, fontSize = AvType.lg, modifier = Modifier.weight(1f))
        // Pill switch: track + knob, green when on. The text value stays for accessibility.
        val knobX by androidx.compose.animation.core.animateDpAsState(if (on) 18.dp else 2.dp, androidx.compose.animation.core.tween(160), label = "knob")
        Box(
            Modifier.width(40.dp).height(24.dp)
                .background(if (on) Av.green.copy(alpha = 0.35f) else AvViz.hairline15, RoundedCornerShape(AvRadius.pill))
                .border(1.dp, if (on) Av.green else AvViz.hairline15, RoundedCornerShape(AvRadius.pill))
                .semantics { contentDescription = "$label $value" }
        ) {
            Box(Modifier.padding(start = knobX, top = 2.dp).size(20.dp).background(if (on) Av.green else Av.dim, CircleShape))
        }
    }
}

@Composable
private fun ControlChip(label: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier = modifier
            .height(AvTouch)
            .clip(RoundedCornerShape(AvRadius.pill))
            .background(AvViz.glass80)
            .border(1.dp, Av.green.copy(alpha = 0.6f), RoundedCornerShape(AvRadius.pill))
            .clickable { onClick() }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("⌖", color = Av.green, fontSize = AvType.xxl)
        Text(label, color = Av.green, style = AvType.labelSmall)
    }
}

/** Map state that lives as long as the app process: a new launch starts with FOLLOW on. */
object MapSession {
    val follow = mutableStateOf(true)
}

/**
 * Route legs drawn as great circles (what aircraft fly), every ~40 NM, with longitudes unwrapped
 * across the antimeridian so the line does not jump round the world (MapLibre accepts |lon| > 180).
 */
private fun greatCirclePath(pts: List<Pair<Double, Double>>): List<Point> {
    val out = ArrayList<Point>()
    var prevLon: Double? = null
    fun add(lat: Double, lon0: Double) {
        var lon = lon0
        prevLon?.let { p -> while (lon - p > 180) lon -= 360; while (lon - p < -180) lon += 360 }
        prevLon = lon
        out += Point.fromLngLat(lon, lat)
    }
    if (pts.isEmpty()) return out
    add(pts[0].first, pts[0].second)
    for (i in 1 until pts.size) {
        val (la1, lo1) = pts[i - 1]; val (la2, lo2) = pts[i]
        val d = distanceNm(la1, lo1, la2, lo2)
        val n = (d / 40.0).toInt().coerceIn(1, 400)
        for (k in 1..n) {
            val (la, lo) = if (k == n) la2 to lo2 else com.adityaapte.virtualcockpit.navmath.intermediatePoint(la1, lo1, la2, lo2, k.toDouble() / n)
            add(la, lo)
        }
    }
    return out
}

private fun directToFeatureCollection(directTo: DirectToPlan): FeatureCollection {
    val pts = directTo.points
    if (directTo.from == null || directTo.to == null) return FeatureCollection.fromFeatures(emptyArray())
    val feats = mutableListOf(Feature.fromGeometry(LineString.fromLngLats(greatCirclePath(pts.map { it.lat to it.lon }))))
    // As-flown paths use synthetic points (WP01..): draw the line only.
    directTo.via.filterNot { it.name == "DCT" && Regex("WP\\d\\d").matches(it.ident) }.forEach { w ->
        feats += Feature.fromGeometry(Point.fromLngLat(w.lon, w.lat)).apply {
            addStringProperty("kind", "fix"); addStringProperty("label", w.ident)
        }
    }
    return FeatureCollection.fromFeatures(feats)
}



