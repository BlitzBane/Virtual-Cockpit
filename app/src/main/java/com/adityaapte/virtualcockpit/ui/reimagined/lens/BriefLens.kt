package com.adityaapte.virtualcockpit.ui.reimagined.lens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.*
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlin.math.roundToInt

/** Pure brief maths (JVM-tested). */
object BriefMath {
    /** Route length along from -> via -> to, NM. */
    fun routeNm(points: List<Waypoint>): Double =
        (0 until (points.size - 1).coerceAtLeast(0)).sumOf { distanceNm(points[it].lat, points[it].lon, points[it + 1].lat, points[it + 1].lon) }

    /** Estimated time en route at the planning speed, "2h 05m". */
    fun ete(nm: Double, tasKt: Int = PLAN_TAS_KT): String {
        val min = (nm / tasKt * 60).roundToInt()
        return "%dh %02dm".format(min / 60, min % 60)
    }

    /** Initial great-circle course, degrees true 0..359. */
    fun courseDeg(a: Waypoint, b: Waypoint): Int {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat); val dl = Math.toRadians(b.lon - a.lon)
        val y = Math.sin(dl) * Math.cos(p2)
        val x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
        return ((Math.toDegrees(Math.atan2(y, x)) + 360) % 360).roundToInt() % 360
    }
}

/**
 * BRIEF lens (SPEC §5.4, mockup 03): editorial mission hero (route, stats, swap, search), tactile
 * pre-flight checklist cards and the LAUNCH FLIGHT DECK CTA. The saved-flights carousel, boarding
 * pass scan, Flight Pack, procedures, airways/direct/as-flown and weather stay the legacy PlanScreen
 * logic, hosted untitled below (unfolded: right column). Callbacks are the same as AppRoot's.
 */
/** What the Brief shows: setting up a new flight, the flight being prepared, or the saved-flight library. */
private enum class BriefView { SETUP, FLIGHT, LIBRARY }

/**
 * Brief (Aditya 16 Dec): one clear path. SET UP a flight (boarding pass, or search by flight number / airports),
 * then the one next step for it (download the Flight Pack, then launch), with the rest folded away. Saved flights
 * live in a searchable LIBRARY instead of being stacked on the page.
 */
@Composable
fun BriefLens(
    nav: NavData,
    onActivate: () -> Unit,
    onLaunch: () -> Unit,
    onClear: () -> Unit,
    onSetFrom: (Waypoint) -> Unit,
    onSetTo: (Waypoint) -> Unit,
    onSetVia: (List<Waypoint>) -> Unit,
    onOpenMap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val dt = nav.directTo
    val plans by FlightPlanStore.plans(ctx).collectAsState()
    val packs by FlightPackDownloader.state.collectAsState()
    val uiPrefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    var selectedId by remember { mutableStateOf(uiPrefs.getString("plan_selected", null)) }
    fun matches(p: FlightPlan) = p.to.ident == dt.to?.ident && (p.from.ident == dt.from?.ident || dt.from?.ident == "POS")
    val navActive = dt.isActive && nav.navSource == com.adityaapte.virtualcockpit.flightdata.NavSource.GPS
    val all = plans.orEmpty()
    val current = all.firstOrNull { it.id == selectedId } ?: all.firstOrNull { matches(it) }
    val load: (FlightPlan) -> Unit = { p -> if (!matches(p)) { onSetFrom(p.from); onSetTo(p.to); onSetVia(p.activeVia) } }
    val select: (FlightPlan) -> Unit = { p ->
        selectedId = p.id; uiPrefs.edit().putString("plan_selected", p.id).apply()
        if (!navActive) load(p)
    }
    var view by rememberSaveable { mutableStateOf(
        TestHooks.brief?.let { n -> BriefView.entries.firstOrNull { it.name == n } }
            ?: if (current == null) BriefView.SETUP else BriefView.FLIGHT) }
    val shown = if (view == BriefView.FLIGHT && current == null) BriefView.SETUP else view
    val scanner = rememberPassScanner { p -> select(p); view = BriefView.FLIGHT }
    var fetching by remember { mutableStateOf<String?>(null) }

    // A route picked elsewhere (map, FMS) becomes a saved flight, as on the Plan screen.
    LaunchedEffect(dt.from?.ident, dt.to?.ident) {
        val f = dt.from; val t = dt.to
        if (f != null && t != null && f.ident != "POS" && FlightPlanStore.all(ctx).none { it.from.ident == f.ident && it.to.ident == t.ident })
            FlightPlanStore.add(ctx, FlightPlan(FlightPlanStore.newId(), f, t))
    }
    // Keep GPS NAV's fixes in step with the flight's airway route.
    LaunchedEffect(current?.id, current?.activeVia, dt.from?.ident) {
        val p = current
        if (p != null && matches(p) && dt.from?.ident != "POS" && dt.via != p.activeVia) onSetVia(p.activeVia)
    }

    fetching?.let { icao -> ChartFetchScreen(icao = icao, onClose = { fetching = null }, modifier = modifier); return }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(GlassTouch.edgeInset),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Header: where you are, and the two ways to move (never more than two text actions).
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when (shown) { BriefView.SETUP -> "Set up a flight"; BriefView.FLIGHT -> "Your flight"; BriefView.LIBRARY -> "Library" },
                    style = GlassType.headline, color = G.t.ink, modifier = Modifier.weight(1f))
                when (shown) {
                    BriefView.SETUP -> {
                        if (current != null) TextAction("Back to ${current.title}") { view = BriefView.FLIGHT }
                        if (all.isNotEmpty()) TextAction("Library (${all.size})") { view = BriefView.LIBRARY }
                    }
                    BriefView.FLIGHT -> {
                        TextAction("New flight") { view = BriefView.SETUP }
                        TextAction("Library (${all.size})") { view = BriefView.LIBRARY }
                    }
                    BriefView.LIBRARY -> {
                        TextAction("New flight") { view = BriefView.SETUP }
                        if (current != null) TextAction("Done") { view = BriefView.FLIGHT }
                    }
                }
            }
            when (shown) {
                BriefView.SETUP -> SetupFlight(wide, scanner) { p -> FlightPlanStore.add(ctx, p).also { select(it) }; view = BriefView.FLIGHT }
                BriefView.FLIGHT -> current?.let { p ->
                    val onPhone = remember(p, packs) { FlightPackDownloader.status(ctx, p) }
                    val pack = packs[p.id]?.takeIf { it.running || it.failed > 0 } ?: onPhone
                    PackAutoStart(p, pack)
                    val launch = { select(p); load(p); onActivate(); onLaunch() }
                    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            FlightHeader(nav, p, active = navActive && matches(p))
                            NextStep(nav, p, pack, launch)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            MoreAboutFlight(nav, p, pack, onOpenMap) { fetching = it }
                        }
                    } else {
                        FlightHeader(nav, p, active = navActive && matches(p))
                        NextStep(nav, p, pack, launch)
                        MoreAboutFlight(nav, p, pack, onOpenMap) { fetching = it }
                    }
                }
                BriefView.LIBRARY -> Library(all, current, navActive, ::matches,
                    onOpen = { p -> select(p); view = BriefView.FLIGHT },
                    onDelete = { p ->
                        FlightPlanStore.delete(ctx, p.id)
                        if (matches(p)) onClear()
                        if (selectedId == p.id) { selectedId = null; uiPrefs.edit().remove("plan_selected").apply() }
                    })
            }
        }
    }
}

/** Two ways in, side by side when wide: the boarding pass (primary) or a search. */
@Composable
private fun SetupFlight(wide: Boolean, scanner: PassScanner, onCreate: (FlightPlan) -> Unit) {
    val t = G.t
    val pass: @Composable (Modifier) -> Unit = { m ->
        Column(m.glass(GlassShapes.card, GlassElevation.E3).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("BOARDING PASS", style = GlassType.label, color = t.guidance)
            Text("Scan the barcode. The flight, route, date and seat fill in by themselves.", style = GlassType.body, color = t.ink)
            PrimaryButton(if (scanner.scanning) "Reading the barcode…" else "Scan boarding pass", enabled = !scanner.scanning) { scanner.scan() }
            TextAction("Choose an image or PDF instead", enabled = !scanner.scanning) { scanner.fromFile() }
            scanner.msg?.let { (ok, m) -> Text(m, style = GlassType.body, color = if (ok) t.valid else t.caution) }
            Text("Read on the phone. The image and your name are not kept.", style = GlassType.capsule, color = t.inkDim)
        }
    }
    val search: @Composable (Modifier) -> Unit = { m ->
        Column(m.glass(GlassShapes.card, GlassElevation.E2).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("OR SEARCH", style = GlassType.label, color = t.inkDim)
            Text("Type the flight number, or pick the airports by code, name or city.", style = GlassType.body, color = t.ink)
            NewFlight(saveLabel = "CREATE FLIGHT", onSave = onCreate)
        }
    }
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { pass(Modifier.weight(1f)); search(Modifier.weight(1f)) }
    else { pass(Modifier.fillMaxWidth()); search(Modifier.fillMaxWidth()) }
}

/** The flight at a glance: route, names, distance, time, course, flight number, date, seat. */
@Composable
private fun FlightHeader(nav: NavData, p: FlightPlan, active: Boolean) {
    val t = G.t
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E3).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(listOfNotNull(p.flight, p.date, p.seat?.let { "Seat $it" }, if (active) "GPS NAV ACTIVE" else null).joinToString("  ·  ").ifBlank { "FLIGHT" },
            style = GlassType.label, color = t.guidance, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(p.from.ident, style = GlassType.bigNumeral, color = t.ink)
            Text("→", style = GlassType.title, color = t.inkDim)
            Text(p.to.ident, style = GlassType.bigNumeral, color = t.ink)
        }
        Text("${p.from.name}  →  ${p.to.name}", style = GlassType.body, color = t.inkDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val nm = routeNm(p)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Stat("%,d".format(nm.roundToInt()), "NM", Modifier.weight(1f))
            Stat(eteText(nm), "EST TIME", Modifier.weight(1f))
            Stat("%03d°".format(BriefMath.courseDeg(p.from, p.to)), "COURSE", Modifier.weight(1f))
        }
    }
}

/** The one thing to do next: download the Flight Pack, then launch. */
@Composable
private fun NextStep(nav: NavData, p: FlightPlan, pack: FlightPackDownloader.PackState, onLaunch: () -> Unit) {
    val t = G.t
    val ctx = LocalContext.current
    val ready = pack.done == pack.steps.size && pack.failed == 0
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E3).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!ready) {
            Text("NEXT · FLIGHT PACK", style = GlassType.label, color = t.guidance)
            Text("Charts, taxi maps, terrain, weather and the route map, so everything works in airplane mode.",
                style = GlassType.body, color = t.ink)
            val frac = if (pack.steps.isEmpty()) 0f else pack.done.toFloat() / pack.steps.size
            androidx.compose.material3.LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(6.dp),
                color = if (pack.failed > 0) t.caution else t.guidance, trackColor = t.inkFaint)
            val now = pack.steps.firstOrNull { it.st == FlightPackDownloader.St.RUNNING }?.title
            Text(when {
                pack.running -> "${pack.done} of ${pack.steps.size}" + (now?.let { " · $it" } ?: "")
                pack.failed > 0 -> "${pack.failed} step(s) failed. They retry by themselves; or retry now."
                pack.done > 0 -> "${pack.done} of ${pack.steps.size} on the phone"
                else -> "Not downloaded yet. Use Wi-Fi."
            }, style = GlassType.body, color = if (pack.failed > 0) t.caution else t.inkDim)
            PrimaryButton(when { pack.running -> "Downloading…"; pack.failed > 0 -> "Retry failed steps"; else -> "Download Flight Pack" },
                enabled = !pack.running) { FlightPackDownloader.start(ctx, p) }
            Accordion("DETAILS  ·  ${pack.done}/${pack.steps.size}") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { PackSteps(pack) } }
            TextAction("Launch without the pack") { onLaunch() }
        } else {
            Text("READY TO FLY", style = GlassType.label, color = t.valid)
            Text("Flight Pack on the phone ✓  Turn on airplane mode once seated; keep location on.", style = GlassType.body, color = t.ink)
            LaunchCta(enabled = true, onClick = onLaunch)
            if (nav.lat == null) Text("GPS NAV starts once the phone has a fix (sit by a window).", style = GlassType.body, color = t.inkDim)
            TextAction("Update the pack") { FlightPackDownloader.start(ctx, p, force = true) }
        }
    }
}

/** Everything else, folded: route, aircraft, weather, charts and ATC, the pre-flight checklist. */
@Composable
private fun MoreAboutFlight(nav: NavData, p: FlightPlan, pack: FlightPackDownloader.PackState, onOpenMap: () -> Unit, onBrowse: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Accordion("ROUTE  ·  " + when (p.mode) { "AWY" -> "airways"; "FLOWN" -> "as flown"; else -> "direct" }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RouteModeSection(p)
                TextAction("Preview on the map", onClick = onOpenMap)
            }
        }
        val acType by AircraftType.code.collectAsState()
        Accordion("AIRCRAFT  ·  " + (AircraftType.family(acType ?: AircraftType.get(LocalContext.current))?.let { f -> AircraftType.CHOICES.first { it.first == f }.second } ?: "A320")) {
            Column { AircraftSection(p, showLabel = false) }
        }
        WeatherSection(p, pack)
        Accordion("CHARTS & ATC") { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { ChartsAtcSection(p, pack, onBrowse) } }
        Accordion("PRE-FLIGHT CHECKLIST") { Checklist(nav) }
    }
}

/** Saved flights, newest first, with a search box. Tap opens; ✕ deletes (with a confirm). */
@Composable
private fun Library(
    all: List<FlightPlan>, current: FlightPlan?, navActive: Boolean, matches: (FlightPlan) -> Boolean,
    onOpen: (FlightPlan) -> Unit, onDelete: (FlightPlan) -> Unit,
) {
    val ctx = LocalContext.current
    val packs by FlightPackDownloader.state.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (all.size > 3) androidx.compose.material3.OutlinedTextField(
            value = q, onValueChange = { q = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search flights: code, city or flight number", style = GlassType.body, color = G.t.inkDim) },
            textStyle = GlassType.body.copy(color = G.t.ink),
        )
        val needle = q.trim().uppercase()
        val list = all.sortedByDescending { it.createdMs }.filter { p ->
            needle.isEmpty() || listOfNotNull(p.from.ident, p.to.ident, p.from.name, p.to.name, p.flight, p.date).any { it.uppercase().contains(needle) }
        }
        if (all.isEmpty()) AvEmptyState(glyph = "✈", title = "No saved flights", body = "Flights you set up appear here, newest first.")
        else if (list.isEmpty()) Text("No flight matches \"$q\".", style = GlassType.body, color = G.t.inkDim)
        list.forEach { p -> key(p.id) {
            val onPhone = remember(p, packs) { FlightPackDownloader.status(ctx, p) }
            val st = packs[p.id]?.takeIf { it.running || it.failed > 0 } ?: onPhone
            FlightRow(p, selected = p.id == current?.id, active = navActive && matches(p), pack = st, onClick = { onOpen(p) }, onDelete = { onDelete(p) })
        } }
    }
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val t = G.t
    Box(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .background(if (enabled) t.guidance else t.inkFaint, GlassShapes.pill)
            .clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = text }.padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) { Text(text, style = GlassType.title, color = if (t.isLight) Color.White else Color(0xFF04121F)) }
}

@Composable
private fun TextAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart) {
        Text(text, style = GlassType.capsule, color = if (enabled) G.t.guidance else G.t.inkDim)
    }
}

@Composable
private fun Checklist(nav: NavData) {
    val t = G.t
    val ctx = LocalContext.current
    val plans by FlightPlanStore.plans(ctx).collectAsState()
    val packs by FlightPackDownloader.state.collectAsState()
    val dt = nav.directTo
    val plan = plans.orEmpty().firstOrNull { it.to.ident == dt.to?.ident && (it.from.ident == dt.from?.ident || dt.from?.ident == "POS") }
    val pack = remember(plan, packs) { plan?.let { FlightPackDownloader.status(ctx, it) } }
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    val items = preflightItems(ctx, nav, plan, pack, pm.isIgnoringBatteryOptimizations(ctx.packageName))
    val ready = items.count { it.first }
    Column(Modifier.fillMaxWidth().glass(GlassShapes.card, GlassElevation.E2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PRE-FLIGHT", style = GlassType.label, color = t.inkDim, modifier = Modifier.weight(1f))
            Text("$ready/${items.size} READY", style = GlassType.capsule, color = if (ready == items.size) t.valid else t.caution)
        }
        items.forEach { (ok, label) ->
            val c = if (ok) t.valid else t.caution
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).glass(GlassShapes.chip, GlassElevation.E0)
                    .semantics { stateDescription = if (ok) "done" else "to do" }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(24.dp).background(if (ok) c else c.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (ok) "✓" else "!", style = GlassType.capsule, color = if (ok) t.canvasTop else c)
                }
                Text(label, style = GlassType.body, color = if (ok) t.ink else t.caution)
            }
        }
        Text("Then: airplane mode on, location left on.", style = GlassType.body, color = t.inkDim)
    }
}

@Composable
private fun LaunchCta(enabled: Boolean, onClick: () -> Unit) {
    val t = G.t
    Box(
        Modifier.fillMaxWidth().height(60.dp)
            .shadow(if (enabled) 24.dp else 0.dp, GlassShapes.pill, ambientColor = t.guidanceGlow, spotColor = t.guidanceGlow)
            .background(if (enabled) t.guidance else t.inkFaint, GlassShapes.pill)
            .clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = "Launch flight deck: activate GPS NAV and fly" },
        contentAlignment = Alignment.Center
    ) { Text("LAUNCH FLIGHT DECK", style = GlassType.title, color = if (t.isLight) Color.White else Color(0xFF04121F)) }
}

@Composable private fun Stat(v: String, l: String, m: Modifier) {
    Column(m) { Text(v, style = GlassType.numeral, color = G.t.ink, maxLines = 1); Text(l, style = GlassType.capsule, color = G.t.inkDim) }
}
