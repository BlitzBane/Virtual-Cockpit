package com.adityaapte.virtualcockpit.ui.reimagined

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.adityaapte.virtualcockpit.allowsUpdateBanner
import com.adityaapte.virtualcockpit.navForUi
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.*
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.ui.reimagined.command.CommandPill
import com.adityaapte.virtualcockpit.ui.reimagined.hud.CameraSwitcher
import com.adityaapte.virtualcockpit.ui.reimagined.hud.OpticalHudOverlay
import com.adityaapte.virtualcockpit.ui.reimagined.hud.TelemetryChips
import com.adityaapte.virtualcockpit.ui.reimagined.sheet.GlassSheet
import com.adityaapte.virtualcockpit.ui.reimagined.state.*
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/** Pure hinge split rules (SPEC §5A.4): 30-70 %, detents 33/50/67, below 22 % collapses. */
object HingeSplit {
    val detents = listOf(0.33f, 0.5f, 0.67f)
    const val COLLAPSE = 0.22f
    /** Dragged past 1 - [COLLAPSE]: the left deck goes full screen. */
    const val LEFT_FULL = 1f
    /** null = the right deck goes full screen (left collapsed); [LEFT_FULL] = the left deck does; else a detent. */
    fun settle(fraction: Float): Float? = when {
        fraction < COLLAPSE -> null
        fraction > 1f - COLLAPSE -> LEFT_FULL
        else -> detents.minBy { kotlin.math.abs(it - fraction.coerceIn(0.3f, 0.7f)) }
    }
}

/**
 * GLASS DECK root (SPEC §3): no top bar, no tab bar. World layer + optical HUD + glass chips + the
 * Floating Command Pill + one glass sheet at a time + modal overlays. Shares RouteController,
 * FlightDataSource and every legacy pane with the classic AppRoot.
 */
@Composable
fun GlassDeckRoot(flight: FlightDataSource, hasPermission: Boolean, onRequestPermission: () -> Unit) {
    // Bridge on for every pane composed under this root (set before the first frame reads a token).
    remember { AvThemeState.glassDeck = true; true }
    DisposableEffect(Unit) { onDispose { AvThemeState.glassDeck = false } }
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    remember { NightDimmer.load(ctx); true }
    val nav by flight.navForUi()
    val route = rememberRouteController(flight, nav)
    val navUi = route.navUi(nav)
    com.adityaapte.virtualcockpit.MetarQnhEffect(ctx, flight, navUi)
    LaunchedEffect(Unit) { AppStartup.run(ctx, flight) }
    val deck = remember { DeckController(run {
        fun pane(i: Int, d: DeckMode) = prefs.getString("pane_$i", null)?.let { n -> DeckMode.entries.firstOrNull { it.name == n } } ?: d
        DeckUiState(deck = pane(0, DeckMode.HUD), rightDeck = pane(1, DeckMode.MAP), pane3 = pane(2, DeckMode.CHARTS), pane4 = pane(3, DeckMode.PFD))
    }).also { c ->
        com.adityaapte.virtualcockpit.TestHooks.deck?.let { n -> DeckMode.entries.firstOrNull { it.name == n } }?.let { c.selectDeck(it) }
        com.adityaapte.virtualcockpit.TestHooks.lens?.let { n -> Lens.entries.firstOrNull { it.name == n } }?.let { c.selectLens(it) }
        com.adityaapte.virtualcockpit.TestHooks.sheet?.let { n -> DrawerTile.entries.firstOrNull { it.label == n }?.sheet }?.let { c.open(it) }
    } }
    val s = deck.state
    var noticeAccepted by remember { mutableStateOf(prefs.getBoolean(KEY_NOTICE_ACCEPTED, false)) }
    var spotCam by remember {
        mutableStateOf(runCatching { SpotView.Cam.valueOf(prefs.getString("spot_cam", "CHASE")!!) }.getOrDefault(SpotView.Cam.CHASE))
    }
    var pfdControls by remember { mutableStateOf(false) }
    val demoScope = rememberCoroutineScope()
    // HUD deck shows either the optical HUD or the instruments (PFD), switched in place (Aditya, 16 Dec: a
    // toggle instead of a separate Instruments tab). Kept across launches.
    var hudPfd by remember { mutableStateOf(prefs.getBoolean("hud_pfd", false)) }
    // Pane indices on screen now (set by the layout below): the one-3D-view rule only looks at these.
    var visiblePanes by remember { mutableStateOf(listOf(0)) }
    // Pane index of the user's latest pick from the pill (the one-3D-view rule keeps it).
    var lastPick by remember { mutableStateOf(-1) }
    // Split layouts keep their panes above the command pill (it covered the map's logo and the PFD's heading
    // in a quad pane, Fold test build 271); a single full-screen pane still runs under it.
    var panesAbovePill by remember { mutableStateOf(false) }
    val setHudPfd: (Boolean) -> Unit = {
        hudPfd = it; prefs.edit().putBoolean("hud_pfd", it).apply()
        // HUD back to the 3D view while SPOT shows in another pane: the HUD wins, as for a fresh pick.
        if (!it) deck.panes().indexOf(DeckMode.HUD).takeIf { i -> i >= 0 }?.let { i ->
            deck.keepOneGl(i, visiblePanes, { d -> d == DeckMode.SPOT || d == DeckMode.HUD }, DeckMode.MAP)
        }
    }

    // Back: sheet -> drawer -> lens -> legacy double-back exit (copy verbatim).
    var lastBackMs by remember { mutableLongStateOf(0L) }
    BackHandler {
        if (deck.back() == BackResult.CONSUMED) return@BackHandler
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastBackMs < 2000L) {
            if (!flight.isRecording) { flight.stopDemoIfRunning(); flight.exitRequested = true }
            ctx.findActivity()?.finish()
        } else {
            lastBackMs = now
            android.widget.Toast.makeText(
                ctx,
                if (flight.isRecording) "Back again to exit. Recording keeps running." else "Press back again to exit",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ── Phase engine (same thresholds/predicates as FlyScreen) ──
    val to = navUi.directTo.to
    val la = navUi.lat; val lo = navUi.lon
    val approaching = to != null && la != null && lo != null && navUi.gpsValid &&
        (navUi.vsiFpm ?: 0.0) < -500 && (navUi.groundSpeedKt ?: 0.0) > 80 &&
        com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, to.lat, to.lon) < 60
    val groundAirports = listOfNotNull(navUi.directTo.from, navUi.directTo.to).filter { it.ident != "POS" }
        .map { it.ident to (it.lat to it.lon) }
    val nearRouteAirport = la != null && lo != null && groundAirports.any { (id, p) ->
        com.adityaapte.virtualcockpit.navmath.distanceNm(la, lo, p.first, p.second) < 4.0 && (GroundStore.has(ctx, id) || AipStore.has(ctx, id))
    }
    val chartAirports = listOfNotNull(navUi.directTo.from?.ident, navUi.directTo.to?.ident).filter { it != "POS" }.distinct()
    // Phase comes from FlightDataSource's PhaseMachine (hysteresis, resets on DEMO start/stop). Panels
    // switch only on its edges; the first phase after start-up or a reset is taken silently.
    val phase: FlightPhase? = navUi.phase?.let { FlightPhase.valueOf(it.name) }
    val nearNow by rememberUpdatedState(nearRouteAirport)
    val toNow by rememberUpdatedState(to?.ident)
    var dual by remember { mutableStateOf(false) }
    var chartsAutoFor by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var lastPhase by remember { mutableStateOf<FlightPhase?>(null) }
    LaunchedEffect(phase) {
        val prev = lastPhase
        val next = phase ?: return@LaunchedEffect
        lastPhase = next
        if (prev == null || prev == next) return@LaunchedEffect
        // Legacy GROUND needed a saved taxi map near a route airport: keep that gate.
        val gated = next != FlightPhase.TAXI || nearNow
        // The ILS chart opens by itself once per destination (it reopened on every DEMO approach, build 240).
        val charts = toNow?.let { it != chartsAutoFor && ChartStore.list(ctx, it).isNotEmpty() } == true
        if (gated) deck.onPhaseEdge(prev, next, autoSwitchPanes(ctx), charts, dual)
        if (next == FlightPhase.APPROACH && deck.state.sheet is ActiveSheet.Charts) chartsAutoFor = toNow
    }

    // HSI inset for the Instruments sheet (same as AppRoot).
    val hsiOn = featureOn(AppFeature.HSI_MAP)
    var hsiRange by remember { mutableIntStateOf(prefs.getInt("hsi_range", 20)) }
    var hsiAirports by remember { mutableStateOf<List<Triple<String, Double, Double>>>(emptyList()) }
    val cellLat = la?.let { kotlin.math.round(it * 5).toInt() }
    val cellLon = lo?.let { kotlin.math.round(it * 5).toInt() }
    LaunchedEffect(hsiOn, cellLat, cellLon) {
        val a = navUi.lat; val b = navUi.lon
        if (!hsiOn || a == null || b == null) return@LaunchedEffect
        hsiAirports = runCatching {
            AirportRepository.get(ctx).nearestAirports(a, b, count = 25, radiusDeg = 1.6, types = setOf("large_airport", "medium_airport"))
                .map { (ap, _) -> Triple(ap.icao.orEmpty(), ap.lat, ap.lon) }
        }.getOrDefault(emptyList())
    }
    val hsiTerrain = remember(navUi.directTo.to?.ident, navUi.directTo.from?.ident, hsiOn) { if (hsiOn) TerrainAwareness.points(ctx, navUi) else emptyList() }
    val hsiInset = if (hsiOn) HsiInset(hsiRange, hsiAirports, hsiTerrain) {
        val steps = listOf(5, 10, 20, 40, 80)
        hsiRange = steps[(steps.indexOf(hsiRange).coerceAtLeast(0) + 1) % steps.size]
        prefs.edit().putInt("hsi_range", hsiRange).apply()
    } else null

    // Compact landscape: status bar hidden (same insets code as AppRoot).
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

    val open: (ActiveSheet) -> Unit = { deck.open(it) }
    val world: @Composable (DeckMode, Modifier) -> Unit = { mode, m0 ->
        // Every pane clips its drawing: the HUD horizon (drawn across max(w, h)) ran into the neighbouring
        // tabletop pane (Fold test build 271).
        val m = m0.clipToBounds()
        when (mode) {
            DeckMode.HUD -> if (hudPfd) BoxWithConstraints(m.background(canvasBrush())) {
                // A short pane (cover landscape, quad, tabletop) has no room above the altitude tape: the switch covered
                // the "AUTO · GPS MSL" source label there. Bottom left is free: below the route, beside the rose.
                val shortPane = maxHeight < 560.dp
                PfdCanvas(nav = navUi, modifier = Modifier.fillMaxSize(), inset = hsiInset, onQnhTap = { open(ActiveSheet.Qnh) })
                PfdControlsHandle(onClick = { pfdControls = true }, modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = if (panesAbovePill) 10.dp else GlassTouch.pillHeight + GlassTouch.edgeInset + 10.dp))
                // Tall pane: below the PFD's status line ("NOT FOR NAVIGATION"), above the altitude tape.
                HudPfdToggle(pfd = true, onPfd = setHudPfd, declutter = null, onDeclutter = {}, compact = shortPane,
                    modifier = if (shortPane) Modifier.align(Alignment.BottomStart).padding(8.dp)
                        else Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 8.dp))
            } else Box(m.background(canvasBrush())) {
                // The HUD deck is the cockpit eye-point: CHASE or WING only. TOWER/TOP picked on the SPOT deck (the
                // camera choice is shared) used to hide the whole HUD here (cover "no symbology", builds 227/233).
                val hudCam = if (spotCam == SpotView.Cam.WING) SpotView.Cam.WING else SpotView.Cam.CHASE
                if (SpotView.supported(ctx)) SpotPane(navUi, Modifier.fillMaxSize(), camOverride = hudCam, showChrome = false)
                OpticalHudOverlay(navUi, Modifier.fillMaxSize(), s.hudDeclutter,
                    bottomClear = if (panesAbovePill) 8.dp else 96.dp,
                    onAltTap = { open(ActiveSheet.Qnh) },
                    onHeadingTap = { open(ActiveSheet.Fms) },
                    onSourceTap = { setHudPfd(true) })
                // Cover landscape: the right edge holds the vertical pill, whose phase/DEMO readout covered the
                // DECLUTTER chip (Fold test build 264). The top-left corner is free on the HUD.
                HudPfdToggle(pfd = false, onPfd = setHudPfd, declutter = s.hudDeclutter, onDeclutter = { deck.toggleDeclutter() },
                    modifier = Modifier.align(if (compactLand) Alignment.TopStart else Alignment.TopEnd).padding(GlassTouch.edgeInset))
            }
            DeckMode.SPOT -> Box(m) {
                SpotPane(navUi, Modifier.fillMaxSize(), camOverride = spotCam, showChrome = false)
                Column(Modifier.align(Alignment.TopStart).padding(GlassTouch.edgeInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CameraSwitcher(spotCam, { spotCam = it })
                    TelemetryChips(navUi, onGnss = { open(ActiveSheet.Nerds) })
                }
            }
            DeckMode.MAP -> MapScreen(
                nav = navUi, modifier = m, isActive = true, directTo = route.directTo, navSource = route.navSource,
                onActivateGps = { route.activateGps(nav) }, onUseHdg = { route.useHdg() }, onClearPlan = { route.clearPlan() },
                onMapViewReady = { },
                bottomInset = if (panesAbovePill) 0.dp else GlassTouch.pillHeight + GlassTouch.edgeInset,
            )
            DeckMode.TAXI -> Box(m.background(canvasBrush())) { GroundPane(navUi, groundAirports, Modifier.fillMaxSize()) }
            // Pane-only views for the split / quad layouts.
            DeckMode.PFD -> Box(m.background(canvasBrush())) {
                PfdCanvas(nav = navUi, modifier = Modifier.fillMaxSize(), inset = hsiInset, onQnhTap = { open(ActiveSheet.Qnh) })
                PfdControlsHandle(onClick = { pfdControls = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp))
            }
            DeckMode.CHARTS -> Box(m.background(canvasBrush())) { ChartsPane(chartAirports, null, navUi, Modifier.fillMaxSize()) }
            DeckMode.FMS -> Box(m.background(canvasBrush())) { FmsPane(navUi, Modifier.fillMaxSize()) }
            DeckMode.CONTROLS -> Box(m.padding(8.dp).glass(GlassShapes.card, GlassElevation.E2)) {
                TabletopControls(navUi, flight, onOpenQnh = { open(ActiveSheet.Qnh) }, onLock = { deck.lock() }, modifier = Modifier.fillMaxSize())
            }
        }
    }
    // One 3D (GL) view at a time: two left both halves blank on the Fold. A later 3D pane shows a 2D view instead.
    fun is3dPane(d: DeckMode) = d == DeckMode.SPOT || (d == DeckMode.HUD && !hudPfd)
    fun oneGl(list: List<DeckMode>): List<DeckMode> {
        var seen = false
        return list.map { d ->
            if (!is3dPane(d)) d
            else if (!seen) { seen = true; d }
            else listOf(DeckMode.MAP, DeckMode.PFD, DeckMode.CHARTS, DeckMode.FMS).first { it !in list }
        }
    }
    // Quad split on the unfolded screen (Aditya 16 Dec), remembered.
    var quad by remember { mutableStateOf(prefs.getBoolean("deck_quad", false)) }
    val setQuad: (Boolean) -> Unit = { quad = it; prefs.edit().putBoolean("deck_quad", it).apply() }
    // The four panes are remembered across launches.
    LaunchedEffect(s.deck, s.rightDeck, s.pane3, s.pane4) {
        prefs.edit().putString("pane_0", s.deck.name).putString("pane_1", s.rightDeck.name)
            .putString("pane_2", s.pane3.name).putString("pane_3", s.pane4.name).apply()
    }

    val fold = rememberFoldingFeature()
    var railW by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().background(canvasBrush())) {
        val layout = stableFlyLayout(flyLayoutFor(fold, maxWidth, compactLand))
        SideEffect {
            // Phone / cover landscape is split too, like the standard shell (Aditya 22 Dec: it showed one pane only).
            dual = layout == FlyLayout.SIDE_BY_SIDE || layout == FlyLayout.COMPACT_LANDSCAPE
            // In compact landscape the pill is a side rail, so nothing sits below the panes there either.
            panesAbovePill = s.lens == Lens.FLY && (dual || layout == FlyLayout.TABLETOP)
            visiblePanes = when {
                s.lens != Lens.FLY -> listOf(0)
                layout == FlyLayout.SIDE_BY_SIDE && quad -> listOf(0, 1, 2, 3)
                dual -> listOf(0, 1)
                layout == FlyLayout.TABLETOP -> listOf(0, 1, 3)
                else -> listOf(0)
            }
        }
        // A layout change (unfold, tabletop) can bring two 3D views on screen at once: keep the first, as drawn, and
        // give the other a 2D view in the state too, so the pill names what is shown (tabletop read "HUD | SPOT | MAP"
        // over a PFD, Fold test build 276).
        LaunchedEffect(visiblePanes, s.deck, s.rightDeck, s.pane3, s.pane4, hudPfd) {
            val p = deck.panes()
            // The user's newest 3D pick wins over pane order (tabletop: HUD picked top-left gave way to SPOT, Fold
            // test build 285).
            val keep = lastPick.takeIf { it in visiblePanes && it in p.indices && is3dPane(p[it]) }
                ?: visiblePanes.firstOrNull { it in p.indices && is3dPane(p[it]) } ?: return@LaunchedEffect
            deck.keepOneGl(keep, visiblePanes, ::is3dPane)
        }
        // A pick from the pill: the newest 3D view wins and the other 3D pane falls back to a 2D view.
        fun pick(i: Int, d: DeckMode) {
            val prev = deck.panes().getOrNull(i)
            lastPick = i
            // Picking HUD shows the HUD: it reopened in PFD mode once while the pill said HUD (Fold test, build 274).
            // The PFD has its own pane now.
            if (d == DeckMode.HUD && hudPfd) { hudPfd = false; prefs.edit().putBoolean("hud_pfd", false).apply() }
            when (i) { 0 -> deck.selectDeck(d); 1 -> deck.selectRightDeck(d); else -> deck.selectPane(i, d) }
            deck.keepOneGl(i, visiblePanes, ::is3dPane, prev)
            if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG) android.util.Log.i("VCSmoke", "pick $i=$d prev=$prev hudPfd=$hudPfd -> ${deck.panes()} visible=$visiblePanes")
        }
        if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG) LaunchedEffect(layout, maxWidth, maxHeight) {
            android.util.Log.i("VCSmoke", "glass layout=$layout w=$maxWidth h=$maxHeight compactLand=$compactLand lens=${s.lens} deck=${s.deck}/${s.rightDeck}")
        }
        LaunchedEffect(layout) { flight.setTabletop(layout == FlyLayout.TABLETOP) }
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Compact landscape puts the command pill on the right edge as a rail: keep the decks out from under it
            // (it covered the HUD ALT tape and readout on the cover screen, Fold test build 225).
            // The rail is as wide as its widest item ("APPROACH · DEMO" is ~150 dp): measure it (the HUD altitude
            // tape ran under it in FULL mode, Fold test build 267).
            val railPad = if (compactLand && hasPermission && !s.locked) maxOf(railW, GlassTouch.pillLensWidth) + 16.dp else 0.dp
            Box(Modifier.fillMaxSize().padding(end = railPad)) {
            if (!hasPermission) {
                PermissionGate(onRequestPermission)
            } else when (s.lens) {
                Lens.BRIEF -> Box(Modifier.fillMaxSize().padding(bottom = GlassTouch.pillHeight + 24.dp)) {
                    com.adityaapte.virtualcockpit.ui.reimagined.lens.BriefLens(
                        nav = navUi,
                        onActivate = { route.activateGps(nav) },
                        onLaunch = { deck.selectLens(Lens.FLY) },
                        onClear = { route.clearPlan() },
                        onSetFrom = { route.setFrom(it) },
                        onSetTo = { route.setTo(it) },
                        onSetVia = { route.setVia(it, nav) },
                        onOpenMap = { deck.selectDeck(DeckMode.MAP) },
                    )
                }
                Lens.LOGBOOK -> Box(Modifier.fillMaxSize().padding(bottom = GlassTouch.pillHeight + 24.dp)) {
                    com.adityaapte.virtualcockpit.ui.reimagined.lens.LogbookLens(flight = flight)
                }
                Lens.FLY -> when (layout) {
                    FlyLayout.SIDE_BY_SIDE -> Box(Modifier.fillMaxSize().padding(bottom = if (s.locked) 0.dp else GlassTouch.pillHeight + GlassTouch.edgeInset * 2)) { if (quad) {
                        val p = oneGl(listOf(s.deck, s.rightDeck, s.pane3, s.pane4))
                        QuadDeck(modes = p, content = world, onTwoPanes = { setQuad(false) })
                    } else {
                        val p = oneGl(listOf(s.deck, s.rightDeck))
                        DualDeck(
                            left = { m -> world(p[0], m) },
                            right = { m -> world(p[1], m) },
                            hinge = fold, onSwap = { deck.swapDecks() },
                        )
                    } }
                    // Tabletop (Aditya 16 Dec): the upright half is the same split as unfolded; the flat half is the
                    // control panel beside a pane that shows any view. Each half has its own divider and full screen.
                    FlyLayout.TABLETOP -> Column(Modifier.fillMaxSize()) {
                        val p = oneGl(listOf(s.deck, s.rightDeck, s.pane4))
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            DualDeck(left = { m -> world(p[0], m) }, right = { m -> world(p[1], m) }, hinge = null,
                                onSwap = { deck.swapDecks() }, fullKey = "tt_top_full")
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = GlassTouch.pillHeight + 8.dp)) {
                            DualDeck(left = { m -> world(DeckMode.CONTROLS, m) }, right = { m -> world(p[2], m) }, hinge = null,
                                onSwap = {}, fullKey = "tt_bottom_full")
                        }
                    }
                    // Cover screen or phone in landscape: two panes beside the pill rail. Its own full-screen choice, so a
                    // pane made full screen here doesn't change the unfolded split.
                    FlyLayout.COMPACT_LANDSCAPE -> {
                        val p = oneGl(listOf(s.deck, s.rightDeck))
                        DualDeck(left = { m -> world(p[0], m) }, right = { m -> world(p[1], m) }, hinge = null,
                            onSwap = { deck.swapDecks() }, fullKey = "cl_full")
                    }
                    // The map and the 3D views run behind the pill and keep their own controls clear of it. The other
                    // views stop above it: it covered the PFD's ☰ button (Fold test, build 362).
                    FlyLayout.SINGLE -> {
                        val behindPill = s.deck == DeckMode.HUD || s.deck == DeckMode.SPOT || s.deck == DeckMode.MAP
                        val clear = if (behindPill || s.locked) 0.dp else GlassTouch.pillHeight + GlassTouch.edgeInset * 2
                        world(s.deck, Modifier.fillMaxSize().padding(bottom = clear))
                    }
                }
            }
            }

            // ── Pill ──
            if (hasPermission && !s.locked) {
                val vertical = compactLand
                CommandPill(
                    nav = navUi, phase = phase, lens = s.lens, deck = s.deck, recording = navUi.recording, vertical = vertical,
                    onLens = { deck.selectLens(it) }, onDeck = { pick(0, it) },
                    onRec = { open(ActiveSheet.Recorder) }, onDrawer = { deck.toggleDrawer() },
                    onLock = { deck.lock() }, onDemo = {
                        if (navUi.isDemo) flight.stopDemo()
                        else demoScope.launch {
                            val msg = GroundDemo.startFlight(ctx, flight, navUi, GroundDemo.Kind.SCENIC)
                            if (msg == null) flight.startDemo()
                            else android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                    onSettings = { open(ActiveSheet.Settings) },
                    rightDeck = if (layout == FlyLayout.SIDE_BY_SIDE || layout == FlyLayout.COMPACT_LANDSCAPE) s.rightDeck else null,
                    onRightDeck = { pick(1, it) },
                    panes = when {
                        layout == FlyLayout.SIDE_BY_SIDE && quad -> listOf("TOP LEFT" to s.deck, "TOP RIGHT" to s.rightDeck,
                            "BOTTOM LEFT" to s.pane3, "BOTTOM RIGHT" to s.pane4)
                        layout == FlyLayout.TABLETOP -> listOf("TOP LEFT" to s.deck, "TOP RIGHT" to s.rightDeck, "TABLE" to s.pane4)
                        else -> null
                    },
                    onPane = { i, d -> pick(if (layout == FlyLayout.TABLETOP && i == 2) 3 else i, d) },
                    quad = if (layout == FlyLayout.SIDE_BY_SIDE) quad else null,
                    onQuad = setQuad,
                    modifier = if (vertical) Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)
                        .onGloballyPositioned { c -> railW = with(density) { c.size.width.toDp() } }
                    else Modifier.align(Alignment.BottomCenter).padding(bottom = GlassTouch.edgeInset)
                )
            }

            // ── Deck Drawer ──
            if (s.drawerOpen) DeckDrawer(
                isDemo = navUi.isDemo,
                onPick = { tile ->
                    when (tile) {
                        DrawerTile.STOP_DEMO -> { deck.closeDrawer(); flight.stopDemo() }
                        // The three demos at the plan's airport on its real taxiways (Aditya 16 Dec), as in the PFD controls.
                        DrawerTile.DEMO_TAKEOFF, DrawerTile.DEMO_SCENIC, DrawerTile.DEMO_LANDING -> {
                            deck.closeDrawer()
                            if (navUi.isDemo) flight.stopDemo()
                            val kind = when (tile) {
                                DrawerTile.DEMO_TAKEOFF -> GroundDemo.Kind.DEPARTURE
                                DrawerTile.DEMO_SCENIC -> GroundDemo.Kind.SCENIC
                                else -> GroundDemo.Kind.ARRIVAL
                            }
                            demoScope.launch {
                                val msg = GroundDemo.startFlight(ctx, flight, navUi, kind) ?: "No airport found: pick a flight on PLAN"
                                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                        DrawerTile.LOCK -> deck.lock()
                        else -> tile.sheet?.let(open)
                    }
                },
                onDismiss = { deck.closeDrawer() },
            )

            // ── Sheets ──
            val sheet = s.sheet
            when (sheet) {
                ActiveSheet.None -> Unit
                ActiveSheet.Qnh -> QnhSheet(nav = nav, flight = flight, onDismiss = { deck.dismissSheet() })
                else -> GlassSheet(
                    title = sheet.title, detent = s.detent, onDetent = { deck.setDetent(it) },
                    onDismiss = { deck.dismissSheet() }, rail = dual && !compactLand,
                    // Sheets stop short of the Command Pill, so the nav is never covered (build 240: the
                    // auto-opened ILS chart hid it). Vertical pill in compact landscape: keep its column free.
                    modifier = when {
                        !hasPermission || s.locked -> Modifier
                        compactLand -> Modifier.padding(end = GlassTouch.pillHeight + GlassTouch.edgeInset + 8.dp)
                        else -> Modifier.padding(bottom = GlassTouch.pillHeight + GlassTouch.edgeInset + 8.dp)
                    },
                ) {
                    val m = Modifier.fillMaxSize()
                    when (sheet) {
                        ActiveSheet.Fms -> FmsPane(navUi, m)
                        ActiveSheet.Nearest -> AroundPane(navUi, m)
                        is ActiveSheet.Charts -> ChartsPane(chartAirports, sheet.auto, navUi, m)
                        ActiveSheet.Taxi -> GroundPane(navUi, groundAirports, m)
                        ActiveSheet.Nerds -> NerdsPane(nav = nav, flight = flight, modifier = m)
                        ActiveSheet.RawData -> RawDataScreen(nav = nav, flight = flight, modifier = m)
                        ActiveSheet.Recorder -> RecordingsScreen(nav = nav, flight = flight, onClose = { deck.dismissSheet() }, modifier = m)
                        ActiveSheet.OfflineMaps -> BasemapPacksScreen(onClose = { deck.dismissSheet() }, modifier = m)
                        ActiveSheet.Satellite -> SceneryPane(m)
                        ActiveSheet.Settings -> Column(m) {
                            SettingsScreen(nav = nav, flight = flight,
                                onOpenQnh = { open(ActiveSheet.Qnh) }, onShowNotice = { noticeAccepted = false },
                                modifier = Modifier.weight(1f))
                        }
                        else -> Unit
                    }
                }
            }
            PfdControlsSheet(pfdControls, navUi, flight, onDismiss = { pfdControls = false }, onLock = { pfdControls = false; deck.lock() },
                onNerds = { pfdControls = false; open(ActiveSheet.Nerds) })
            com.adityaapte.virtualcockpit.UpdateBanner(
                allowed = hasPermission && noticeAccepted && !s.locked && s.sheet == ActiveSheet.None && nav.allowsUpdateBanner(),
                modifier = Modifier.align(Alignment.TopCenter)
            )
            if (s.locked) LockOverlay(onUnlock = { deck.unlock() })
            if (!noticeAccepted) SafetyNotice(onAccept = {
                prefs.edit().putBoolean(KEY_NOTICE_ACCEPTED, true).apply()
                noticeAccepted = true
            })
        }
        // Warm Night cockpit dimmer (touch-transparent).
        val dim = NightDimmer.overlayAlpha
        if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
    }
}

/** Unfolded dual deck: draggable hinge-aware split (tap = swap, double-tap = 50/50, collapse < 22 %). */
@Composable
private fun DualDeck(
    left: @Composable (Modifier) -> Unit,
    right: @Composable (Modifier) -> Unit,
    hinge: androidx.window.layout.FoldingFeature?,
    onSwap: () -> Unit,
    fullKey: String = "dual_full",
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    // Full-screen pane (Aditya, 16 Dec): 0 = split, 1 = left deck full screen, 2 = right deck full screen.
    // Reached by dragging the divider to either edge or by its ◀ ▶ buttons; the edge tab brings the split back.
    var full by remember(fullKey) { mutableIntStateOf(prefs.getInt(fullKey, 0)) }
    val setFull: (Int) -> Unit = { full = it; prefs.edit().putInt(fullKey, it).apply() }
    val frac = remember { Animatable(0.5f) }
    val scope = rememberCoroutineScope()
    val spec = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
    var lastLeft = remember { androidx.compose.ui.unit.IntSize.Zero }
    var lastRight = remember { androidx.compose.ui.unit.IntSize.Zero }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val density = LocalDensity.current
        // Hinge gutter width from the folding feature (occluding hinge), at least the crease clearance.
        // Fold: the hinge does not hide pixels (bounds width 0), so the gutter is just a thin grab bar.
        // Only a VERTICAL hinge separates a left/right split. In unfolded landscape the Fold reports a horizontal
        // hinge (bounds 2504 px wide, 0 high): its width became the gutter and left both decks 0 px wide
        // (Fold test build 233, VCSmoke "dual left 0 x 2138").
        val vertical = hinge?.orientation == androidx.window.layout.FoldingFeature.Orientation.VERTICAL
        val gutter = with(density) { (if (vertical) hinge?.bounds?.width() ?: 0 else 0).toFloat().toDp() }
        if (full != 0) {
            val leftFull = full == 1
            // The pane gives up a 52 dp gutter on the side the other half was, and the restore tab lives there:
            // over the pane it covered the HUD altitude readout (smoke 260), the DECLUTTER chip (264) and the top of
            // the altitude tape (267).
            val gutterW = 52.dp
            if (leftFull) left(Modifier.fillMaxSize().padding(end = gutterW)) else right(Modifier.fillMaxSize().padding(start = gutterW))
            Box(Modifier.align(if (leftFull) Alignment.CenterEnd else Alignment.CenterStart).width(gutterW).fillMaxHeight()
                .background(canvasBrush()))
            Column(Modifier.align(if (leftFull) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 4.dp).width(44.dp).heightIn(min = 120.dp)
                .clip(GlassShapes.pill).background(G.t.ink.copy(alpha = 0.92f))
                .border(1.5.dp, Color.Black.copy(alpha = 0.35f), GlassShapes.pill)
                .semantics(mergeDescendants = true) { contentDescription = "Back to split screen"; role = androidx.compose.ui.semantics.Role.Button }
                .clickable { setFull(0); scope.launch { frac.snapTo(if (leftFull) 0.67f else 0.33f); frac.animateTo(0.5f, spec) } }
                .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(if (leftFull) "◀" else "▶", color = Color.Black, style = GlassType.capsule)
                Text("SPLIT", color = Color.Black, style = GlassType.capsule.copy(fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp)))
            }
            return@BoxWithConstraints
        }
        Row(Modifier.fillMaxSize()) {
            left(Modifier.weight(frac.value).fillMaxHeight().onGloballyPositioned {
                if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG && it.size != lastLeft) { lastLeft = it.size; android.util.Log.i("VCSmoke", "dual left ${it.size} hinge=${hinge?.bounds}") }
            })
            Box(
                Modifier.width(maxOf(gutter, 0.dp) + 24.dp).fillMaxHeight().background(G.t.canvasBottom)
                    .pointerInput(wPx) {
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { ch, dx -> ch.consume(); scope.launch { frac.snapTo((frac.value + dx / wPx).coerceIn(0.08f, 0.92f)) } },
                            onDragEnd = {
                                when (val target = HingeSplit.settle(frac.value)) {
                                    null -> { setFull(2); scope.launch { frac.snapTo(0.5f) } }
                                    HingeSplit.LEFT_FULL -> { setFull(1); scope.launch { frac.snapTo(0.5f) } }
                                    else -> scope.launch { frac.animateTo(target, spec) }
                                }
                            }
                        )
                    }
                    .pointerInput(Unit) { detectTapGestures(onTap = { onSwap() }, onDoubleTap = { scope.launch { frac.animateTo(0.5f, spec) } }) }
                    .semantics { contentDescription = "Deck split: drag to resize or to an edge for full screen, tap to swap, double-tap to centre" },
                contentAlignment = Alignment.Center
            ) {
                // ◀ gives the right deck the whole screen, ▶ the left one (same as dragging to that edge).
                // Inside the 24 dp divider: the 36 dp buttons hung over both panes' edges (Fold screenshot, build 271).
                Column(Modifier.width(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(22.dp, 44.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { setFull(2) }
                        .semantics { contentDescription = "Right deck full screen" }, contentAlignment = Alignment.Center) { Text("◀", color = G.t.ink, style = GlassType.capsule) }
                    Box(Modifier.size(5.dp, 56.dp).background(G.t.inkFaint, GlassShapes.pill))
                    Box(Modifier.size(22.dp, 44.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { setFull(1) }
                        .semantics { contentDescription = "Left deck full screen" }, contentAlignment = Alignment.Center) { Text("▶", color = G.t.ink, style = GlassType.capsule) }
                }
            }
            right(Modifier.weight(1f - frac.value).fillMaxHeight().onGloballyPositioned {
                if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG && it.size != lastRight) { lastRight = it.size; android.util.Log.i("VCSmoke", "dual right ${it.size}") }
            })
        }
    }
}

/**
 * Four panes (Aditya 16 Dec, unfolded): a vertical and a horizontal divider, each draggable (20-80 %), and a hub
 * where they cross. Tap the hub for full screen of one pane or back to two panes; a full-screen pane gives up a
 * gutter on its right for the restore tab, as in [DualDeck]. Dividers take only drags on themselves, so maps and
 * 3D inside the panes keep their own gestures. The full-screen pane is remembered (pref "quad_full").
 */
@Composable
private fun QuadDeck(modes: List<DeckMode>, content: @Composable (DeckMode, Modifier) -> Unit, onTwoPanes: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    var full by remember { mutableIntStateOf(prefs.getInt("quad_full", -1)) }
    val setFull: (Int) -> Unit = { full = it; prefs.edit().putInt("quad_full", it).apply() }
    var fx by remember { mutableFloatStateOf(prefs.getFloat("quad_fx", 0.5f)) }
    var fy by remember { mutableFloatStateOf(prefs.getFloat("quad_fy", 0.5f)) }
    var hubMenu by remember { mutableStateOf(false) }
    val names = listOf("Top left", "Top right", "Bottom left", "Bottom right")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat(); val hPx = constraints.maxHeight.toFloat()
        if (full in 0..3) {
            val gutterW = 52.dp
            content(modes[full], Modifier.fillMaxSize().padding(end = gutterW))
            Box(Modifier.align(Alignment.CenterEnd).width(gutterW).fillMaxHeight().background(canvasBrush()))
            Column(Modifier.align(Alignment.CenterEnd).padding(horizontal = 4.dp).width(44.dp).heightIn(min = 120.dp)
                .clip(GlassShapes.pill).background(G.t.ink.copy(alpha = 0.92f))
                .border(1.5.dp, Color.Black.copy(alpha = 0.35f), GlassShapes.pill)
                .semantics(mergeDescendants = true) { contentDescription = "Back to quad split"; role = androidx.compose.ui.semantics.Role.Button }
                .clickable { setFull(-1) }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("▦", color = Color.Black, style = GlassType.capsule)
                Text("QUAD", color = Color.Black, style = GlassType.capsule.copy(fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp)))
            }
            return@BoxWithConstraints
        }
        val bar = 12.dp
        val vDrag = Modifier.pointerInput(wPx) {
            detectHorizontalDragGestures(onDragEnd = { prefs.edit().putFloat("quad_fx", fx).apply() }) { ch, dx -> ch.consume(); fx = (fx + dx / wPx).coerceIn(0.2f, 0.8f) }
        }
        val hDrag = Modifier.pointerInput(hPx) {
            detectVerticalDragGestures(onDragEnd = { prefs.edit().putFloat("quad_fy", fy).apply() }) { ch, dy -> ch.consume(); fy = (fy + dy / hPx).coerceIn(0.2f, 0.8f) }
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(fy).fillMaxWidth()) {
                content(modes[0], Modifier.weight(fx).fillMaxHeight())
                Box(Modifier.width(bar).fillMaxHeight().then(vDrag), contentAlignment = Alignment.Center) { Box(Modifier.size(4.dp, 40.dp).background(G.t.inkFaint, GlassShapes.pill)) }
                content(modes[1], Modifier.weight(1f - fx).fillMaxHeight())
            }
            Box(Modifier.height(bar).fillMaxWidth().then(hDrag), contentAlignment = Alignment.Center) { Box(Modifier.size(40.dp, 4.dp).background(G.t.inkFaint, GlassShapes.pill)) }
            Row(Modifier.weight(1f - fy).fillMaxWidth()) {
                content(modes[2], Modifier.weight(fx).fillMaxHeight())
                Box(Modifier.width(bar).fillMaxHeight().then(vDrag), contentAlignment = Alignment.Center) { Box(Modifier.size(4.dp, 40.dp).background(G.t.inkFaint, GlassShapes.pill)) }
                content(modes[3], Modifier.weight(1f - fx).fillMaxHeight())
            }
        }
        // Hub where the dividers cross: tap for full screen of a pane or back to two panes.
        val density = LocalDensity.current
        val hub = 40.dp
        val x = with(density) { (fx * (wPx - bar.toPx()) + bar.toPx() / 2).toDp() } - hub / 2
        val y = with(density) { (fy * (hPx - bar.toPx()) + bar.toPx() / 2).toDp() } - hub / 2
        Box(Modifier.offset(x, y).size(hub).clip(GlassShapes.pill).glass(GlassShapes.pill, GlassElevation.E3)
            .clickable { hubMenu = true }.semantics { contentDescription = "Quad layout menu" }, contentAlignment = Alignment.Center) {
            Text("▦", color = G.t.ink, style = GlassType.capsule)
            DropdownMenu(hubMenu, onDismissRequest = { hubMenu = false }) {
                names.forEachIndexed { i, n ->
                    DropdownMenuItem(text = { Text("Full screen: $n (${modes[i].label})") }, onClick = { hubMenu = false; setFull(i) })
                }
                DropdownMenuItem(text = { Text("Centre the dividers") }, onClick = { hubMenu = false; fx = 0.5f; fy = 0.5f
                    prefs.edit().putFloat("quad_fx", fx).putFloat("quad_fy", fy).apply() })
                DropdownMenuItem(text = { Text("◫  Two panes") }, onClick = { hubMenu = false; onTwoPanes() })
            }
        }
    }
}

enum class DrawerTile(val label: String, val sheet: ActiveSheet?) {
    FMS("FMS", ActiveSheet.Fms), NEAREST("Nearest", ActiveSheet.Nearest), CHARTS("Charts", ActiveSheet.Charts()),
    TAXI("Taxi", ActiveSheet.Taxi), NERDS("Nerds", ActiveSheet.Nerds), RAW("Raw GNSS", ActiveSheet.RawData),
    RECORDER("Recorder", ActiveSheet.Recorder), SCENERY("Scenery", ActiveSheet.Satellite),
    QNH("QNH", ActiveSheet.Qnh), DEMO_TAKEOFF("Taxi & take-off", null), DEMO_SCENIC("Scenic flight", null),
    DEMO_LANDING("Landing & taxi in", null), STOP_DEMO("Stop demo", null), LOCK("Lock", null),
    OFFLINE("Offline maps", ActiveSheet.OfflineMaps), SETTINGS("Settings", ActiveSheet.Settings),
}

@Composable
private fun DeckDrawer(isDemo: Boolean, onPick: (DrawerTile) -> Unit, onDismiss: () -> Unit) {
    val t = G.t
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) { detectTapGestures { onDismiss() } },
        contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.padding(GlassTouch.edgeInset).padding(bottom = GlassTouch.pillHeight + 12.dp).widthIn(max = 560.dp).fillMaxWidth()
                .glass(GlassShapes.card, GlassElevation.E3, strong = true).pointerInput(Unit) { detectTapGestures { } }.padding(14.dp)
        ) {
            Text("DECK", style = GlassType.label, color = t.inkDim)
            Spacer(Modifier.height(8.dp))
            LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.heightIn(max = 340.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val demos = setOf(DrawerTile.DEMO_TAKEOFF, DrawerTile.DEMO_SCENIC, DrawerTile.DEMO_LANDING)
                items(DrawerTile.entries.filter { if (isDemo) it !in demos else it != DrawerTile.STOP_DEMO }) { tile ->
                    val label = tile.label
                    Box(Modifier.heightIn(min = 56.dp).glass(GlassShapes.chip, GlassElevation.E1).clickable { onPick(tile) }
                        .semantics { contentDescription = label }.padding(8.dp), contentAlignment = Alignment.Center) {
                        Text(label, style = GlassType.capsule, color = t.ink)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            ThemeRow(ctx)
            if (GlassTheme.current == GlassTheme.WARM_NIGHT) {
                Text("COCKPIT DIMMER", style = GlassType.capsule, color = t.inkDim)
                Slider(NightDimmer.level, { NightDimmer.set(ctx, it) }, valueRange = 0.15f..1f)
            }
        }
    }
}

@Composable
private fun ThemeRow(ctx: Context) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassTheme.entries.forEach { th ->
            val on = GlassTheme.current == th
            Box(Modifier.weight(1f).heightIn(min = 48.dp).glass(GlassShapes.chip, GlassElevation.E1)
                .then(if (on) Modifier.background(G.t.guidanceGlow, GlassShapes.chip) else Modifier)
                .clickable { AvThemeState.set(ctx, th.legacy) }.semantics { contentDescription = "${th.label} theme" },
                contentAlignment = Alignment.Center) { Text(th.label, style = GlassType.capsule, color = G.t.ink) }
        }
    }
}

@Composable
private fun SheetButton(label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).glass(GlassShapes.chip, GlassElevation.E1).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center) { Text(label, style = GlassType.capsule, color = G.t.ink) }
}



/** HUD ⇄ PFD switch in the HUD deck's top-right corner, plus DECLUTTER while the HUD is shown. */
@Composable
private fun HudPfdToggle(pfd: Boolean, onPfd: (Boolean) -> Unit, declutter: Boolean?, onDeclutter: () -> Unit, modifier: Modifier = Modifier,
                         compact: Boolean = false) {
    val t = G.t
    // On the HUD: one small chip with a menu. The HUD|PFD switch and the DECLUTTER button covered the speed tape on
    // the cover in landscape and the heading tape's bug in a narrow pane (Fold test, build 274).
    if (declutter != null) {
        var open by remember { mutableStateOf(false) }
        Box(modifier) {
            Box(Modifier.size(48.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { open = true }
                .semantics { contentDescription = "HUD options" }, contentAlignment = Alignment.Center) {
                Text("HUD▾", style = GlassType.capsule, color = t.inkDim)
            }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("Show PFD instead") }, onClick = { open = false; onPfd(true) })
                DropdownMenuItem(text = { Text(if (declutter) "Full HUD" else "Declutter HUD") }, onClick = { open = false; onDeclutter() })
            }
        }
        return
    }
    // Short PFD pane: one small chip that goes back to the HUD.
    if (compact) {
        Box(modifier.size(48.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { onPfd(false) }
            .semantics { contentDescription = "Show HUD" }, contentAlignment = Alignment.Center) {
            Text("HUD", style = GlassType.capsule, color = t.inkDim)
        }
        return
    }
    // A column, not a row: side by side it reached the heading box on the cover and in the split (build 261).
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        Row(Modifier.glass(GlassShapes.pill, GlassElevation.E2).padding(3.dp)) {
            listOf(false to "HUD", true to "PFD").forEach { (v, label) ->
                val on = v == pfd
                Box(
                    Modifier.heightIn(min = 40.dp).widthIn(min = 56.dp).clip(GlassShapes.pill)
                        .background(if (on) t.ink.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable { onPfd(v) }
                        .semantics { contentDescription = "Show $label" },
                    contentAlignment = Alignment.Center
                ) { Text(label, style = GlassType.capsule, color = if (on) t.ink else t.inkDim) }
            }
        }
        if (declutter != null) Box(
            Modifier.heightIn(min = 40.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { onDeclutter() }
                .semantics { contentDescription = if (declutter) "Show full HUD" else "Declutter HUD" }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) { Text(if (declutter) "FULL" else "DECLUTTER", style = GlassType.capsule, color = t.inkDim) }
    }
}
