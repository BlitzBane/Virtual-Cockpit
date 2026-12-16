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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.adityaapte.virtualcockpit.navForUi
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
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

private const val STYLE_URL_DARK_ASSET = "asset://styles/offlinedarkstyle.json"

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
    LaunchedEffect(Unit) { AppStartup.run(ctx, flight) }
    val deck = remember { DeckController().also { c ->
        com.adityaapte.virtualcockpit.TestHooks.deck?.let { n -> DeckMode.entries.firstOrNull { it.name == n } }?.let { c.selectDeck(it) }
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
    val setHudPfd: (Boolean) -> Unit = { hudPfd = it; prefs.edit().putBoolean("hud_pfd", it).apply() }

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
    val world: @Composable (DeckMode, Modifier) -> Unit = { mode, m ->
        when (mode) {
            DeckMode.HUD -> if (hudPfd) Box(m.background(canvasBrush())) {
                PfdCanvas(nav = navUi, modifier = Modifier.fillMaxSize(), inset = hsiInset, onQnhTap = { open(ActiveSheet.Qnh) })
                PfdControlsHandle(onClick = { pfdControls = true }, modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = GlassTouch.pillHeight + GlassTouch.edgeInset + 10.dp))
                // Below the PFD's status line ("NOT FOR NAVIGATION"), above the altitude tape.
                HudPfdToggle(pfd = true, onPfd = setHudPfd, declutter = null, onDeclutter = {},
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 8.dp))
            } else Box(m.background(canvasBrush())) {
                // The HUD deck is the cockpit eye-point: CHASE or WING only. TOWER/TOP picked on the SPOT deck (the
                // camera choice is shared) used to hide the whole HUD here (cover "no symbology", builds 227/233).
                val hudCam = if (spotCam == SpotView.Cam.WING) SpotView.Cam.WING else SpotView.Cam.CHASE
                if (SpotView.supported(ctx)) SpotPane(navUi, Modifier.fillMaxSize(), camOverride = hudCam, showChrome = false)
                OpticalHudOverlay(navUi, Modifier.fillMaxSize(), s.hudDeclutter,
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
                onMapViewReady = { }
            )
            DeckMode.TAXI -> Box(m.background(canvasBrush())) { GroundPane(navUi, groundAirports, Modifier.fillMaxSize()) }
        }
    }

    val fold = rememberFoldingFeature()
    var railW by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().background(canvasBrush())) {
        val layout = stableFlyLayout(flyLayoutFor(fold, maxWidth, compactLand))
        SideEffect { dual = layout == FlyLayout.SIDE_BY_SIDE }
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
                    FlyLayout.SIDE_BY_SIDE -> DualDeck(
                        // One 3D view at a time (two GL views left both halves blank on the Fold): a second
                        // 3D deck shows the map instead.
                        left = { m -> world(s.deck, m) },
                        right = { m -> world(if (s.deck.is3d() && s.rightDeck.is3d()) DeckMode.MAP else s.rightDeck, m) },
                        hinge = fold, onSwap = { deck.swapDecks() },
                    )
                    FlyLayout.TABLETOP -> Column(Modifier.fillMaxSize()) {
                        world(if (s.deck == DeckMode.HUD || s.deck == DeckMode.SPOT) s.deck else DeckMode.HUD, Modifier.weight(1f).fillMaxWidth())
                        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp).glass(GlassShapes.card, GlassElevation.E2)) {
                            TabletopControls(navUi, flight, onOpenQnh = { open(ActiveSheet.Qnh) }, onLock = { deck.lock() },
                                modifier = Modifier.fillMaxSize().padding(bottom = GlassTouch.pillHeight + 8.dp))
                        }
                    }
                    else -> world(s.deck, Modifier.fillMaxSize())
                }
            }
            }

            // ── Pill ──
            if (hasPermission && !s.locked) {
                val vertical = compactLand
                CommandPill(
                    nav = navUi, phase = phase, lens = s.lens, deck = s.deck, recording = navUi.recording, vertical = vertical,
                    onLens = { deck.selectLens(it) }, onDeck = { deck.selectDeck(it) },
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
                    rightDeck = if (layout == FlyLayout.SIDE_BY_SIDE) s.rightDeck else null,
                    onRightDeck = { deck.selectRightDeck(it) },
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
                    onDismiss = { deck.dismissSheet() }, rail = dual,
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
                            SettingsScreen(nav = nav, flight = flight, offlineStyleUri = STYLE_URL_DARK_ASSET,
                                onOpenQnh = { open(ActiveSheet.Qnh) }, onShowNotice = { noticeAccepted = false },
                                modifier = Modifier.weight(1f))
                        }
                        else -> Unit
                    }
                }
            }
            PfdControlsSheet(pfdControls, navUi, flight, onDismiss = { pfdControls = false }, onLock = { pfdControls = false; deck.lock() },
                onNerds = { pfdControls = false; open(ActiveSheet.Nerds) })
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
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    // Full-screen pane (Aditya, 16 Dec): 0 = split, 1 = left deck full screen, 2 = right deck full screen.
    // Reached by dragging the divider to either edge or by its ◀ ▶ buttons; the edge tab brings the split back.
    var full by remember { mutableIntStateOf(prefs.getInt("dual_full", 0)) }
    val setFull: (Int) -> Unit = { full = it; prefs.edit().putInt("dual_full", it).apply() }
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
                Modifier.width(gutter + 12.dp).fillMaxHeight()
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
                Column(Modifier.requiredWidth(36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(36.dp, 44.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { setFull(2) }
                        .semantics { contentDescription = "Right deck full screen" }, contentAlignment = Alignment.Center) { Text("◀", color = G.t.ink, style = GlassType.capsule) }
                    Box(Modifier.size(5.dp, 56.dp).background(G.t.inkFaint, GlassShapes.pill))
                    Box(Modifier.size(36.dp, 44.dp).glass(GlassShapes.pill, GlassElevation.E2).clickable { setFull(1) }
                        .semantics { contentDescription = "Left deck full screen" }, contentAlignment = Alignment.Center) { Text("▶", color = G.t.ink, style = GlassType.capsule) }
                }
            }
            right(Modifier.weight(1f - frac.value).fillMaxHeight().onGloballyPositioned {
                if (com.adityaapte.virtualcockpit.BuildConfig.DEBUG && it.size != lastRight) { lastRight = it.size; android.util.Log.i("VCSmoke", "dual right ${it.size}") }
            })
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


private fun DeckMode.is3d() = this == DeckMode.HUD || this == DeckMode.SPOT

/** HUD ⇄ PFD switch in the HUD deck's top-right corner, plus DECLUTTER while the HUD is shown. */
@Composable
private fun HudPfdToggle(pfd: Boolean, onPfd: (Boolean) -> Unit, declutter: Boolean?, onDeclutter: () -> Unit, modifier: Modifier = Modifier) {
    val t = G.t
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
