package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.*
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.formatEta
import com.adityaapte.virtualcockpit.navmath.magneticToTrue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

// Prefer offline style JSON in assets
private const val STYLE_URL_DARK_ASSET = "asset://styles/offlinedarkstyle.json"
//
//// Online fallback dark style
//private const val STYLE_URL_DARK_ONLINE = "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json"
//
//// Last-resort fallback (simple demo style)
//private const val STYLE_URL_LIGHT_FALLBACK = "https://demotiles.maplibre.org/style.json"

private const val AIRCRAFT_ICON_ID = "aircraft_icon"
private const val AIRCRAFT_SRC_ID = "aircraft_src"
private const val AIRCRAFT_LAYER_ID = "aircraft_layer"

private const val TRAIL_SRC_ID = "trail_src"
private const val TRAIL_LAYER_ID = "trail_layer"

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
    onSetFrom: (Waypoint) -> Unit,
    onSetTo: (Waypoint) -> Unit,
    onActivateGps: () -> Unit,
    onUseHdg: () -> Unit,
    onClearPlan: () -> Unit,
    onMapViewReady: (org.maplibre.android.maps.MapView) -> Unit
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

    val gsKtForEta: Double? = nav.groundSpeedKt
    val etaText: String? = dtgNm?.let { formatEta(it, gsKtForEta) }


    var follow by remember { mutableStateOf(true) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    // Track style used (important for Offline download definition)
    var styleUriUsed by remember { mutableStateOf(STYLE_URL_DARK_ASSET) }

    // Airport refresh job (debounce/cancel)
    var airportsJob by remember { mutableStateOf<Job?>(null) }

    val trail = remember { mutableStateListOf<Point>() }
    val mapRef = remember { mutableStateOf<org.maplibre.android.maps.MapLibreMap?>(null) }

    // Selected airport overlay
    var selectedAirport by remember { mutableStateOf<AirportPopupData?>(null) }
    var selectedAirportExtras by remember { mutableStateOf<AirportExtras?>(null) }
    var selectedAirportExtrasError by remember { mutableStateOf<String?>(null) }
    var selectedAirportLoading by remember { mutableStateOf(false) }
    var zoomUi by remember { mutableStateOf<Double?>(null) }
    // Zoom the user asked for. The follow camera re-centres on every GPS fix, which used to cancel
    // a running zoom animation part-way (taps gave 0.1-0.2 levels). Every camera move now carries
    // this target, so an interrupted animation still ends at the requested zoom.
    var targetZoom by remember { mutableStateOf<Double?>(null) }
    var pinching by remember { mutableStateOf(false) }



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

            mapView.getMapAsync { map ->
                mapLibre = map
                mapRef.value = map


                // Zoom survives tab switches (the MapView is destroyed when its pane is hidden).
                val uiPrefs = ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE)
                uiPrefs.getFloat("map_zoom", -1f).takeIf { it > 0f }?.let { z ->
                    map.moveCamera(CameraUpdateFactory.zoomTo(z.toDouble())); targetZoom = z.toDouble()
                }
                map.addOnCameraIdleListener { uiPrefs.edit().putFloat("map_zoom", map.cameraPosition.zoom.toFloat()).apply() }

                // A drag (pan) is the user taking the map away from the aircraft: FOLLOW off.
                // A pinch only changes zoom, so FOLLOW stays and the new zoom becomes the target.
                map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
                    override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) { if (!pinching) follow = false }
                    override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) {}
                    override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) {}
                })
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
                }

                fun applyStyle(uri: String) {
                    styleReady = false
                    styleUriUsed = uri
                    // Offline Protomaps basemap when a pack is installed; otherwise the CARTO style
                    // (which works offline only where its tiles were cached).
                    val pmStyle = if (uri == STYLE_URL_DARK_ASSET) runCatching { BasemapPacks.styleJson(ctx) }.getOrNull() else null
                    val builder = if (pmStyle != null) Style.Builder().fromJson(pmStyle) else Style.Builder().fromUri(uri)
                    map.setStyle(builder) { style ->
                        setupStyle(
                            ctx = ctx,
                            scope = scope,
                            map = map,
                            style = style,
                            nav = nav,
                            repo = repo,
                            airportsJobState = { airportsJob },
                            setAirportsJobState = { airportsJob = it },
                            setStyleReady = { styleReady = it },
                            onAirportSelected = { popup, icaoProp ->
                                selectedAirport = popup
                                selectedAirportExtras = null
                                selectedAirportExtrasError = null
                                selectedAirportLoading = true

                                scope.launch {
                                    try {
                                        selectedAirportExtras = AirportAssetsDetails.load(ctx, icaoProp)
                                    } catch (e: Exception) {
                                        selectedAirportExtrasError =
                                            e.message ?: "Failed to load airport details"
                                    } finally {
                                        selectedAirportLoading = false
                                    }
                                }
                            }
                        )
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
                            // Put above base map; if you have an airports layer id, place it below/above as needed
                            style.addLayerBelow(layer, AIRCRAFT_LAYER_ID)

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

                // Style fallback chain (asset -> online -> light fallback)
                var styleLoadToken = 0
                fun tryStyleChain() {
                    styleLoadToken++
                    val token = styleLoadToken

                    // 1) asset style
                    applyStyle(STYLE_URL_DARK_ASSET)

                    scope.launch {
                        kotlinx.coroutines.delay(1200)
                        if (token != styleLoadToken) return@launch
//                        if (!styleReady) {
//                            // 2) online dark
//                            applyStyle(STYLE_URL_DARK_ONLINE)
//
//                            kotlinx.coroutines.delay(1500)
//                            if (token != styleLoadToken) return@launch
//                            if (!styleReady) {
//                                // 3) last resort
//                                applyStyle(STYLE_URL_LIGHT_FALLBACK)
//                            }
//                        }
                    }
                }

                tryStyleChain()
                restyle = { tryStyleChain() }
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
                if (!styleReady || lat == null || lon == null) return@AndroidView
                zoomUi = map.cameraPosition.zoom


                val p = Point.fromLngLat(lon, lat)
                if (trail.isEmpty() || distanceOk(trail.last(), p)) {
                    trail.add(p)
                    while (trail.size > 800) trail.removeAt(0)
                }

                val style = map.style ?: return@AndroidView

                style.getSourceAs<GeoJsonSource>(AIRCRAFT_SRC_ID)?.setGeoJson(
                    Feature.fromGeometry(p).also { f ->
                        f.addNumberProperty("bearing", track.toDouble())
                    }
                )

                style.getSourceAs<GeoJsonSource>(TRAIL_SRC_ID)?.setGeoJson(
                    Feature.fromGeometry(LineString.fromLngLats(trail))
                )

                if (follow) {
                    val tz = targetZoom
                    map.easeCamera(
                        if (tz != null && !pinching) CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), tz)
                        else CameraUpdateFactory.newLatLng(LatLng(lat, lon)),
                        250
                    )
                }
            }
        )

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

        // FAA procedure picked on FMS › PROC: cyan line through its fixes, labels with altitude constraints.
        val proc by CifpStore.selected.collectAsState()
        LaunchedEffect(proc, styleReady, procOn) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val feats = mutableListOf<Feature>()
            proc?.takeIf { procOn }?.let { (p, fixes) ->
                val pts = p.legs.mapNotNull { l -> l.fix?.let { fixes[it] }?.let { f -> Triple(f, l, Point.fromLngLat(f.lon, f.lat)) } }
                if (pts.size >= 2) feats += Feature.fromGeometry(LineString.fromLngLats(pts.map { it.third }))
                pts.forEach { (f, l, pt) ->
                    feats += Feature.fromGeometry(pt).apply {
                        addStringProperty("label", f.ident + (com.adityaapte.virtualcockpit.navmath.Arinc424.altText(l)?.let { "\n$it" } ?: ""))
                    }
                }
            }
            val fc = FeatureCollection.fromFeatures(feats)
            val src = style.getSourceAs<GeoJsonSource>("proc_src")
            if (src != null) src.setGeoJson(fc) else {
                style.addSource(GeoJsonSource("proc_src", fc))
                style.addLayerBelow(LineLayer("proc_line", "proc_src").withProperties(lineColor("#3FD6FF"), lineWidth(2.5f)), AIRCRAFT_LAYER_ID)
                val isPt = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
                style.addLayerBelow(CircleLayer("proc_pt", "proc_src").withProperties(circleColor("#3FD6FF"), circleRadius(3f)).withFilter(isPt), AIRCRAFT_LAYER_ID)
                style.addLayerBelow(SymbolLayer("proc_lbl", "proc_src").withProperties(
                    textField(get("label")), textSize(10f), textAnchor("top-left"), textOffset(arrayOf(0.5f, 0.3f)),
                    textColor("#9EE9FF"), textHaloColor("#0B0F14"), textHaloWidth(1.4f)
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
            style.addLayerBelow(FillLayer("ground_apron", "ground_src").withProperties(fillColor("#3a414c"), fillOpacity(0.95f))
                .withFilter(Expression.all(isPoly, kindIn("apron", "runway", "taxiway", "helipad"))).also { it.minZoom = 11f }, below)
            style.addLayerBelow(FillLayer("ground_bldg", "ground_src").withProperties(fillColor("#2d4a6e"), fillOpacity(0.95f))
                .withFilter(Expression.all(isPoly, kindIn("terminal", "hangar"))).also { it.minZoom = 12f }, below)
            style.addLayerBelow(LineLayer("ground_twy", "ground_src").withProperties(lineColor("#646d7b"), lineWidth(width), lineCap("round"), lineJoin("round"))
                .withFilter(Expression.all(isLine, kindIn("taxiway", "taxilane"))).also { it.minZoom = 11f }, below)
            style.addLayerBelow(LineLayer("ground_rwy", "ground_src").withProperties(lineColor("#a3acb9"), lineWidth(width))
                .withFilter(Expression.all(isLine, kindIn("runway"))).also { it.minZoom = 8f }, below)
            style.addLayerBelow(LineLayer("ground_rwy_cl", "ground_src").withProperties(lineColor("#ffffff"), lineWidth(1f), lineDasharray(arrayOf(6f, 6f)))
                .withFilter(Expression.all(isLine, kindIn("runway"))).also { it.minZoom = 14f }, below)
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

        // Typical as-flown track (adsb.lol) picked on FMS › PROC: dashed magenta line, altitude labels every few points.
        val typ by AdsbStore.selected.collectAsState()
        val typOn = com.adityaapte.virtualcockpit.AppFeature.TYPICAL_TRACKS.name !in featOff
        LaunchedEffect(typ, styleReady, typOn) {
            val style = mapRef.value?.style ?: return@LaunchedEffect
            if (!styleReady) return@LaunchedEffect
            val feats = mutableListOf<Feature>()
            typ?.takeIf { typOn }?.let { t ->
                feats += Feature.fromGeometry(LineString.fromLngLats(t.pts.map { Point.fromLngLat(it.second, it.first) }))
                t.pts.forEachIndexed { i, p ->
                    if (i % 6 == 5) feats += Feature.fromGeometry(Point.fromLngLat(p.second, p.first)).apply {
                        addStringProperty("label", if (p.third >= 10000) "FL%03d".format(p.third / 100) else "${(p.third / 100) * 100}")
                    }
                }
            }
            val fc = FeatureCollection.fromFeatures(feats)
            val src = style.getSourceAs<GeoJsonSource>("typ_src")
            if (src != null) src.setGeoJson(fc) else {
                style.addSource(GeoJsonSource("typ_src", fc))
                style.addLayerBelow(LineLayer("typ_line", "typ_src").withProperties(lineColor("#FF5AD9"), lineWidth(2.5f),
                    org.maplibre.android.style.layers.PropertyFactory.lineDasharray(arrayOf(2f, 1.5f))), AIRCRAFT_LAYER_ID)
                val isPt = Expression.eq(Expression.geometryType(), Expression.literal("Point"))
                style.addLayerBelow(SymbolLayer("typ_lbl", "typ_src").withProperties(
                    textField(get("label")), textSize(10f), textAnchor("top-left"), textOffset(arrayOf(0.5f, 0.3f)),
                    textColor("#FFB3EE"), textHaloColor("#0B0F14"), textHaloWidth(1.4f)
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

                // Terrain colours toggle (only with terrain data and the feature on).
                if (tawsFeature && tawsPts.isNotEmpty()) ControlChip(
                    label = if (tawsOn) "TERRAIN: ON" else "TERRAIN: OFF",
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 84.dp)
                ) {
                    tawsOn = !tawsOn
                    ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean("taws_map", tawsOn).apply()
                }
                if (tawsOn && tawsFeature && tawsPts.isNotEmpty() && !TerrainAwareness.airborne(nav)) Text(
                    "Terrain colours show once airborne (above 50 kt)", color = Av.dim, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 128.dp).background(Color(0xCC0B0F14)).padding(4.dp))

                // Follow toggle
                // Raised above the MapLibre logo/attribution row, which must stay visible.
                ControlChip(
                    label = if (follow) "FOLLOW: ON" else "FOLLOW: OFF",
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 34.dp)
                ) { follow = !follow }

                // No offline basemap pack: say so instead of showing a blank map.
                // A basemap pack, or the flight pack's cached route corridor, both work offline.
                val hasPack = remember(styleReady) {
                    BasemapPacks.installed(ctx).isNotEmpty() || OfflineDownloadManager(ctx).routeDownloadLabel() != null
                }
                if (!hasPack) {
                    Text(
                        "No offline map pack installed. Without internet the map stays blank. Install one in Settings › Offline maps.",
                        color = Av.amber, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(start = 16.dp, end = 16.dp, top = 56.dp)
                            .background(Color(0xE60B0F14)).padding(10.dp)
                    )
                }

                // Right-hand controls in ONE column (zoom row above RECENTER), so they cannot
                // overlap each other however short the pane is (cover screen in landscape).
                Column(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ControlChip(label = " − ", modifier = Modifier) {
                            mapViewRef?.getMapAsync { map ->
                                val z = ((targetZoom ?: map.cameraPosition.zoom) - 1.0).coerceIn(map.minZoomLevel, map.maxZoomLevel)
                                targetZoom = z
                                ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).edit().putFloat("map_zoom", z.toFloat()).apply()
                                map.animateCamera(CameraUpdateFactory.zoomTo(z), 300)
                            }
                        }
                        Text(
                            text = "Z ${(targetZoom ?: zoomUi)?.let { String.format("%.1f", it) } ?: "--"}",
                            color = Color(0xFF00E676),
                            modifier = Modifier
                                .background(Color(0xCC0B0F14))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                        ControlChip(label = " + ", modifier = Modifier) {
                            mapViewRef?.getMapAsync { map ->
                                val z = ((targetZoom ?: map.cameraPosition.zoom) + 1.0).coerceIn(map.minZoomLevel, map.maxZoomLevel)
                                targetZoom = z
                                ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).edit().putFloat("map_zoom", z.toFloat()).apply()
                                map.animateCamera(CameraUpdateFactory.zoomTo(z), 300)
                            }
                        }
                    }
                    ControlChip(label = "RECENTER", modifier = Modifier) {
                        val mv = mapViewRef ?: return@ControlChip
                        if (lat == null || lon == null) return@ControlChip
                        follow = true
                        targetZoom = 10.5
                        mv.getMapAsync { map ->
                            map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), 10.5))
                        }
                    }
                }

                // DTG / ETA (only when a plan destination exists + we have GPS position)
                if (dtgNm != null && etaText != null) {
                    ControlChip(
                        label = "DTG ${"%.1f".format(dtgNm)}NM  ETA $etaText",
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                    ) { /* no-op */ }
                }

                // Airport details full-page overlay
                if (selectedAirport != null) {
                    val a = selectedAirport!!
                    val extras = selectedAirportExtras
                    val err = selectedAirportExtrasError
                    val loading = selectedAirportLoading

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC000000))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF0B0F14))
                                .padding(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = buildString {
                                        if (a.code.isNotBlank()) append(a.code).append("  ")
                                        append(a.name.ifBlank { "Airport" })
                                    },
                                    color = Color(0xFFE8EDF2),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.width(12.dp))

                                Text(
                                    text = "CLOSE",
                                    color = Color(0xFF00E676),
                                    modifier = Modifier
                                        .clickable {
                                            selectedAirport = null
                                            selectedAirportExtras = null
                                            selectedAirportExtrasError = null
                                            selectedAirportLoading = false
                                        }
                                        .padding(8.dp)
                                )
                            }

                            Spacer(Modifier.height(12.dp))
                            if (a.type.isNotBlank()) Text(
                                "Type: ${a.type}",
                                color = Color(0xFFB8C2CC)
                            )
                            Text(
                                "Lat/Lon: ${"%.5f".format(a.lat)}, ${"%.5f".format(a.lon)}",
                                color = Color(0xFFB8C2CC)
                            )
                            Spacer(Modifier.height(12.dp))

                            // ---- Direct-To planner ----
                            val wp = Waypoint(
                                ident = a.code.ifBlank { a.name.take(6).uppercase() },
                                name = a.name.ifBlank { "Airport" },
                                lat = a.lat,
                                lon = a.lon
                            )

                            val fromTxt = directTo.from?.ident ?: "—"
                            val toTxt = directTo.to?.ident ?: "—"
                            val modeTxt = if (navSource == NavSource.GPS && directTo.isActive) "GPS NAV" else "HDG"

                            Text("PLAN: $fromTxt → $toTxt   ($modeTxt)", color = Color(0xFFE8EDF2))
                            Spacer(Modifier.height(8.dp))

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ControlChip(label = "SET FROM", modifier = Modifier) { onSetFrom(wp) }
                                ControlChip(label = "SET TO", modifier = Modifier) { onSetTo(wp) }
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (directTo.to != null) {
                                    ControlChip(
                                        label = if (navSource == NavSource.GPS && directTo.isActive) "GPS: ON" else "ACTIVATE GPS",
                                        modifier = Modifier
                                    ) { onActivateGps() }
                                }
                                ControlChip(label = "USE HDG", modifier = Modifier) { onUseHdg() }
                                if (directTo.from != null || directTo.to != null) {
                                    ControlChip(label = "CLEAR", modifier = Modifier) { onClearPlan() }
                                }
                            }
                            Spacer(Modifier.height(12.dp))


                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (loading) {
                                    Text(
                                        "Loading runways, frequencies, navaids…",
                                        color = Color(0xFFE8EDF2)
                                    )
                                } else if (err != null) {
                                    Text("Error: $err", color = Color(0xFFFF6B6B))
                                } else {
                                    Text(
                                        "Runways (${extras?.runways?.size ?: 0})",
                                        color = Color(0xFFE8EDF2)
                                    )
                                    val runways = extras?.runways.orEmpty()
                                    if (runways.isEmpty()) {
                                        Text("• None found", color = Color(0xFFB8C2CC))
                                    } else {
                                        runways.take(20).forEach { r ->
                                            Text(
                                                "• ${r.summary()}",
                                                color = Color(0xFFB8C2CC)
                                            )
                                        }
                                        if (runways.size > 20) Text(
                                            "• …and ${runways.size - 20} more",
                                            color = Color(0xFFB8C2CC)
                                        )
                                    }

                                    Text(
                                        "Frequencies (${extras?.freqs?.size ?: 0})",
                                        color = Color(0xFFE8EDF2)
                                    )
                                    val freqs = extras?.freqs.orEmpty()
                                    if (freqs.isEmpty()) {
                                        Text("• None found", color = Color(0xFFB8C2CC))
                                    } else {
                                        freqs.take(30).forEach { f ->
                                            Text(
                                                "• ${f.summary()}",
                                                color = Color(0xFFB8C2CC)
                                            )
                                        }
                                        if (freqs.size > 30) Text(
                                            "• …and ${freqs.size - 30} more",
                                            color = Color(0xFFB8C2CC)
                                        )
                                    }

                                    Text(
                                        "Navaids (${extras?.navaids?.size ?: 0})",
                                        color = Color(0xFFE8EDF2)
                                    )
                                    val navaids = extras?.navaids.orEmpty()
                                    if (navaids.isEmpty()) {
                                        Text("• None found", color = Color(0xFFB8C2CC))
                                    } else {
                                        navaids.take(30).forEach { n ->
                                            Text(
                                                "• ${n.summary()}",
                                                color = Color(0xFFB8C2CC)
                                            )
                                        }
                                        if (navaids.size > 30) Text(
                                            "• …and ${navaids.size - 30} more",
                                            color = Color(0xFFB8C2CC)
                                        )
                                    }
                                }
                            }
                        }
                    }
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
    setStyleReady: (Boolean) -> Unit,
    onAirportSelected: (AirportPopupData, String) -> Unit
) {
    // ---- Icons ----
    style.addImage(AIRCRAFT_ICON_ID, MapIcons.makeAircraftBitmap())

    // ---- Sources ----
    style.addSource(
        GeoJsonSource(
            AIRCRAFT_SRC_ID,
            Feature.fromGeometry(Point.fromLngLat(0.0, 0.0))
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
    style.addLayer(
        LineLayer(TRAIL_LAYER_ID, TRAIL_SRC_ID).withProperties(
            lineColor("#00E676"),
            lineWidth(3f),
            lineOpacity(0.85f)
        )
    )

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
            textField(get("label")),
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
    val startLat = nav.lat ?: 20.5937
    val startLon = nav.lon ?: 78.9629
    // Last zoom the user had (kept across tab switches and restarts), else 6.5.
    val savedZoom = ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE).getFloat("map_zoom", -1f)
    map.moveCamera(
        CameraUpdateFactory.newLatLngZoom(LatLng(startLat, startLon), if (savedZoom > 0f) savedZoom.toDouble() else 6.5)
    )

    // ---- Airports refresh on camera idle ----
    // FOLLOW eases the camera on every position update, so camera-idle fires all the time. Each
    // refresh used to cancel the previous one, and a zoomed-out query never finished. Now a refresh
    // that is running is never cancelled: a newer request waits and runs once it ends, and a view
    // that barely moved (same size bucket, < 1/8 of the span) is not queried again.
    var lastKey: String? = null
    var pending = false
    fun refreshAirports(m: MapLibreMap) {
        val s = m.style ?: return
        val b = m.projection.visibleRegion.latLngBounds
        val zoom = m.cameraPosition.zoom

        val sw = b.southWest
        val ne = b.northEast
        val span = maxOf(ne.latitude - sw.latitude, 0.01) / 8.0
        val key = "${zoom.toInt()}:${(sw.latitude / span).toInt()}:${(sw.longitude / span).toInt()}:${(ne.latitude / span).toInt()}:${(ne.longitude / span).toInt()}"
        if (key == lastKey) return
        if (airportsJobState()?.isActive == true) { pending = true; return }
        lastKey = key

        setAirportsJobState(
            scope.launch {
                val rows = repo.queryVisible(
                    south = sw.latitude,
                    west = sw.longitude,
                    north = ne.latitude,
                    east = ne.longitude,
                    zoom = zoom
                )

                val allowNames =
                    (zoom >= ZOOM_ALLOW_NAMES) && (rows.size < MAX_ONSCREEN_FOR_NAMES)

                val features = rows.map { a ->
                    val iata = a.iata?.trim().orEmpty()
                    val icao = a.icao?.trim().orEmpty()

                    val code = when {
                        iata.isNotBlank() && icao.isNotBlank() -> "$iata / $icao"
                        iata.isNotBlank() -> iata
                        icao.isNotBlank() -> icao
                        else -> ""
                    }

                    val label = when {
                        zoom < ZOOM_SHOW_CODES -> ""
                        allowNames && code.isNotBlank() -> "$code - ${a.name}"
                        allowNames -> a.name
                        code.isNotBlank() -> code
                        else -> a.name
                    }

                    Feature.fromGeometry(Point.fromLngLat(a.lon, a.lat)).also { f ->
                        f.addStringProperty("label", label)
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
            }.also { job ->
                job.invokeOnCompletion { cause ->
                    if (cause != null) lastKey = null
                    scope.launch(Dispatchers.Main) {
                        if (pending) { pending = false; refreshAirports(m) }
                    }
                }
            }
        )
    }

    refreshAirports(map)
    map.addOnCameraIdleListener { refreshAirports(map) }

    // ---- Tap airport -> open full-page overlay ----
    map.addOnMapClickListener { latLng ->
        val screenPt = map.projection.toScreenLocation(latLng)
        val hits = map.queryRenderedFeatures(screenPt, AIRPORT_DOT_LAYER_ID)
            .ifEmpty { map.queryRenderedFeatures(screenPt, AIRPORT_LABEL_LAYER_ID) }

        val f = hits.firstOrNull()
        if (f != null) {
            val name = runCatching { f.getStringProperty("name") }.getOrNull().orEmpty()
            val iata = runCatching { f.getStringProperty("iata") }.getOrNull().orEmpty()
            val icaoProp = runCatching { f.getStringProperty("icao") }.getOrNull().orEmpty()
            val type = runCatching { f.getStringProperty("type") }.getOrNull().orEmpty()

            val code = when {
                iata.isNotBlank() -> iata
                icaoProp.isNotBlank() -> icaoProp
                else -> ""
            }

            onAirportSelected(
                AirportPopupData(
                    code = code,
                    name = name,
                    type = type,
                    lat = latLng.latitude,
                    lon = latLng.longitude
                ),
                icaoProp
            )
            true
        } else {
            false
        }
    }
}

private data class AirportPopupData(
    val code: String,
    val name: String,
    val type: String,
    val lat: Double,
    val lon: Double
)

@Composable
private fun ControlChip(label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .background(Color(0xCC0B0F14))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(label, color = Color(0xFF00E676))
    }
}

private fun distanceOk(a: Point, b: Point): Boolean {
    val dx = (a.longitude() - b.longitude())
    val dy = (a.latitude() - b.latitude())
    return (dx * dx + dy * dy) > 1e-10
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



