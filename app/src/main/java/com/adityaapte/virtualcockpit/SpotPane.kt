package com.adityaapte.virtualcockpit

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.Fms
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Spot plane view pane ("3D"): the aircraft seen from outside over real terrain, fed by whatever drives
 * the instruments (phone GPS + GPS attitude, DEMO, or LIVE TRACK). Two fingers orbit and zoom; one
 * finger still swipes panes. Hidden when the phone has no OpenGL ES 3 (capability detection).
 */
@Composable
fun SpotPane(
    nav: NavData,
    modifier: Modifier = Modifier,
    // GLASS DECK (additive): an outside camera switcher drives the camera; its own chrome can be hidden
    // (the attribution line always stays).
    camOverride: SpotView.Cam? = null,
    showChrome: Boolean = true,
) {
    val ctx = LocalContext.current
    if (!SpotView.supported(ctx)) {
        Box(modifier.fillMaxSize().background(Av.bg), contentAlignment = Alignment.Center) {
            Text("3D view needs OpenGL ES 3, which this phone doesn't offer.", color = Av.dim, fontSize = AvType.lg)
        }
        return
    }
    val renderer = remember { SpotRenderer(ctx.applicationContext) }
    // Camera and lighting are kept across pane switches and restarts.
    val uiPrefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    var cam by remember {
        mutableStateOf(runCatching { SpotView.Cam.valueOf(uiPrefs.getString("spot_cam", "CHASE")!!) }.getOrDefault(SpotView.Cam.CHASE))
    }
    LaunchedEffect(cam) { renderer.cam = cam }
    LaunchedEffect(camOverride) {
        val c = camOverride ?: return@LaunchedEffect
        if (c != cam) { cam = c; renderer.cam = c; renderer.resetView(); uiPrefs.edit().putString("spot_cam", c.name).apply() }
    }
    // Shared with the Scenery settings (SpotLight), so a change there shows at once.
    val light by SpotLight.state(ctx).collectAsState()
    LaunchedEffect(light) { renderer.light = light }
    var status by remember { mutableStateOf("") }
    var imagery by remember { mutableStateOf(false) }
    var airports3d by remember { mutableStateOf(false) }
    var papiDiag by remember { mutableStateOf<String?>(null) }
    val navNow by rememberUpdatedState(nav)
    var glView by remember { mutableStateOf<GLSurfaceView?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(lifecycle, glView) {
        val v = glView
        val obs = LifecycleEventObserver { _, e ->
            when (e) { Lifecycle.Event.ON_PAUSE -> v?.onPause(); Lifecycle.Event.ON_RESUME -> v?.onResume(); else -> Unit }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    DisposableEffect(Unit) { onDispose { glView?.onPause(); renderer.release() } }

    // 30 fps: pose from the instruments, then one frame (render on demand keeps the battery cost down).
    // DIAG / DUMP exist only when Settings › DEVELOPER › 3D diagnostics is ON (off by default).
    val diagAllowed = remember { spotDiagnosticsOn(ctx) }
    var diagOn by remember { mutableStateOf(false) }
    var diagShown by remember { mutableStateOf("") }
    var groundDrawn by remember { mutableStateOf(false) }
    val acTypeState by AircraftType.code.collectAsState()
    val acType by androidx.compose.runtime.rememberUpdatedState(acTypeState ?: AircraftType.get(ctx))
    var dumpMsg by remember { mutableStateOf<String?>(null) }
    // 1 Hz GPS moved the 3D aircraft and scenery in steps (Aditya, 15 Dec): dead-reckoned between fixes.
    val smoother = remember { NavSmoother() }
    // Clouds from the nearest route airport's saved METAR (within 150 NM, under 6 h old); fair weather otherwise.
    LaunchedEffect(renderer) {
        while (true) {
            val n = navNow
            renderer.clouds.layers = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val la = n.lat; val lo = n.lon
                if (la == null || lo == null) CloudWx.FAIR else listOfNotNull(n.directTo.from, n.directTo.to).filter { it.ident != "POS" }
                    .sortedBy { com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, it.lat, it.lon) }
                    .firstNotNullOfOrNull { w ->
                        if (com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, w.lat, w.lon) > 150) return@firstNotNullOfOrNull null
                        val wx = WeatherStore.airport(ctx, w.ident) ?: return@firstNotNullOfOrNull null
                        if (System.currentTimeMillis() - wx.fetchedMs > 6 * 3_600_000L) return@firstNotNullOfOrNull null
                        wx.metar?.let { CloudWx.parse(it) }
                    } ?: CloudWx.FAIR
            }
            kotlinx.coroutines.delay(60_000)
        }
    }
    var labelFrame by remember { mutableStateOf<List<SpotLabel>>(emptyList()) }
    LaunchedEffect(renderer) {
        var tick = 0
        while (true) {
            val n = navNow.let { if (it.gpsValid) smoother.sample(it) else it }
            renderer.pose = poseOf(n, acType)
            renderer.labels.let { if (it !== labelFrame) labelFrame = it }
            if (renderer.diagOn) renderer.diagData = dataDiag(n)
            glView?.requestRender()
            if (++tick % 15 == 0) {
                status = renderer.status; imagery = renderer.imagery; airports3d = renderer.airports3d; papiDiag = if (diagAllowed && navNow.isDemo) renderer.papiDiag else null; groundDrawn = renderer.groundDrawn
                if (diagAllowed && diagOn) { diagShown = renderer.diag + "\n" + renderer.diagData; android.util.Log.i("SpotDiag", renderer.diagData.replace("\n", " | ")) }
            }
            // 30 fps while the camera is being moved, 20 fps otherwise (the smoother interpolates between fixes):
            // a third less GPU when it shares the screen with CHARTS or the map (Fold, build 240: CHARTS janky).
            delay(if (android.os.SystemClock.uptimeMillis() - renderer.lastGestureMs < 8000) 33 else 50)
        }
    }

    // City names (worldwide GeoNames list, offline) and the window planetarium, both refreshed off the frame loop.
    val textPx = with(androidx.compose.ui.platform.LocalDensity.current) { 13.sp.toPx() }
    LaunchedEffect(textPx) { renderer.labelTextPx = textPx }
    val cityOn = featureOn(AppFeature.CITY_LABELS)
    val terrain3d = featureOn(AppFeature.TERRAIN_3D)
    LaunchedEffect(renderer, cityOn) {
        if (!cityOn) { renderer.cityMarks = emptyList(); return@LaunchedEffect }
        val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { CityIndex.get(ctx) }
        var lastLat = 999.0; var lastLon = 999.0; var lastAlt = -1e9
        while (true) {
            val n = navNow
            val lat = n.lat; val lon = n.lon
            if (lat != null && lon != null) {
                val altM = n.indicatedAltitudeFt?.let { it / M_TO_FT } ?: n.mslAltitudeM ?: 0.0
                val moved = kotlin.math.abs(lat - lastLat) > 0.03 || kotlin.math.abs(lon - lastLon) > 0.03 || kotlin.math.abs(altM - lastAlt) > 300
                if (moved) {
                    renderer.cityMarks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        SpotLabels.cityCandidates(all, lat, lon, altM)
                    }
                    lastLat = lat; lastLon = lon; lastAlt = altM
                }
            }
            delay(1000)
        }
    }
    val skyOn = featureOn(AppFeature.SKY)
    val satOn = featureOn(AppFeature.SAT_PASSES)
    LaunchedEffect(renderer, skyOn, satOn) {
        if (!skyOn) { renderer.skyMarks = emptyList(); return@LaunchedEffect }
        while (true) {
            val n = navNow
            val lat = n.lat; val lon = n.lon
            if (lat != null && lon != null) {
                val hM = n.indicatedAltitudeFt?.let { it / M_TO_FT } ?: n.mslAltitudeM ?: 0.0
                renderer.skyMarks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    runCatching {
                        val sc = SkyStore.scene(ctx, System.currentTimeMillis(), lat, lon, hM, null, null, withSats = satOn, withPasses = false)
                        sc.bodies.map { SkyMark.of(it) } + sc.satNow.filter { it.sunlit }.map { SkyMark.ofSat(it) }
                    }.getOrDefault(emptyList())
                }
            }
            delay(5000)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black)) {
        // A quad or tabletop pane: 132 dp up put the credit over the HUD speed box (Fold test build 271).
        val smallPane = !showChrome && maxHeight < 480.dp
        AndroidView(
            factory = { c ->
                GLSurfaceView(c).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(MsaaConfigChooser())
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                }.also { glView = it }
            },
            modifier = Modifier.fillMaxSize()
        )
        // Names over the 3D view (cities, bright sky objects); reads the state in the draw phase only.
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            with(SpotLabels) { drawSpotLabels(labelFrame, textPx) }
        }
        // Gesture layer (one finger sideways = change pane, handled by SwipePanes): two-finger drag orbits,
        // pinch zooms, a one-finger vertical drag (left to this pane) tilts the camera.
        // Release carries on with exponential friction (SpotInertia); any new touch stops it at once.
        // Double tap recentres the camera. Frames are paced by withFrameNanos (display rate).
        val inertiaScope = rememberCoroutineScope()
        var inertia by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        val view = androidx.compose.ui.platform.LocalView.current
        Box(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    inertia?.cancel(); renderer.resetView(); glView?.requestRender()
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    inertia?.cancel()
                    val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    var acc = androidx.compose.ui.geometry.Offset.Zero
                    var lnZVel = 0.0
                    var lastMs = 0L
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.changes.none { it.pressed }) break
                        val pan = ev.calculatePan(); val zoom = ev.calculateZoom()
                        val t = ev.changes.first().uptimeMillis
                        if (pan != androidx.compose.ui.geometry.Offset.Zero || zoom != 1f) {
                            renderer.orbitBy(-pan.x * SpotInertia.YAW_PER_PX, pan.y * SpotInertia.PITCH_PER_PX)
                            if (zoom != 1f) renderer.zoomBy(zoom.toDouble())
                            acc += pan
                            tracker.addPosition(t, acc)
                            val dt = ((t - lastMs).coerceAtLeast(1L)) / 1000.0
                            if (lastMs != 0L) lnZVel = 0.6 * lnZVel + 0.4 * (kotlin.math.ln(zoom.toDouble()) / dt)
                            lastMs = t
                        }
                    }
                    val v = tracker.calculateVelocity()
                    var yaw = -v.x * SpotInertia.YAW_PER_PX
                    var pitch = v.y * SpotInertia.PITCH_PER_PX
                    var lz = lnZVel.coerceIn(-6.0, 6.0)
                    inertia = inertiaScope.launch {
                        var last = androidx.compose.runtime.withFrameNanos { it }
                        while (!(SpotInertia.orbitStopped(yaw, pitch) && kotlin.math.abs(lz) < SpotInertia.STOP_LNZ_S)) {
                            val now = androidx.compose.runtime.withFrameNanos { it }
                            val dt = (now - last) / 1e9; last = now
                            renderer.orbitBy(yaw * dt, pitch * dt)
                            if (kotlin.math.abs(lz) >= SpotInertia.STOP_LNZ_S) renderer.zoomBy(kotlin.math.exp(lz * dt))
                            yaw = SpotInertia.decay(yaw, dt, SpotInertia.ORBIT_TAU_S)
                            pitch = SpotInertia.decay(pitch, dt, SpotInertia.ORBIT_TAU_S)
                            lz = SpotInertia.decay(lz, dt, SpotInertia.ZOOM_TAU_S)
                        }
                        SpotInertia.snapToOne(renderer.zoomLevel)?.let {
                            renderer.zoomBy(it); view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
            })
        // ---------------- glass-cockpit HUD ----------------
        if (showChrome) Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Camera: one segmented glass control, 48 dp segments.
                Row(
                    Modifier.clip(RoundedCornerShape(AvRadius.pill)).background(AvViz.glass80)
                        .border(1.dp, AvViz.hairline15, RoundedCornerShape(AvRadius.pill)).padding(3.dp)
                ) {
                    SpotView.Cam.entries.forEach { c ->
                        val on = cam == c
                        Box(
                            Modifier.heightIn(min = AvTouch - 6.dp).widthIn(min = 60.dp)
                                .clip(RoundedCornerShape(AvRadius.pill))
                                .background(if (on) Av.cyan else Color.Transparent)
                                .semantics { selected = on; contentDescription = "${c.label} camera" }
                                .clickable {
                                    cam = c; renderer.cam = c; renderer.resetView()
                                    uiPrefs.edit().putString("spot_cam", c.name).apply()
                                }
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center
                        ) { Text(c.label, color = if (on) Av.onAccent else Av.text, style = AvType.labelSmall) }
                    }
                }
                // Lighting: one pill cycles AUTO (real sun) -> DAY -> NIGHT.
                val lightLabel = when (light) { SpotView.Light.AUTO -> "☀ AUTO"; SpotView.Light.DAY -> "☀ DAY"; SpotView.Light.NIGHT -> "☾ NIGHT" }
                Box(
                    Modifier.height(AvTouch).clip(RoundedCornerShape(AvRadius.pill))
                        .background(if (light != SpotView.Light.AUTO) Av.amber.copy(alpha = 0.22f) else AvViz.glass80)
                        .border(1.dp, if (light != SpotView.Light.AUTO) Av.amber else AvViz.hairline15, RoundedCornerShape(AvRadius.pill))
                        .semantics { contentDescription = "Lighting $lightLabel" }
                        .clickable {
                            SpotLight.set(ctx, SpotView.Light.entries[(light.ordinal + 1) % SpotView.Light.entries.size])
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) { Text(lightLabel, color = if (light != SpotView.Light.AUTO) Av.amber else Av.text, style = AvType.labelSmall) }
                // Diagnostics only with Settings › DEVELOPER › 3D diagnostics ON.
                if (diagAllowed) {
                    AvChip("DIAG", selected = diagOn) { diagOn = !diagOn; renderer.diagOn = diagOn }
                    if (diagOn) AvChip("DUMP", selected = false) {
                        val dir = java.io.File(ctx.getExternalFilesDir(null), "diag").apply { mkdirs() }
                        val name = "spot-" + java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(java.util.Date())
                        renderer.diagData = dataDiag(navNow)
                        renderer.dumpTo = java.io.File(dir, name).path
                        dumpMsg = "Saved diag/$name.png + .txt"
                    }
                }
            }
            val src = when {
                nav.isDemo -> "DEMO"
                nav.gpsValid -> "GPS"
                else -> "NO POS"
            }
            val showAlt = nav.indicatedAltitudeFt
            val onGnd = groundDrawn
            val showGs = nav.groundSpeedKt
            val altText = if (onGnd) "GND" else showAlt?.let { if (it >= 10_000) "FL%03d".format((it / 100).roundToInt()) else "%,d".format(it.roundToInt()) } ?: "---"
            // Telemetry strip: label over a tabular-numeral value, hairline separators.
            Row(
                Modifier.clip(RoundedCornerShape(AvRadius.md)).background(AvViz.glass80)
                    .border(1.dp, AvViz.hairline15, RoundedCornerShape(AvRadius.md))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HudCell("SRC", src, if (nav.gpsValid) Av.green else if (nav.isDemo) Av.amber else Av.red)
                HudCell("TYPE", AircraftType.label(ctx), Av.text)
                HudCell(if (onGnd || (showAlt ?: 0.0) >= 10_000) "LEVEL" else "ALT FT", altText, Av.text)
                HudCell("GS KT", showGs?.roundToInt()?.toString() ?: "---", Av.text)
            }
            var showHelp by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) { delay(6000); showHelp = false }
            androidx.compose.animation.AnimatedVisibility(showHelp, exit = androidx.compose.animation.fadeOut()) {
                Text("Drag: orbit and tilt · pinch: zoom · double tap: recentre",
                    color = Av.dim, style = AvType.caption,
                    modifier = Modifier.clip(RoundedCornerShape(AvRadius.sm)).background(AvViz.glass70).padding(horizontal = 10.dp, vertical = 4.dp))
            }
            if (diagAllowed && diagOn) Text(diagShown + (dumpMsg?.let { "\n$it" } ?: ""), color = Av.green, style = AvType.telemetrySmall.copy(fontSize = AvType.sm),
                modifier = Modifier.clip(RoundedCornerShape(AvRadius.sm)).background(AvViz.glass90).padding(6.dp))
            papiDiag?.let { Text(it, color = Av.green, style = AvType.caption,
                modifier = Modifier.clip(RoundedCornerShape(AvRadius.sm)).background(AvViz.glass80).padding(horizontal = 8.dp, vertical = 3.dp)) }
            if (status.isNotEmpty()) Text(status, color = Av.amber, style = AvType.caption,
                modifier = Modifier.clip(RoundedCornerShape(AvRadius.sm)).background(AvViz.glass80).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        // Without its own chrome (Glass Deck) the pane showed an empty sky and no reason (Fold test, build 364).
        if (!showChrome && status.isNotEmpty() && !status.startsWith("Loading")) Text(status, color = Av.amber, style = AvType.caption,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.align(androidx.compose.ui.BiasAlignment(0f, 0.4f)).padding(horizontal = 16.dp).widthIn(max = 320.dp)
                .clip(RoundedCornerShape(AvRadius.sm)).background(AvViz.glass80).padding(horizontal = 10.dp, vertical = 6.dp))
        val credit = (if (imagery) "Imagery: modified Copernicus Sentinel data 2021 (ESA WorldCover, CC BY 4.0) · " else "") +
            (if (airports3d) "Airports: © OpenStreetMap contributors (ODbL) · " else "") +
            (if (terrain3d) "Terrain: Copernicus GLO-30/GLO-90, ETOPO 2022" else "Terrain: Copernicus GLO-90, ETOPO 2022") +
            " · generic aircraft model · not for navigation"
        if (showChrome) Text(credit,
            color = Av.dim.copy(alpha = 0.85f), fontSize = AvType.sm, maxLines = 2,
            // Bottom left, clear of the ☰ pane pill (standard).
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 36.dp)
                .widthIn(max = 520.dp).clip(RoundedCornerShape(AvRadius.xs))
                .background(AvViz.glass60).padding(horizontal = 8.dp, vertical = 3.dp))
        else {
            // Glass Deck: a small (i) that opens the credit for 8 s, as MapLibre does. The always-open box sat over
            // the HUD pitch ladder and speed box (Fold tests, builds 237 and 271).
            var open by remember { mutableStateOf(false) }
            LaunchedEffect(open) { if (open) { delay(8000); open = false } }
            Row(Modifier.align(Alignment.BottomStart)
                .padding(start = 6.dp, end = 6.dp, bottom = if (smallPane) 4.dp else 96.dp)
                .widthIn(max = if (open) maxOf(220.dp, maxWidth * 0.7f) else 40.dp)
                .clip(RoundedCornerShape(AvRadius.sm)).background(if (open) AvViz.glass80 else AvViz.glass60)
                .clickable { open = !open }
                .semantics { contentDescription = "Data credits" }
                .padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(if (open) credit else "ⓘ", color = Av.dim, fontSize = if (open) AvType.sm else AvType.md, maxLines = 4)
            }
        }
    }
}

@Composable
private fun HudCell(label: String, value: String, valueColor: Color) {
    Column {
        Text(label, color = Av.dim, style = AvType.labelSmall.copy(fontSize = AvType.sm))
        Text(value, color = valueColor, style = AvType.telemetryMedium, maxLines = 1)
    }
}

/** Data side of the diagnostics: what the instruments and the ADS-B report say (raw and dead-reckoned). */
private fun dataDiag(n: NavData): String {
    val f = { v: Double? -> if (v == null) "null" else "%.1f".format(java.util.Locale.US, v) }
    val sb = StringBuilder()
    sb.append("NAV provider ${n.provider} gpsValid ${n.gpsValid} altSource ${n.altitudeSource} indicated ${f(n.indicatedAltitudeFt)} ft msl ${f(n.mslAltitudeM)} m GS ${f(n.groundSpeedKt)} kt TRK ${f(n.trackDeg)}")
    return sb.toString()
}

private fun poseOf(n: NavData, typeCode: String?): SpotView.Pose? {
    val lat = n.lat ?: return null
    val lon = n.lon ?: return null
    val altM = n.indicatedAltitudeFt?.let { it / M_TO_FT } ?: n.mslAltitudeM ?: 0.0
    val decl = n.declinationDeg ?: 0.0
    val hdgTrue = n.displayHeadingMagDeg?.let { it + decl } ?: n.trackDeg ?: 0.0
    val now = System.currentTimeMillis()
    return SpotView.Pose(
        lat = lat, lon = lon, altM = altM, headingDeg = ((hdgTrue % 360) + 360) % 360,
        pitchDeg = n.pitchDeg ?: 0.0, rollDeg = n.rollDeg ?: 0.0,
        onGround = (n.groundSpeedKt ?: 0.0) < 40, shape = SpotView.shapeFor(typeCode), type = typeCode,
        sunAzDeg = Fms.sunAzimuthDeg(now, lat, lon), sunElDeg = Fms.sunElevationDeg(now, lat, lon),
        vsFpm = n.vsiFpm ?: 0.0, gsKt = n.groundSpeedKt ?: 0.0,
        approach = n.phase == com.adityaapte.virtualcockpit.navmath.Phase.APPROACH,
    )
}

private const val KEY_SPOT_DIAG = "spot_diag_dev"
/** Developer switch for the 3D pane's DIAG / DUMP tools (Settings › DEVELOPER), off by default. */
fun spotDiagnosticsOn(ctx: android.content.Context): Boolean =
    ctx.getSharedPreferences(UI_PREFS, android.content.Context.MODE_PRIVATE).getBoolean(KEY_SPOT_DIAG, false)
fun setSpotDiagnostics(ctx: android.content.Context, on: Boolean) =
    ctx.getSharedPreferences(UI_PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY_SPOT_DIAG, on).apply()

/**
 * RGBA8888 + 24-bit depth with 4x MSAA when the GPU offers it (smooth wing and terrain edges);
 * falls back to the previous non-multisampled config, so no device loses the 3D view.
 */
private class MsaaConfigChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: javax.microedition.khronos.egl.EGL10, display: javax.microedition.khronos.egl.EGLDisplay): javax.microedition.khronos.egl.EGLConfig {
        val es3 = 0x40 // EGL_OPENGL_ES3_BIT_KHR
        val es2 = 0x04 // EGL_OPENGL_ES2_BIT
        fun pick(samples: Int, renderable: Int): javax.microedition.khronos.egl.EGLConfig? {
            val E = javax.microedition.khronos.egl.EGL10.EGL_NONE
            val a = mutableListOf(
                javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE, 8, javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE, 8,
                javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE, 8, javax.microedition.khronos.egl.EGL10.EGL_ALPHA_SIZE, 8,
                javax.microedition.khronos.egl.EGL10.EGL_DEPTH_SIZE, 24, javax.microedition.khronos.egl.EGL10.EGL_RENDERABLE_TYPE, renderable,
            )
            if (samples > 0) a += listOf(javax.microedition.khronos.egl.EGL10.EGL_SAMPLE_BUFFERS, 1, javax.microedition.khronos.egl.EGL10.EGL_SAMPLES, samples)
            a += E
            val out = arrayOfNulls<javax.microedition.khronos.egl.EGLConfig>(1); val n = IntArray(1)
            return if (egl.eglChooseConfig(display, a.toIntArray(), out, 1, n) && n[0] > 0) out[0] else null
        }
        return pick(4, es3) ?: pick(0, es3) ?: pick(0, es2) ?: throw IllegalArgumentException("No RGBA8888/D24 EGL config")
    }
}
