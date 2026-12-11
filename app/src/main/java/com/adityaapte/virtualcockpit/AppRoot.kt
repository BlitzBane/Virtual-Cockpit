package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.adityaapte.virtualcockpit.flightdata.DirectToPlan
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint

// Offline map style constant (matches MapScreen)
private const val STYLE_URL_DARK_ASSET = "asset://styles/offlinedarkstyle.json"

internal const val UI_PREFS = "ui_prefs"

/** Settings › Panels: whether Fly may switch panels by itself on flight-phase changes (default on). */
fun autoSwitchPanes(ctx: Context): Boolean = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getBoolean("auto_switch", true)
fun setAutoSwitchPanes(ctx: Context, on: Boolean) = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto_switch", on).apply()
private const val KEY_NOTICE_ACCEPTED = "safety_notice_accepted_v1"
private const val KEY_ROUTE_FROM = "route_from"
private const val KEY_ROUTE_TO = "route_to"
private const val KEY_ROUTE_ACTIVE = "route_active"
private const val KEY_ROUTE_VIA = "route_via"
private const val KEY_ROUTE_LEG = "route_leg"

private fun encodeWp(w: Waypoint?): String? =
    w?.let { listOf(it.ident, it.name.replace('|', ' '), it.lat.toString(), it.lon.toString()).joinToString("|") }

private fun decodeWp(s: String?): Waypoint? {
    val p = s?.split('|') ?: return null
    if (p.size != 4) return null
    val lat = p[2].toDoubleOrNull() ?: return null
    val lon = p[3].toDoubleOrNull() ?: return null
    return Waypoint(p[0], p[1], lat, lon)
}

private fun loadRoute(prefs: android.content.SharedPreferences): DirectToPlan {
    val from = decodeWp(prefs.getString(KEY_ROUTE_FROM, null))
    val to = decodeWp(prefs.getString(KEY_ROUTE_TO, null))
    val active = prefs.getBoolean(KEY_ROUTE_ACTIVE, false) && from != null && to != null
    fun list(k: String) = prefs.getString(k, null)?.split(';')?.mapNotNull { decodeWp(it) }.orEmpty()
    val d = DirectToPlan(from = from, to = to, isActive = active, via = list(KEY_ROUTE_VIA), leg = prefs.getInt(KEY_ROUTE_LEG, 0),
        sid = list("route_sid"), star = list("route_star"))
    // The next fix is also saved by name: if the index no longer points at it, find it again.
    val next = prefs.getString("route_next", null)
    if (next != null && d.hasAirways && d.legTo?.ident != next) {
        val i = d.points.indexOfFirst { it.ident == next }
        if (i >= 1) return d.copy(leg = i - 1)
    }
    return d
}

/**
 * The leg to fly after the route's fixes change (procedure picked, airways toggled). With a valid
 * GPS fix: the nearest leg, moved on past fixes already passed. Without one (e.g. just after a
 * restart): the same next fix as before, found by name, so the sequence never jumps back to the start.
 */
private fun rejoin(old: DirectToPlan, new: DirectToPlan, nav: NavData): DirectToPlan {
    if (!new.hasAirways) return new.copy(leg = 0)
    val pts = new.points
    val la = nav.lat; val lo = nav.lon
    if (new.isActive && nav.gpsValid && la != null && lo != null) {
        val ll = pts.map { it.lat to it.lon }
        return new.copy(leg = com.adityaapte.virtualcockpit.navmath.RouteLegs.advance(ll,
            com.adityaapte.virtualcockpit.navmath.RouteLegs.nearest(ll, la, lo).first, la, lo))
    }
    if (!old.hasAirways) return new.copy(leg = 0)
    val next = old.legTo?.ident
    val idx = pts.indexOfFirst { it.ident == next }
    return new.copy(leg = if (idx >= 1) idx - 1 else 0)
}

private fun loadNavSource(prefs: android.content.SharedPreferences): NavSource =
    if (loadRoute(prefs).isActive) NavSource.GPS else NavSource.HDG

private fun saveRoute(prefs: android.content.SharedPreferences, dt: DirectToPlan, src: NavSource) {
    prefs.edit()
        .putString(KEY_ROUTE_FROM, encodeWp(dt.from))
        .putString(KEY_ROUTE_TO, encodeWp(dt.to))
        .putBoolean(KEY_ROUTE_ACTIVE, dt.isActive && src == NavSource.GPS)
        .putString(KEY_ROUTE_VIA, dt.via.mapNotNull { encodeWp(it.copy(name = it.name.replace(';', ' '))) }.joinToString(";"))
        .putString("route_sid", dt.sid.mapNotNull { encodeWp(it.copy(name = it.name.replace(';', ' '))) }.joinToString(";"))
        .putString("route_star", dt.star.mapNotNull { encodeWp(it.copy(name = it.name.replace(';', ' '))) }.joinToString(";"))
        .putInt(KEY_ROUTE_LEG, dt.leg)
        .putString("route_next", if (dt.hasAirways) dt.legTo?.ident else null)
        .apply()
}

private enum class Section(val label: String) { PLAN("PLAN"), FLY("FLY"), RELIVE("RELIVE"), SETTINGS("SETTINGS") }
private enum class CoverPane { PFD, MAP, SPOT, FMS, AROUND, CHARTS, GROUND, GNSS }
private enum class MfdPane { MAP, SPOT, FMS, AROUND, CHARTS, GROUND, GNSS }
private enum class TablePane { CONTROLS, MAP, SPOT, FMS, AROUND, CHARTS, GROUND, GNSS }

@Composable
fun AppRoot(
    flight: FlightDataSource,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    val nav by flight.nav.collectAsState()

    var section by rememberSaveable { mutableStateOf(Section.FLY) }
    var coverPane by rememberSaveable { mutableStateOf(CoverPane.PFD) }
    var mfdPane by rememberSaveable { mutableStateOf(MfdPane.MAP) }
    var showQnh by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var noticeAccepted by remember { mutableStateOf(prefs.getBoolean(KEY_NOTICE_ACCEPTED, false)) }

    // The route survives an app restart mid-flight (the process can be killed in the background).
    var navSource by remember { mutableStateOf(loadNavSource(prefs)) }
    var directTo by remember { mutableStateOf(loadRoute(prefs)) }
    // A tracked flight's route (flight tracker) is temporary and never replaces the saved one.
    LaunchedEffect(directTo, navSource) { if (!LiveTrackStore.state.value.tracking) saveRoute(prefs, directTo, navSource) }
    // An active route (GPS NAV) keeps GPS tracking alive when the user switches apps (foreground service).
    LaunchedEffect(directTo.isActive, navSource) { flight.routeActive = directTo.isActive && navSource == NavSource.GPS }

    // Double back to exit (Aditya, 10 Dec). Inner screens' own back handlers run first. While
    // recording, the recording keeps going in the background (stop it from the notification).
    var lastBackMs by remember { mutableStateOf(0L) }
    androidx.activity.compose.BackHandler {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastBackMs < 2000L) {
            if (!flight.isRecording) { flight.stopDemoIfRunning(); flight.exitRequested = true }
            ctx.findActivity()?.finish()
        } else {
            lastBackMs = now
            android.widget.Toast.makeText(
                ctx,
                if (flight.isRecording) "Back again to exit. Recording keeps running."
                else "Press back again to exit",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Departure / arrival procedures picked on FMS › PROC, spliced into the route; saved per airport.
    val depSel by ProcSelection.dep.collectAsState()
    val arrSel by ProcSelection.arr.collectAsState()
    val routeKey = "${directTo.from?.ident}-${directTo.to?.ident}"
    var procLoaded by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(routeKey) { ProcSelection.load(ctx, directTo.from?.ident, directTo.to?.ident); procLoaded = routeKey }
    LaunchedEffect(depSel, arrSel, procLoaded, routeKey) {
        // Wait for this route's saved picks, else the start-up (empty) values would wipe the saved route.
        if (procLoaded != routeKey) return@LaunchedEffect
        // Read the flows directly: the collected values can lag one frame behind load(), and that stale
        // empty pick used to strip the procedure at start-up and reset the next fix to the first one (S13).
        val depNow = ProcSelection.dep.value; val arrNow = ProcSelection.arr.value
        val sid = depNow?.takeIf { it.airport == directTo.from?.ident }?.pts.orEmpty()
        val star = arrNow?.takeIf { it.airport == directTo.to?.ident }?.pts.orEmpty()
        if (sid.map { it.ident } == directTo.sid.map { it.ident } && star.map { it.ident } == directTo.star.map { it.ident }) return@LaunchedEffect
        directTo = rejoin(directTo, directTo.copy(sid = sid, star = star), nav)
    }

    // Airway route: move to the next leg when its fix is reached or passed abeam.
    LaunchedEffect(nav.lat, nav.lon, directTo.isActive, navSource) {
        val la = nav.lat; val lo = nav.lon
        if (!directTo.isActive || navSource != NavSource.GPS || !directTo.hasAirways || la == null || lo == null || !nav.gpsValid) return@LaunchedEffect
        val next = com.adityaapte.virtualcockpit.navmath.RouteLegs.advance(directTo.points.map { it.lat to it.lon }, directTo.leg, la, lo)
        if (next != directTo.leg) directTo = directTo.copy(leg = next)
    }

    // Flight tracker: while tracking, the user's own route is set aside (it never describes the tracked
    // aircraft). The tracked flight's route (bundled standing data) becomes the active route when known;
    // without one there is no route at all (no destination, DTG, ETE, DTK or XTK). The user's route comes
    // back when tracking stops.
    val liveRoute by LiveTrackStore.routeRequest.collectAsState()
    val liveState by LiveTrackStore.state.collectAsState()
    val tracking = liveState.tracking
    var savedRoute by remember { mutableStateOf<Pair<DirectToPlan, NavSource>?>(null) }
    LaunchedEffect(liveRoute, tracking) {
        val r = liveRoute
        if (tracking) {
            if (savedRoute == null) savedRoute = directTo to navSource
            directTo = if (r != null) DirectToPlan(from = r.first, to = r.second, isActive = true) else DirectToPlan()
            navSource = NavSource.GPS
        } else savedRoute?.let { (d, s) -> directTo = d; navSource = s; savedRoute = null }
    }

    val navUi = remember(nav, navSource, directTo) {
        nav.copy(navSource = navSource, directTo = directTo)
    }

    val activateGps: () -> Unit = activate@{
        directTo.to ?: return@activate
        val la = nav.lat ?: return@activate
        val lo = nav.lon ?: return@activate
        // Near the planned departure, fly the planned leg (From -> To great circle).
        // Anywhere else, Direct-To starts from present position.
        val planned = directTo.from
        val keepFrom = planned != null && planned.ident != "POS" &&
            com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, planned.lat, planned.lon) < 20.0
        if (directTo.hasAirways) {
            // Airway route: join the nearest leg if within 50 NM of it, else go direct to the destination.
            val pts = directTo.points.map { it.lat to it.lon }
            val (leg, off) = com.adityaapte.virtualcockpit.navmath.RouteLegs.nearest(pts, la, lo)
            directTo = when {
                keepFrom -> directTo.copy(leg = 0, isActive = true)
                off <= 50.0 -> directTo.copy(leg = com.adityaapte.virtualcockpit.navmath.RouteLegs.advance(pts, leg, la, lo), isActive = true)
                else -> directTo.copy(from = Waypoint("POS", "Present Position", la, lo), via = emptyList(), leg = 0, isActive = true)
            }
        } else directTo = directTo.copy(
            from = if (keepFrom) planned else Waypoint("POS", "Present Position", la, lo),
            isActive = true
        )
        navSource = NavSource.GPS
    }
    val clearPlan: () -> Unit = {
        navSource = NavSource.HDG
        directTo = DirectToPlan()
    }

    // HSI moving-map inset: nearby airports refreshed when the aircraft moves ~0.2 deg, terrain from the Flight Pack.
    val hsiOn = featureOn(AppFeature.HSI_MAP)
    val hsiPrefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    var hsiRange by remember { mutableStateOf(hsiPrefs.getInt("hsi_range", 20)) }
    var hsiAirports by remember { mutableStateOf<List<Triple<String, Double, Double>>>(emptyList()) }
    val cellLat = navUi.lat?.let { kotlin.math.round(it * 5).toInt() }
    val cellLon = navUi.lon?.let { kotlin.math.round(it * 5).toInt() }
    LaunchedEffect(hsiOn, cellLat, cellLon) {
        val la = navUi.lat; val lo = navUi.lon
        if (!hsiOn || la == null || lo == null) return@LaunchedEffect
        hsiAirports = runCatching {
            AirportRepository.get(ctx).nearestAirports(la, lo, count = 25, radiusDeg = 1.6, types = setOf("large_airport", "medium_airport"))
                .map { (a, _) -> Triple(a.icao.orEmpty(), a.lat, a.lon) }
        }.getOrDefault(emptyList())
    }
    val hsiTerrain = remember(directTo.to?.ident, directTo.from?.ident, hsiOn) { if (hsiOn) TerrainAwareness.points(ctx, navUi) else emptyList() }
    val hsiInset = if (hsiOn) HsiInset(hsiRange, hsiAirports, hsiTerrain) {
        val steps = listOf(5, 10, 20, 40, 80)
        hsiRange = steps[(steps.indexOf(hsiRange).coerceAtLeast(0) + 1) % steps.size]
        hsiPrefs.edit().putInt("hsi_range", hsiRange).apply()
    } else null

    val pfd: @Composable (Modifier) -> Unit = { m ->
        PfdCanvas(nav = navUi, modifier = m, inset = hsiInset, onQnhTap = { showQnh = true })
    }
    val map: @Composable (Modifier) -> Unit = { m ->
        MapScreen(
            nav = navUi,
            modifier = m,
            isActive = true,
            directTo = directTo,
            navSource = navSource,
            onActivateGps = activateGps,
            onUseHdg = {
                navSource = NavSource.HDG
                directTo = directTo.copy(isActive = false)
            },
            onClearPlan = clearPlan,
            onMapViewReady = { }
        )
    }
    val gnss: @Composable (Modifier) -> Unit = { m -> NerdsPane(nav = nav, flight = flight, modifier = m) }
    LaunchedEffect(Unit) {
        Features.load(ctx); CabinSensors.start(ctx); WifiPortal.start(ctx)
        // Short AUTO recordings left by GPS jitter or DEMO are not flights: clear them (and their log entries).
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            flight.cleanJunkRecordings()
            val sessions = runCatching { flight.recorder.sessions().map { it.id }.toSet() }.getOrNull()
            if (sessions != null) java.io.File(ctx.filesDir, "logbook").listFiles()?.forEach { f ->
                if (f.name.endsWith(".txt") && f.name.removeSuffix(".txt") !in sessions) f.delete()
            }
        }
    }

    // Phone landscape: no status bar (swipe from the edge brings it back) and the sections move to a
    // slim left rail, so the instruments get the full height.
    val compactLand = isCompactLandscape()
    val activity = ctx.findActivity()
    DisposableEffect(compactLand, activity) {
        val w = activity?.window
        if (w != null) {
            val c = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
            if (compactLand) {
                c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
            } else c.show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        }
        onDispose { }
    }
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val imeOpenRoot = WindowInsets.isImeVisible
    Row(
        Modifier
            .fillMaxSize()
            .background(Av.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
    if (compactLand && !imeOpenRoot) SideRail(selected = section, onSelect = { if (!locked) section = it })
    Column(Modifier.weight(1f).fillMaxHeight()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!hasPermission) {
                PermissionGate(onRequestPermission)
            } else {
                // Short fade between sections; the outgoing section is disposed when it ends.
                Crossfade(targetState = section, animationSpec = tween(180), label = "section") { shown ->
                when (shown) {
                    Section.FLY -> FlyScreen(
                        nav = navUi,
                        coverPane = coverPane,
                        onCoverPane = { coverPane = it },
                        mfdPane = mfdPane,
                        onMfdPane = { mfdPane = it },
                        onQnh = { showQnh = true },
                        onLock = { locked = true },
                        flight = flight,
                        pfd = pfd,
                        map = map,
                        gnss = gnss
                    )
                    Section.PLAN -> PlanScreen(
                        nav = navUi,
                        onOpenMap = {
                            coverPane = CoverPane.MAP
                            mfdPane = MfdPane.MAP
                            section = Section.FLY
                        },
                        onActivate = activateGps,
                        onClear = clearPlan,
                        onSetFrom = { wp ->
                            directTo = directTo.copy(from = wp, isActive = false, via = emptyList(), leg = 0)
                            navSource = NavSource.HDG
                        },
                        onSetTo = { wp ->
                            directTo = directTo.copy(to = wp, isActive = false, via = emptyList(), leg = 0)
                            navSource = NavSource.HDG
                        },
                        onSetVia = { via ->
                            // Switching AIRWAYS/DIRECT keeps GPS NAV on and rejoins the right leg.
                            if (via.map { it.ident } != directTo.via.map { it.ident }) directTo = rejoin(directTo, directTo.copy(via = via), nav)
                        }
                    )
                    Section.RELIVE -> ReliveScreen(flight = flight)
                    Section.SETTINGS -> SettingsScreen(
                        nav = nav,
                        flight = flight,
                        offlineStyleUri = STYLE_URL_DARK_ASSET,
                        onOpenQnh = { showQnh = true },
                        onShowNotice = { noticeAccepted = false }
                    )
                }
                }
            }

            if (showQnh) QnhSheet(nav = nav, flight = flight, onDismiss = { showQnh = false })
            val trackerOpen by TrackerUi.open.collectAsState()
            if (trackerOpen) TrackerSheet(nav = navUi, onDismiss = { TrackerUi.open.value = false })
            if (locked) LockOverlay(onUnlock = { locked = false })

            if (!noticeAccepted) {
                SafetyNotice(onAccept = {
                    prefs.edit().putBoolean(KEY_NOTICE_ACCEPTED, true).apply()
                    noticeAccepted = true
                })
            }
        }

        // Hidden while typing, so the keyboard leaves room for airport suggestions.
        if (!imeOpenRoot && !compactLand) BottomNav(selected = section, onSelect = { if (!locked) section = it })
    }
    }
}

/** Sections as a slim vertical rail (phone landscape). */
@Composable
private fun SideRail(selected: Section, onSelect: (Section) -> Unit) {
    Row(Modifier.fillMaxHeight()) {
        Column(
            Modifier.width(68.dp).fillMaxHeight().background(Av.panel),
            verticalArrangement = Arrangement.spacedBy(AvSpace.sm, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Section.entries.forEach { s ->
                NavItem(s, s == selected, if (s == Section.SETTINGS) "SET" else s.label, onSelect, Modifier.fillMaxWidth().height(60.dp))
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Av.line))
    }
}

private fun Section.icon(): ImageVector = when (this) {
    Section.PLAN -> AvIcons.Plan
    Section.FLY -> AvIcons.Fly
    Section.RELIVE -> AvIcons.Relive
    Section.SETTINGS -> AvIcons.Settings
}

/** One section key: icon + label, animated active pill. Shared by the bottom bar and the side rail. */
@Composable
private fun NavItem(s: Section, on: Boolean, label: String, onSelect: (Section) -> Unit, modifier: Modifier) {
    val tint by animateColorAsState(if (on) Av.green else Av.dim, tween(180), label = "navTint")
    val pill by animateColorAsState(if (on) Av.green.copy(alpha = 0.16f) else Color.Transparent, tween(180), label = "navPill")
    Column(
        modifier
            .heightIn(min = AvTouch)
            .semantics { selected = on }
            .clickable { onSelect(s) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.width(52.dp).height(28.dp).background(pill, RoundedCornerShape(AvRadius.pill)),
            contentAlignment = Alignment.Center
        ) { Icon(s.icon(), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
        Text(label, color = tint, style = AvType.labelSmall, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun FlyScreen(
    nav: NavData,
    coverPane: CoverPane,
    onCoverPane: (CoverPane) -> Unit,
    mfdPane: MfdPane,
    onMfdPane: (MfdPane) -> Unit,
    onQnh: () -> Unit,
    onLock: () -> Unit,
    flight: FlightDataSource,
    pfd: @Composable (Modifier) -> Unit,
    map: @Composable (Modifier) -> Unit,
    gnss: @Composable (Modifier) -> Unit
) {
    val fold = rememberFoldingFeature()
    var tablePane by rememberSaveable { mutableStateOf(TablePane.CONTROLS) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = flyLayoutFor(fold, maxWidth, isCompactLandscape())
        // In tabletop the flat half is the level reference for attitude.
        LaunchedEffect(layout) { flight.setTabletop(layout == FlyLayout.TABLETOP) }

        // Charts of the route's airports; on descent near the destination the right panel
        // switches once to its charts (approach plate first), as the flight-phase engine in the mockup.
        val chartAirports = listOfNotNull(nav.directTo.from?.ident, nav.directTo.to?.ident).filter { it != "POS" }.distinct()
        var switchedForApproach by rememberSaveable { mutableStateOf(false) }
        val autoChart = if (switchedForApproach) "ILS" else null
        val to = nav.directTo.to
        val la = nav.lat
        val lo = nav.lon
        val approaching = to != null && la != null && lo != null && nav.gpsValid &&
            (nav.vsiFpm ?: 0.0) < -500 && (nav.groundSpeedKt ?: 0.0) > 80 &&
            com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, to.lat, to.lon) < 60
        val ctxCharts = androidx.compose.ui.platform.LocalContext.current

        // Ground <-> Fly: on the ground near a route airport that has a saved taxi map, the panel
        // switches to TAXI; once airborne (GS above 60 kt) it switches back. Only on the transition,
        // so the user's own choice of panel is never fought.
        val groundAirports = listOfNotNull(nav.directTo.from, nav.directTo.to).filter { it.ident != "POS" }
            .map { it.ident to (it.lat to it.lon) }
        val gsKt = nav.groundSpeedKt
        val nearRouteAirport = la != null && lo != null && groundAirports.any { (id, p) ->
            com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, p.first, p.second) < 4.0 && (GroundStore.has(ctxCharts, id) || AipStore.has(ctxCharts, id))
        }
        // Flight phase with debounce: a phase only changes after its condition has held for 10 s,
        // so GPS jitter near the limits never flips it back and forth. Panels switch only on the
        // phase EDGE (Ground -> Air, Air -> Ground), once; the first phase after start-up is taken
        // silently, and a panel the user picked stays until the next real transition.
        val rawPhase = when {
            gsKt != null && gsKt > 60.0 -> "AIR"
            gsKt != null && gsKt < 40.0 && nearRouteAirport -> "GROUND"
            else -> null
        }
        var phase by rememberSaveable { mutableStateOf<String?>(null) }
        // Current panel choices, read after the debounce (not the values when the timer started).
        val panesNow by androidx.compose.runtime.rememberUpdatedState(Triple(mfdPane, tablePane, coverPane))
        val layoutNow by androidx.compose.runtime.rememberUpdatedState(layout)
        LaunchedEffect(rawPhase) {
            if (rawPhase == null || rawPhase == phase) return@LaunchedEffect
            kotlinx.coroutines.delay(10_000)
            val prev = phase
            phase = rawPhase
            if (prev == null || !autoSwitchPanes(ctxCharts)) return@LaunchedEffect
            val (mNow, tNow, cNow) = panesNow
            if (rawPhase == "GROUND") {
                when (layoutNow) {
                    FlyLayout.SIDE_BY_SIDE, FlyLayout.COMPACT_LANDSCAPE -> if (mNow == MfdPane.MAP) onMfdPane(MfdPane.GROUND)
                    FlyLayout.TABLETOP -> if (tNow == TablePane.MAP) tablePane = TablePane.GROUND
                    FlyLayout.SINGLE -> if (cNow == CoverPane.MAP) onCoverPane(CoverPane.GROUND)
                }
            } else {
                if (mNow == MfdPane.GROUND) onMfdPane(MfdPane.MAP)
                if (tNow == TablePane.GROUND) tablePane = TablePane.MAP
                if (cNow == CoverPane.GROUND) onCoverPane(CoverPane.PFD)
            }
        }
        LaunchedEffect(approaching) {
            if (approaching && !switchedForApproach && to != null && ChartStore.list(ctxCharts, to.ident).isNotEmpty()) {
                switchedForApproach = true
                if (!autoSwitchPanes(ctxCharts)) return@LaunchedEffect
                if ((layout == FlyLayout.SIDE_BY_SIDE || layout == FlyLayout.COMPACT_LANDSCAPE) && mfdPane == MfdPane.MAP) onMfdPane(MfdPane.CHARTS)
                if (layout == FlyLayout.TABLETOP && tablePane == TablePane.MAP) tablePane = TablePane.CHARTS
            }
        }

        val uiPrefsFly = remember { ctxCharts.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
        var pfdHidden by remember { mutableStateOf(uiPrefsFly.getBoolean("pfd_hidden", false)) }
        val setPfdHidden: (Boolean) -> Unit = { pfdHidden = it; uiPrefsFly.edit().putBoolean("pfd_hidden", it).apply() }

        // Panes change by swiping (or the dots); the name fades in over the content (Aditya, 10 Dec).
        // Map-like panes (map, charts, taxi): 1 finger swipes panes, 2 fingers move the map.
        val mapLikeMfd: (MfdPane) -> Boolean = { it == MfdPane.MAP || it == MfdPane.SPOT || it == MfdPane.CHARTS || it == MfdPane.GROUND }
        val spotOn = featureOn(AppFeature.SPOT_VIEW)
        val mfdTabs = listOfNotNull(MfdPane.MAP to "MAP", (MfdPane.SPOT to "3D").takeIf { spotOn }, MfdPane.FMS to "FMS", MfdPane.AROUND to "NEAREST", MfdPane.CHARTS to "CHARTS", MfdPane.GROUND to "TAXI", MfdPane.GNSS to "NERDS")
        val mfdContent: @Composable (MfdPane) -> Unit = { p ->
            when (p) {
                MfdPane.MAP -> map(Modifier.fillMaxSize())
                MfdPane.SPOT -> SpotPane(nav, Modifier.fillMaxSize())
                MfdPane.FMS -> FmsPane(nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                MfdPane.AROUND -> AroundPane(nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                MfdPane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                MfdPane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize().padding(bottom = 30.dp))
                MfdPane.GNSS -> gnss(Modifier.fillMaxSize().padding(bottom = 30.dp))
            }
        }
        val mfd: @Composable (Modifier) -> Unit = { m ->
            SwipePanes(mfdTabs, mfdPane, onMfdPane, m, mapLike = mapLikeMfd, blockOneFingerPan = { it == MfdPane.MAP }, content = mfdContent)
        }

        // PFD controls (the old softkeys) live in a sheet opened from the ≡ button on the PFD.
        var controlsOpen by rememberSaveable { mutableStateOf(false) }
        val pfdWithControls: @Composable (Modifier, (() -> Unit)?) -> Unit = { m, onNerds ->
            Box(m) {
                pfd(Modifier.fillMaxSize())
                PfdControlsHandle({ controlsOpen = true }, Modifier.align(Alignment.BottomEnd).padding(8.dp))
                PfdControlsSheet(controlsOpen, nav, flight, onDismiss = { controlsOpen = false }, onLock = onLock, onNerds = onNerds)
            }
        }
        // Thin divider that hides / shows the PFD so the right-hand pane gets the whole width.
        val hinge: @Composable () -> Unit = {
            // Avionics bezel between the displays: hairline rails + a pill grip. 24 dp wide, the whole strip is the target.
            Box(
                Modifier.width(24.dp).fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(Av.bg, Av.panel, Av.bg)))
                    .semantics { contentDescription = if (pfdHidden) "Show PFD" else "Hide PFD" }
                    .clickable { setPfdHidden(!pfdHidden) },
                contentAlignment = Alignment.Center
            ) {
                Row(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Av.lineSubtle))
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Av.lineSubtle))
                }
                Box(
                    Modifier.width(20.dp).height(56.dp)
                        .background(Av.raised, RoundedCornerShape(AvRadius.pill))
                        .border(1.dp, Av.line, RoundedCornerShape(AvRadius.pill)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (pfdHidden) "›" else "‹", color = Av.cyan, style = AvType.telemetryMedium)
                }
            }
        }

        Column(Modifier.fillMaxSize()) {
            // The PFD shows its sources on the instruments. When it is not on screen, one slim line keeps
            // GPS, recording and the active route visible. Compact landscape has no room for it.
            if ((layout == FlyLayout.SINGLE && coverPane != CoverPane.PFD) || (layout == FlyLayout.SIDE_BY_SIDE && pfdHidden)) StatusLine(nav)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (layout) {
                    // Unfolded: PFD | MFD (swiped). The hinge handle hides the PFD.
                    FlyLayout.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()) {
                        if (!pfdHidden) pfdWithControls(Modifier.weight(1f).fillMaxHeight()) { onMfdPane(MfdPane.GNSS) }
                        hinge()
                        mfd(Modifier.weight(1f).fillMaxHeight())
                    }
                    // Phone landscape: PFD fixed on the left (~45 %), swiped MFD on the right.
                    FlyLayout.COMPACT_LANDSCAPE -> Row(Modifier.fillMaxSize()) {
                        if (!pfdHidden) pfdWithControls(Modifier.weight(0.45f).fillMaxHeight()) { onMfdPane(MfdPane.GNSS) }
                        hinge()
                        mfd(Modifier.weight(0.55f).fillMaxHeight())
                    }
                    // Upright half: PFD. Flat half: big readouts and controls (map and GNSS one tap away).
                    FlyLayout.TABLETOP -> Column(Modifier.fillMaxSize()) {
                        pfd(Modifier.weight(1f).fillMaxWidth())
                        // Hinge line between the upright PFD and the flat MFD.
                        Box(Modifier.height(6.dp).fillMaxWidth().background(Av.bg), contentAlignment = Alignment.Center) {
                            Box(Modifier.width(48.dp).height(3.dp).background(Av.line, RoundedCornerShape(AvRadius.pill)))
                        }
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            PaneTabs(
                                tabs = listOfNotNull(TablePane.CONTROLS to "CONTROLS", TablePane.MAP to "MAP", (TablePane.SPOT to "3D").takeIf { spotOn }, TablePane.FMS to "FMS", TablePane.AROUND to "NEAREST", TablePane.CHARTS to "CHARTS", TablePane.GROUND to "TAXI", TablePane.GNSS to "NERDS"),
                                selected = tablePane,
                                onSelect = { tablePane = it }
                            )
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (tablePane) {
                                    TablePane.CONTROLS -> TabletopControls(nav = nav, flight = flight, onOpenQnh = onQnh, onLock = onLock)
                                    TablePane.MAP -> map(Modifier.fillMaxSize())
                                    TablePane.SPOT -> SpotPane(nav, Modifier.fillMaxSize())
                                    TablePane.FMS -> FmsPane(nav, Modifier.fillMaxSize())
                                    TablePane.AROUND -> AroundPane(nav, Modifier.fillMaxSize())
                                    TablePane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize())
                                    TablePane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize())
                                    TablePane.GNSS -> gnss(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                    // Phone portrait / cover screen: one pane at a time, PFD first.
                    FlyLayout.SINGLE -> SwipePanes(
                        panes = listOfNotNull(CoverPane.PFD to "PFD", CoverPane.MAP to "MAP", (CoverPane.SPOT to "3D").takeIf { spotOn }, CoverPane.FMS to "FMS", CoverPane.AROUND to "NEAREST", CoverPane.CHARTS to "CHARTS", CoverPane.GROUND to "TAXI", CoverPane.GNSS to "NERDS"),
                        selected = coverPane,
                        onSelect = onCoverPane,
                        mapLike = { it == CoverPane.MAP || it == CoverPane.SPOT || it == CoverPane.CHARTS || it == CoverPane.GROUND },
                        blockOneFingerPan = { it == CoverPane.MAP }
                    ) { p ->
                        when (p) {
                            CoverPane.PFD -> pfdWithControls(Modifier.fillMaxSize().padding(bottom = 30.dp)) { onCoverPane(CoverPane.GNSS) }
                            CoverPane.MAP -> map(Modifier.fillMaxSize())
                            CoverPane.SPOT -> SpotPane(nav, Modifier.fillMaxSize())
                            CoverPane.FMS -> FmsPane(nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                            CoverPane.AROUND -> AroundPane(nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                            CoverPane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize().padding(bottom = 30.dp))
                            CoverPane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize().padding(bottom = 30.dp))
                            CoverPane.GNSS -> gnss(Modifier.fillMaxSize().padding(bottom = 30.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomNav(selected: Section, onSelect: (Section) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Av.panel)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Av.line))
        Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            Section.entries.forEach { s ->
                NavItem(s, s == selected, s.label, onSelect, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

/** Shown on first launch (and from Settings). Must be accepted before the instruments are usable. */
@Composable
private fun SafetyNotice(onAccept: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(AvViz.scrim90)
            .clickable(enabled = true, onClick = {}) // block touches to the screen underneath
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .background(Av.panel, RoundedCornerShape(12.dp))
                .border(1.dp, Av.amber, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("NOT FOR NAVIGATION", color = Av.amber, fontSize = AvType.titleSize, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            Text(
                "Virtual Cockpit is a recreational and educational app. It is not certified avionics and is " +
                    "not a substitute for the aircraft's instruments, charts or the crew.",
                color = Av.text, fontSize = AvType.xl, lineHeight = AvType.titleSize
            )
            Text(
                "• Speed is GPS ground speed, not airspeed.\n" +
                    "• Altitude is barometric (set QNH) or GPS; the display shows which.\n" +
                    "• Attitude comes from the phone's sensors and depends on how it is held.\n" +
                    "• GPS, sensors and map data can be wrong, late or missing.",
                color = Av.dim, fontSize = AvType.lg, lineHeight = AvType.heading1
            )
            Text(
                "Follow the airline's rules on device use. Never use this app for navigation or any safety decision.",
                color = Av.text, fontSize = AvType.lg, lineHeight = AvType.heading1
            )
            AvButton("I UNDERSTAND", selected = true, color = Av.amber, modifier = Modifier.fillMaxWidth(), onClick = onAccept)
        }
    }
}

@Composable
private fun PermissionGate(onRequestPermission: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Location permission is required.", color = Av.text)
        Text(
            "Grant it once, then the app works offline in flight mode.",
            color = Av.dim,
            fontSize = AvType.base
        )
        AvButton("GRANT LOCATION PERMISSION", onClick = onRequestPermission)
    }
}
