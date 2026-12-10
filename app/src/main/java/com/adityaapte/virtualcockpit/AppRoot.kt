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
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.DirectToPlan
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint

// Offline map style constant (matches MapScreen)
private const val STYLE_URL_DARK_ASSET = "asset://styles/offlinedarkstyle.json"

private const val UI_PREFS = "ui_prefs"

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
    if (!old.hasAirways || !old.isActive) return new.copy(leg = 0)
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
private enum class CoverPane { PFD, MAP, FMS, AROUND, CHARTS, GROUND, GNSS }
private enum class MfdPane { MAP, FMS, AROUND, CHARTS, GROUND, GNSS }
private enum class TablePane { CONTROLS, MAP, FMS, AROUND, CHARTS, GROUND, GNSS }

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
    LaunchedEffect(directTo, navSource) { saveRoute(prefs, directTo, navSource) }

    // Departure / arrival procedures picked on FMS › PROC, spliced into the route; saved per airport.
    val depSel by ProcSelection.dep.collectAsState()
    val arrSel by ProcSelection.arr.collectAsState()
    val routeKey = "${directTo.from?.ident}-${directTo.to?.ident}"
    var procLoaded by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(routeKey) { ProcSelection.load(ctx, directTo.from?.ident, directTo.to?.ident); procLoaded = routeKey }
    LaunchedEffect(depSel, arrSel, procLoaded, routeKey) {
        // Wait for this route's saved picks, else the start-up (empty) values would wipe the saved route.
        if (procLoaded != routeKey) return@LaunchedEffect
        val sid = depSel?.takeIf { it.airport == directTo.from?.ident }?.pts.orEmpty()
        val star = arrSel?.takeIf { it.airport == directTo.to?.ident }?.pts.orEmpty()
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

    Column(
        Modifier
            .fillMaxSize()
            .background(Av.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (!hasPermission) {
                PermissionGate(onRequestPermission)
            } else {
                when (section) {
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

            if (showQnh) QnhSheet(nav = nav, flight = flight, onDismiss = { showQnh = false })
            if (locked) LockOverlay(onUnlock = { locked = false })

            if (!noticeAccepted) {
                SafetyNotice(onAccept = {
                    prefs.edit().putBoolean(KEY_NOTICE_ACCEPTED, true).apply()
                    noticeAccepted = true
                })
            }
        }

        // Hidden while typing, so the keyboard leaves room for airport suggestions.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        val imeOpen = WindowInsets.isImeVisible
        if (!imeOpen) BottomNav(selected = section, onSelect = { if (!locked) section = it })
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
        val layout = flyLayoutFor(fold, maxWidth)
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
                    FlyLayout.SIDE_BY_SIDE -> if (mNow == MfdPane.MAP) onMfdPane(MfdPane.GROUND)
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
                if (layout == FlyLayout.SIDE_BY_SIDE && mfdPane == MfdPane.MAP) onMfdPane(MfdPane.CHARTS)
                if (layout == FlyLayout.TABLETOP && tablePane == TablePane.MAP) tablePane = TablePane.CHARTS
            }
        }

        val uiPrefsFly = remember { ctxCharts.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
        var pfdHidden by remember { mutableStateOf(uiPrefsFly.getBoolean("pfd_hidden", false)) }
        val setPfdHidden: (Boolean) -> Unit = { pfdHidden = it; uiPrefsFly.edit().putBoolean("pfd_hidden", it).apply() }

        val mfd: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                PaneTabs(
                    tabs = listOf(MfdPane.MAP to "MAP", MfdPane.FMS to "FMS", MfdPane.AROUND to "AROUND", MfdPane.CHARTS to "CHARTS", MfdPane.GROUND to "TAXI", MfdPane.GNSS to "NERDS"),
                    selected = mfdPane,
                    onSelect = onMfdPane
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (mfdPane) {
                        MfdPane.MAP -> map(Modifier.fillMaxSize())
                        MfdPane.FMS -> FmsPane(nav, Modifier.fillMaxSize())
                        MfdPane.AROUND -> AroundPane(nav, Modifier.fillMaxSize())
                        MfdPane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize())
                        MfdPane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize())
                        MfdPane.GNSS -> gnss(Modifier.fillMaxSize())
                    }
                }
            }
        }

        val softkeys: @Composable (Modifier) -> Unit = { m ->
            FlySoftkeys(
                nav = nav,
                onAltMode = { flight.setAltitudeMode(it) },
                onQnh = onQnh,
                onHeadingMode = { flight.setHeadingMode(it) },
                onAttitudeMode = { flight.setAttitudeMode(it) },
                onRecord = { if (nav.recording) flight.stopRecording("user") else flight.startRecording("user") },
                onLock = onLock,
                onLevel = { flight.levelNow() },
                modifier = m
            )
        }

        Column(Modifier.fillMaxSize()) {
            // No status chips: the PFD shows its sources on the instruments. When the PFD is not
            // on screen, one slim line keeps GPS, recording and the active route visible.
            if ((layout == FlyLayout.SINGLE && coverPane != CoverPane.PFD) || (layout == FlyLayout.SIDE_BY_SIDE && pfdHidden)) StatusLine(nav)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (layout) {
                    // Unfolded: PFD | MFD. The handle on the hinge edge hides the PFD so the MFD tab
                    // (map, charts, taxi...) gets the whole screen; the same handle brings it back.
                    FlyLayout.SIDE_BY_SIDE -> Row(Modifier.fillMaxSize()) {
                        if (!pfdHidden) Column(Modifier.weight(1f).fillMaxHeight()) {
                            pfd(Modifier.weight(1f).fillMaxWidth())
                            softkeys(Modifier)
                        }
                        Box(
                            Modifier.width(18.dp).fillMaxHeight().background(Av.panel)
                                .clickable { setPfdHidden(!pfdHidden) },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(Modifier.width(2.dp).fillMaxHeight().background(Av.line))
                            Text(if (pfdHidden) "›" else "‹", color = Av.cyan, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.background(Av.panel, RoundedCornerShape(4.dp)).padding(vertical = 10.dp))
                        }
                        mfd(Modifier.weight(1f).fillMaxHeight())
                    }
                    // Upright half: PFD. Flat half: big readouts and controls (map and GNSS one tap away).
                    FlyLayout.TABLETOP -> Column(Modifier.fillMaxSize()) {
                        pfd(Modifier.weight(1f).fillMaxWidth())
                        Box(Modifier.height(2.dp).fillMaxWidth().background(Av.line))
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            PaneTabs(
                                tabs = listOf(TablePane.CONTROLS to "CONTROLS", TablePane.MAP to "MAP", TablePane.FMS to "FMS", TablePane.AROUND to "AROUND", TablePane.CHARTS to "CHARTS", TablePane.GROUND to "TAXI", TablePane.GNSS to "NERDS"),
                                selected = tablePane,
                                onSelect = { tablePane = it }
                            )
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (tablePane) {
                                    TablePane.CONTROLS -> TabletopControls(nav = nav, flight = flight, onOpenQnh = onQnh, onLock = onLock)
                                    TablePane.MAP -> map(Modifier.fillMaxSize())
                                    TablePane.FMS -> FmsPane(nav, Modifier.fillMaxSize())
                                    TablePane.AROUND -> AroundPane(nav, Modifier.fillMaxSize())
                                    TablePane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize())
                                    TablePane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize())
                                    TablePane.GNSS -> gnss(Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                    FlyLayout.SINGLE -> Column(Modifier.fillMaxSize()) {
                        PaneTabs(
                            tabs = listOf(CoverPane.PFD to "PFD", CoverPane.MAP to "MAP", CoverPane.FMS to "FMS", CoverPane.AROUND to "NEAR", CoverPane.CHARTS to "CHART", CoverPane.GROUND to "TAXI", CoverPane.GNSS to "NERDS"),
                            selected = coverPane,
                            onSelect = onCoverPane
                        )
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            when (coverPane) {
                                CoverPane.PFD -> pfd(Modifier.fillMaxSize())
                                CoverPane.MAP -> map(Modifier.fillMaxSize())
                                CoverPane.FMS -> FmsPane(nav, Modifier.fillMaxSize())
                                CoverPane.AROUND -> AroundPane(nav, Modifier.fillMaxSize())
                                CoverPane.CHARTS -> ChartsPane(chartAirports, autoChart, nav, Modifier.fillMaxSize())
                                CoverPane.GROUND -> GroundPane(nav, groundAirports, Modifier.fillMaxSize())
                                CoverPane.GNSS -> gnss(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            // PFD settings keys (ALT, QNH, HDG, ATT, LEVEL, REC, LOCK) belong to the PFD: on the
            // single screen only on the PFD tab; side by side they sit under the PFD half.
            if (layout == FlyLayout.SINGLE && coverPane == CoverPane.PFD) softkeys(Modifier)
        }
    }
}

@Composable
private fun BottomNav(selected: Section, onSelect: (Section) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(Av.panel),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Section.entries.forEach { s ->
            val on = s == selected
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelect(s) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    s.label,
                    color = if (on) Av.green else Av.dim,
                    fontSize = 13.sp,
                    fontFamily = Av.mono,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal
                )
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
            .background(Color(0xE6000000))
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
            Text("NOT FOR NAVIGATION", color = Av.amber, fontSize = 20.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
            Text(
                "Virtual Cockpit is a recreational and educational app. It is not certified avionics and is " +
                    "not a substitute for the aircraft's instruments, charts or the crew.",
                color = Av.text, fontSize = 14.sp, lineHeight = 20.sp
            )
            Text(
                "• Speed is GPS ground speed, not airspeed.\n" +
                    "• Altitude is barometric (set QNH) or GPS; the display shows which.\n" +
                    "• Attitude comes from the phone's sensors and depends on how it is held.\n" +
                    "• GPS, sensors and map data can be wrong, late or missing.",
                color = Av.dim, fontSize = 13.sp, lineHeight = 19.sp
            )
            Text(
                "Follow the airline's rules on device use. Never use this app for navigation or any safety decision.",
                color = Av.text, fontSize = 13.sp, lineHeight = 19.sp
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
            fontSize = 12.sp
        )
        AvButton("GRANT LOCATION PERMISSION", onClick = onRequestPermission)
    }
}
