package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlin.math.roundToInt

/**
 * Plan: done on the ground, with internet. Saved flights (typed, or read from a boarding pass), one
 * of them selected as the current trip, and a one-tap Flight Pack download for airplane mode.
 */
@Composable
fun PlanScreen(
    nav: NavData,
    onOpenMap: () -> Unit,
    onActivate: () -> Unit,
    onClear: () -> Unit,
    onSetFrom: (Waypoint) -> Unit,
    onSetTo: (Waypoint) -> Unit,
    onSetVia: (List<Waypoint>) -> Unit,
    modifier: Modifier = Modifier,
    // GLASS DECK BRIEF (additive): the lens draws its own title and checklist cards.
    showTitle: Boolean = true,
    showPreflight: Boolean = true,
) {
    val dt = nav.directTo
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val plans by FlightPlanStore.plans(ctx).collectAsState()
    val packs by FlightPackDownloader.state.collectAsState()
    var fetching by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    // A route set before saved flights existed (or picked on the map) becomes a saved flight.
    LaunchedEffect(dt.from?.ident, dt.to?.ident) {
        val f = dt.from; val t = dt.to
        if (f != null && t != null && f.ident != "POS" && FlightPlanStore.all(ctx).none { it.from.ident == f.ident && it.to.ident == t.ident })
            FlightPlanStore.add(ctx, FlightPlan(FlightPlanStore.newId(), f, t))
    }
    val uiPrefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    var selectedId by remember { mutableStateOf(uiPrefs.getString("plan_selected", null)) }
    // The current flight is the one last picked, as long as it is still the route in use
    // (an active Direct-To starts from POS, so then only the destination has to match).
    fun matches(p: FlightPlan) = p.to.ident == dt.to?.ident && (p.from.ident == dt.from?.ident || dt.from?.ident == "POS")
    // The flight being flown (its route is loaded) and the flight being looked at can differ:
    // tapping a card only views it. Only ACTIVATE (or picking one while nothing is flown) loads a route.
    val flying = plans.orEmpty().firstOrNull { it.id == selectedId && matches(it) } ?: plans.orEmpty().firstOrNull { matches(it) }
    val current = plans.orEmpty().firstOrNull { it.id == selectedId } ?: flying
    val navActive = dt.isActive && nav.navSource == NavSource.GPS
    val load: (FlightPlan) -> Unit = { p -> if (!matches(p)) { onSetFrom(p.from); onSetTo(p.to); onSetVia(p.activeVia) } }
    val select: (FlightPlan) -> Unit = { p ->
        selectedId = p.id; uiPrefs.edit().putString("plan_selected", p.id).apply()
        if (!navActive) load(p)
    }
    // A new flight becomes current only when nothing is being flown; otherwise it is just saved.
    val adopt: (FlightPlan) -> Unit = { p -> if (!navActive) select(p) }

    val scanner = rememberPassScanner { adopt(it) }

    fetching?.let { icao ->
        ChartFetchScreen(icao = icao, onClose = { fetching = null; refresh++ }, modifier = modifier)
        return
    }

    ScreenColumn(modifier) {
        if (showTitle) Title("PLAN")
        AvCard(
            title = "MY FLIGHTS",
            subtitle = if (plans.isNullOrEmpty()) null else "Tap a flight to view it. ACTIVATE below loads it into GPS NAV.",
            trailing = plans?.size?.takeIf { it > 0 }?.let { n -> { AvPill("$n SAVED", Av.cyan) } }
        ) {
            if (plans.isNullOrEmpty()) AvEmptyState(
                glyph = "✈", title = "No flights saved yet",
                body = "Scan your boarding pass, pick one from a file, or add the route by hand. Then download its Flight Pack on Wi-Fi."
            )
            plans.orEmpty().forEach { p -> androidx.compose.runtime.key(p.id) {
                val onPhone = remember(p, refresh, packs) { FlightPackDownloader.status(ctx, p) }
                val st = packs[p.id]?.takeIf { it.running || it.failed > 0 } ?: onPhone
                FlightRow(p, selected = p.id == current?.id, active = p.id == flying?.id && navActive,
                    pack = st, onClick = { select(p) },
                    onDelete = {
                        FlightPlanStore.delete(ctx, p.id)
                        if (p.id == flying?.id) onClear()
                    })
            } }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AvButton("SCAN PASS", enabled = !scanner.scanning) { scanner.scan() }
                AvButton("PASS FROM FILE", enabled = !scanner.scanning) { scanner.fromFile() }
                AvButton(if (adding) "CANCEL" else "+ ADD", color = Av.green) { adding = !adding }
            }
            if (scanner.scanning) Text("Reading the barcode…", color = Av.cyan, fontSize = AvType.base)
            scanner.msg?.let { (ok, m) -> Text(m, color = if (ok) Av.green else Av.amber, fontSize = AvType.base) }
            if (adding) NewFlight(onSave = { p -> FlightPlanStore.add(ctx, p).also(adopt); adding = false })
            Text("Boarding passes are read on the phone. The image and your name are not kept. ETE badges are estimates at $PLAN_TAS_KT kt with no wind.", color = Av.dim, fontSize = AvType.md)
        }
        val p = current
        // Keep GPS NAV's fixes in step with the flight's airway route (found by the pack, or toggled).
        LaunchedEffect(p?.id, p?.activeVia, dt.from?.ident) {
            if (p != null && matches(p) && dt.from?.ident != "POS" && dt.via != p.activeVia) onSetVia(p.activeVia)
        }
        val onPhone = remember(p, refresh, packs) { p?.let { FlightPackDownloader.status(ctx, it) } }
        if (p == null && !plans.isNullOrEmpty()) AvCard(title = "SELECTED FLIGHT") {
            AvEmptyState(glyph = "◎", title = "No flight selected", body = "Tap one of your flights above to see its route, Flight Pack, charts and weather.")
        }
        if (p != null && onPhone != null) SelectedFlight(nav, p, packs[p.id]?.takeIf { it.running || it.failed > 0 } ?: onPhone,
            onOpenMap = onOpenMap, onActivate = { load(p); onActivate() }, onClear = onClear, onBrowse = { fetching = it })
        if (showPreflight) PreflightCard(nav, current)
    }
}


/** Boarding pass import (camera or an image/PDF file), shared by the Plan screen and the Glass Deck Brief. */
internal class PassScanner(val scan: () -> Unit, val fromFile: () -> Unit) {
    var scanning by mutableStateOf(false)
    var msg by mutableStateOf<Pair<Boolean, String>?>(null)
}

/** [onAdded] gets the first flight read from the pass (already saved). */
@Composable
internal fun rememberPassScanner(onAdded: (FlightPlan) -> Unit): PassScanner {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val holder = remember { arrayOfNulls<PassScanner>(1) }
    val added by androidx.compose.runtime.rememberUpdatedState(onAdded)
    fun handleScan(uri: android.net.Uri?) {
        val sc = holder[0] ?: return
        uri ?: return
        sc.scanning = true; sc.msg = null
        scope.launch {
            val r = BoardingPassImport.fromUri(ctx, uri)
            // The camera photo is read once and deleted, so the pass image is never kept (privacy policy).
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { java.io.File(ctx.cacheDir, "scan/boarding_pass.jpg").delete() }
            }
            when (r) {
                is BoardingPassImport.Result.Ok -> {
                    added(r.plans.first())
                    sc.msg = true to ("Added " + r.plans.joinToString(", ") { listOfNotNull(it.flight, it.title).joinToString(" ") } +
                        (if (r.notes.isNotEmpty()) ". " + r.notes.joinToString(" ") else ""))
                }
                is BoardingPassImport.Result.Error -> sc.msg = false to r.message
            }
            sc.scanning = false
        }
    }
    val pickFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { handleScan(it) }
    val photoUri = remember {
        val dir = java.io.File(ctx.cacheDir, "scan").apply { mkdirs() }
        androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(dir, "boarding_pass.jpg"))
    }
    val takePhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { ok ->
        if (ok) handleScan(photoUri)
        else holder[0]?.msg = false to "Couldn't read the pass: no photo was taken. Fill the frame with the barcode, hold steady, and confirm the photo."
    }
    // The app declares CAMERA (for this boarding-pass photo), so Android requires it to be granted before the camera intent.
    val camPerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok ->
        if (ok) runCatching { takePhoto.launch(photoUri) }.onFailure { holder[0]?.msg = false to "No camera app available." }
        else holder[0]?.msg = false to "Camera permission is needed to scan. A pass from a file works without it."
    }
    return remember {
        PassScanner(
            scan = {
                if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    runCatching { takePhoto.launch(photoUri) }.onFailure { holder[0]?.msg = false to "No camera app available." }
                else camPerm.launch(android.Manifest.permission.CAMERA)
            },
            fromFile = { pickFile.launch(arrayOf("image/*", "application/pdf")) },
        ).also { holder[0] = it }
    }
}

/** Planning cruise speed for the ETE badges (a typical jet block speed). Shown on screen as an estimate. */
internal const val PLAN_TAS_KT = 450

/** Route length along the active routing (airways / as flown / direct), NM. */
internal fun routeNm(p: FlightPlan): Double {
    val pts = listOf(p.from) + p.activeVia + p.to
    return (0 until pts.size - 1).sumOf { distanceNm(pts[it].lat, pts[it].lon, pts[it + 1].lat, pts[it + 1].lon) }
}

internal fun eteText(nm: Double): String {
    val min = (nm / PLAN_TAS_KT * 60).roundToInt()
    return "~%d:%02d".format(min / 60, min % 60)
}

@Composable
internal fun packPill(pack: FlightPackDownloader.PackState) = when {
    pack.running -> AvPill("PACK ${pack.done}/${pack.steps.size}", Av.cyan)
    pack.failed > 0 -> AvPill("PACK · ${pack.failed} FAILED", Av.amber)
    pack.done == pack.steps.size -> AvPill("PACK READY", Av.green)
    else -> AvPill("PACK ${pack.done}/${pack.steps.size}", Av.dim)
}

/** Saved flight card: ICAO pair, airport names, tabular distance/ETE badges, pack pill, 48 dp delete. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FlightRow(p: FlightPlan, selected: Boolean, active: Boolean, pack: FlightPackDownloader.PackState, onClick: () -> Unit, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(AvRadius.md)
    val accent = if (selected) Av.magenta else Av.cyan
    val nm = remember(p.from, p.to, p.activeVia) { routeNm(p) }
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(if (selected) Av.raised else Av.surface)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) Av.magenta else Av.lineSubtle, shape)
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.from.ident, color = accent, style = AvType.telemetryLarge, maxLines = 1)
                Text("→", color = Av.muted, style = AvType.telemetryMedium)
                Text(p.to.ident, color = accent, style = AvType.telemetryLarge, maxLines = 1)
                p.flight?.let { Text(it, color = Av.dim, style = AvType.labelSmall, maxLines = 1,
                    modifier = Modifier.border(1.dp, Av.line, RoundedCornerShape(AvRadius.xs)).padding(horizontal = 6.dp, vertical = 2.dp)) }
            }
            if (!confirm) Box(
                Modifier.size(AvTouch).clip(androidx.compose.foundation.shape.CircleShape).clickable { confirm = true },
                contentAlignment = Alignment.Center
            ) { Text("✕", color = Av.dim, style = AvType.telemetryMedium) }
        }
        Text("${p.from.name}  →  ${p.to.name}", color = Av.dim, style = AvType.caption, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(end = 10.dp))
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text("${"%,d".format(nm.roundToInt())} NM", color = Av.text, style = AvType.label,
                modifier = Modifier.background(Av.panel, RoundedCornerShape(AvRadius.xs)).padding(horizontal = 8.dp, vertical = 4.dp))
            Text(eteText(nm), color = Av.text, style = AvType.label,
                modifier = Modifier.background(Av.panel, RoundedCornerShape(AvRadius.xs)).padding(horizontal = 8.dp, vertical = 4.dp))
            packPill(pack)
            if (active) AvPill("GPS NAV ACTIVE", Av.magenta, filled = true)
            listOfNotNull(p.date, p.seat?.let { "seat $it" }).takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString("  ·  "), color = Av.dim, style = AvType.telemetrySmall, maxLines = 1)
            }
        }
        if (confirm) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Delete ${p.title}?", color = Av.amber, style = AvType.body, modifier = Modifier.weight(1f))
            AvButton("DELETE", color = Av.red) { confirm = false; onDelete() }
            AvButton("NO") { confirm = false }
        }
    }
}

@Composable
internal fun NewFlight(saveLabel: String = "SAVE FLIGHT", onSave: (FlightPlan) -> Unit) {
    val ctx = LocalContext.current
    var from by remember { mutableStateOf<Waypoint?>(null) }
    var to by remember { mutableStateOf<Waypoint?>(null) }
    var flight by remember { mutableStateOf("") }
    var lookup by remember { mutableStateOf<FlightRoutes.Result?>(null) }
    LaunchedEffect(flight) {
        lookup = null
        if (com.adityaapte.virtualcockpit.navmath.FlightNumbers.parse(flight) == null) return@LaunchedEffect
        kotlinx.coroutines.delay(350)
        val r = FlightRoutes.lookup(ctx, flight)
        lookup = r
        // Fill an empty form straight away when the flight has a single leg.
        if (r is FlightRoutes.Result.Found && r.legs.size == 1 && from == null && to == null) {
            from = r.legs[0].from; to = r.legs[0].to
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = flight, onValueChange = { flight = it.uppercase().take(8) }, singleLine = true,
            placeholder = { Text("Flight no., e.g. 6E 2098 (optional)", color = Av.dim, fontSize = AvType.lg) },
            textStyle = androidx.compose.ui.text.TextStyle(color = Av.cyan, fontSize = AvType.xl2, fontFamily = Av.mono),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth()
        )
        when (val r = lookup) {
            is FlightRoutes.Result.Found -> {
                r.legs.forEach { leg ->
                    val picked = from?.ident == leg.from.ident && to?.ident == leg.to.ident
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${leg.from.ident} → ${leg.to.ident}", color = if (picked) Av.green else Av.magenta,
                            fontSize = AvType.xl, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                        Text(leg.to.name, color = Av.dim, fontSize = AvType.base, maxLines = 1, modifier = Modifier.weight(1f))
                        if (!picked) AvChip("USE") { from = leg.from; to = leg.to } else Text("✓", color = Av.green, fontSize = AvType.xl)
                    }
                }
                Text("Route from crowd-sourced data, may be out of date. Check your ticket.", color = Av.dim, fontSize = AvType.md)
            }
            is FlightRoutes.Result.Unresolved -> Text("${r.callsign}: ${r.codes.joinToString(" → ")} (airport not in the database, pick below)", color = Av.amber, fontSize = AvType.base)
            FlightRoutes.Result.NotFound -> Text("No route known for this flight. Pick the airports below.", color = Av.dim, fontSize = AvType.base)
            FlightRoutes.Result.NoData -> Text("Flight lookup data isn't in this build.", color = Av.dim, fontSize = AvType.base)
            else -> {}
        }
        AirportSearchField("FROM", from) { from = it }
        AirportSearchField("TO", to) { to = it }
        AvButton(saveLabel, color = Av.green, enabled = from != null && to != null && from?.ident != to?.ident) {
            onSave(FlightPlan(FlightPlanStore.newId(), from!!, to!!, flight = flight.trim().ifBlank { null }))
        }
    }
}

/** Type an ICAO/IATA code, an airport name or a city; suggestions appear as you type. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AirportSearchField(label: String, current: Waypoint?, onPick: (Waypoint) -> Unit) {
    val ctx = LocalContext.current
    val repo = remember { AirportRepository.get(ctx) }
    var text by remember(current?.ident) { mutableStateOf(current?.let { "${it.ident}  ${it.name}" } ?: "") }
    var editing by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<AirportEntity>>(emptyList()) }
    LaunchedEffect(text, editing) {
        if (!editing) { hits = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(180)
        hits = repo.searchAirports(text)
    }
    Column {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(40); editing = true },
            singleLine = true,
            label = { Text(label, fontSize = AvType.base) },
            placeholder = { Text("Code, airport or city", color = Av.dim, fontSize = AvType.lg) },
            textStyle = androidx.compose.ui.text.TextStyle(color = Av.cyan, fontSize = AvType.xl2, fontFamily = Av.mono),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { hits.firstOrNull()?.let { a ->
                val w = Waypoint(a.icao!!, a.name, a.lat, a.lon); text = "${w.ident}  ${w.name}"; editing = false; onPick(w) } }),
            modifier = Modifier.fillMaxWidth()
        )
        // Keep the suggestions on screen above the keyboard.
        val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        LaunchedEffect(hits, editing) { if (editing) { kotlinx.coroutines.delay(120); runCatching { bring.bringIntoView() } } }
        if (editing && text.trim().length >= 2) {
            Column(Modifier.fillMaxWidth().bringIntoViewRequester(bring).background(Av.raised, RoundedCornerShape(6.dp)).border(1.dp, Av.line, RoundedCornerShape(6.dp))) {
                if (hits.isEmpty()) Text("No match", color = Av.dim, fontSize = AvType.lg, modifier = Modifier.padding(10.dp))
                hits.forEach { a ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            val w = Waypoint(a.icao!!, a.name, a.lat, a.lon)
                            text = "${w.ident}  ${w.name}"; editing = false; onPick(w)
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(a.icao ?: "", color = Av.cyan, fontSize = AvType.xl, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 48.dp))
                        Text(a.iata ?: "", color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono, modifier = Modifier.widthIn(min = 30.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.name, color = Av.text, fontSize = AvType.lg, maxLines = 1)
                            Text(listOfNotNull(a.municipality, a.country).joinToString(", "), color = Av.dim, fontSize = AvType.md, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedFlight(
    nav: NavData, p: FlightPlan, pack: FlightPackDownloader.PackState,
    onOpenMap: () -> Unit, onActivate: () -> Unit, onClear: () -> Unit, onBrowse: (String) -> Unit
) {
    val ctx = LocalContext.current
    val dt = nav.directTo
    AvCard(title = "SELECTED FLIGHT", accent = Av.magenta, highlighted = true,
        trailing = p.flight?.let { f -> { AvPill(f, Av.magenta) } }) {
        val dist = distanceNm(p.from.lat, p.from.lon, p.to.lat, p.to.lon)
        val crs = trueToMagnetic(initialBearingDeg(p.from.lat, p.from.lon, p.to.lat, p.to.lon), nav.declinationDeg ?: 0.0)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(p.from.ident, color = Av.text, style = AvType.telemetryLarge.copy(fontSize = AvType.displayS))
                Text(p.from.name, color = Av.dim, style = AvType.caption, maxLines = 2)
            }
            Text("✈", color = Av.magenta, style = AvType.telemetryLarge)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(p.to.ident, color = Av.text, style = AvType.telemetryLarge.copy(fontSize = AvType.displayS))
                Text(p.to.name, color = Av.dim, style = AvType.caption, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        RouteModeSection(p)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AvBadge("DIST", "${"%,d".format(dist.roundToInt())} NM", color = Av.magenta)
            AvBadge("COURSE", "${crs.roundToInt().toString().padStart(3, '0')}°M", color = Av.magenta)
            AvBadge("EST ETE", eteText(routeNm(p)))
            p.seat?.let { s -> AvBadge("SEAT", s + (seatSideHint(s)?.let { " · $it" } ?: "")) }
        }
        AircraftSection(p)
        val loaded = p.to.ident == dt.to?.ident && (p.from.ident == dt.from?.ident || dt.from?.ident == "POS")
        val navOn = dt.isActive && nav.navSource == NavSource.GPS
        val active = navOn && loaded
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AvButton(if (active) "GPS NAV ON" else "ACTIVATE", color = Av.magenta, selected = active, enabled = nav.lat != null, onClick = onActivate)
            AvButton("MAP", onClick = onOpenMap)
            if (loaded) AvButton("CLEAR", color = Av.red, onClick = onClear)
        }
        if (!active) Text(when {
            navOn -> "Viewing only: GPS NAV keeps flying ${dt.from?.ident ?: ""} → ${dt.to?.ident ?: ""}. ACTIVATE switches to this flight."
            nav.lat == null -> "ACTIVATE needs a GPS fix (sit by a window)."
            else -> "ACTIVATE to show DTK, XTK and distance on the PFD."
        }, color = if (navOn) Av.amber else Av.dim, fontSize = AvType.base)

        Label("FLIGHT PACK  ·  FOR AIRPLANE MODE")
        PackAutoStart(p, pack)
        PackSteps(pack)
        val allDone = pack.done == pack.steps.size
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AvButton(
                when { pack.running -> "DOWNLOADING…"; pack.failed > 0 -> "RETRY FAILED"; allDone -> "UPDATE PACK"; else -> "DOWNLOAD FLIGHT PACK" },
                color = Av.green, selected = !pack.running && !allDone, enabled = !pack.running
            ) { FlightPackDownloader.start(ctx, p, force = allDone && pack.failed == 0) }
        }
        Text("Keep the app open on Wi-Fi until every line is ✓. Failed steps retry by themselves (3 times), then RETRY FAILED.",
            color = Av.dim, fontSize = AvType.md)
        ChartsAtcSection(p, pack, onBrowse)
        WeatherSection(p, pack)
    }
}


/** Airways / as flown / direct switch with the route text. */
@Composable
internal fun RouteModeSection(p: FlightPlan) {
    val ctx = LocalContext.current
    if (p.via.isNotEmpty() || p.asFlown.isNotEmpty()) {
        val mode = p.mode
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (p.via.isNotEmpty()) AvChip("AIRWAYS", selected = mode == "AWY") { FlightPlanStore.update(ctx, p.copy(routeMode = "AWY", useAirways = true)) }
            if (p.asFlown.isNotEmpty()) AvChip("AS FLOWN", selected = mode == "FLOWN") { FlightPlanStore.update(ctx, p.copy(routeMode = "FLOWN")) }
            AvChip("DIRECT", selected = mode == "DCT") { FlightPlanStore.update(ctx, p.copy(routeMode = "DCT", useAirways = false)) }
            val len = remember(p.activeVia) {
                val pts = listOf(p.from) + p.activeVia + p.to
                (0 until pts.size - 1).sumOf { distanceNm(pts[it].lat, pts[it].lon, pts[it + 1].lat, pts[it + 1].lon) }
            }
            Text(when (mode) { "AWY" -> "${len.roundToInt()} NM by airways"; "FLOWN" -> "${len.roundToInt()} NM as flown"; else -> "straight line" },
                color = Av.dim, fontSize = AvType.md)
        }
        if (mode == "AWY") Accordion("ROUTE  ·  ${p.via.size} fixes") {
            Column {
                Text(p.routeText ?: "", color = Av.magenta, fontSize = AvType.base, fontFamily = Av.mono)
                Text("Airways from AAI ENR 4.4 (route order rebuilt from the point list); a typical routing, not the filed plan. Not for navigation.",
                    color = Av.dim, fontSize = AvType.sm)
            }
        }
        if (mode == "FLOWN") Accordion("ROUTE  ·  as flown ${p.asFlownInfo ?: ""}") {
            Text("The path ${p.asFlownInfo ?: "this flight"} actually flew, from adsb.lol (ODbL 1.0), simplified to ${p.asFlown.size} points. " +
                "Today's routing may differ (weather, ATC). Not for navigation.", color = Av.dim, fontSize = AvType.sm)
        }
    }
}

/** Aircraft type chips: pick the 3D model in the spot view (the selected flight's type is the app's type). */
@Composable
internal fun AircraftSection(p: FlightPlan, showLabel: Boolean = true) {
    val ctx = LocalContext.current
    // Aircraft type: picks the 3D model in the spot view (the selected flight's type is the app's type).
    LaunchedEffect(p.id, p.aircraft) { AircraftType.set(ctx, p.aircraft) }
    if (showLabel) Label("AIRCRAFT")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val cur = AircraftType.family(p.aircraft)
        AircraftType.CHOICES.forEach { (code, label) ->
            val on = cur == code
            AvChip(label, selected = on) { FlightPlanStore.update(ctx, p.copy(aircraft = if (on) null else code)) }
        }
    }
}

/** Starts the Flight Pack by itself once per plan, on Wi-Fi only. */
@Composable
internal fun PackAutoStart(p: FlightPlan, pack: FlightPackDownloader.PackState) {
    val ctx = LocalContext.current
    // A new plan used to sit at "PACK 1/11" until the button was tapped (Fold test, build 225): start it by
    // itself once, on an unmetered network (Wi-Fi) only, when nothing of the pack is on the phone yet.
    // Keyed on the airports, not only the plan id: a plan made in steps (From first, To later) started its
    // pack for the first airport only and then sat at 4/10 (Fold test, build 233).
    val packKey = FlightPackDownloader.packKey(p)
    LaunchedEffect(packKey, pack.running) {
        // Wi-Fi is checked before the one-time key is used up (off Wi-Fi it used to be spent for good).
        if (pack.done < pack.steps.size && pack.failed == 0 && !pack.running && unmeteredNetwork(ctx) &&
            FlightPackDownloader.autoStartOnce(packKey))
            FlightPackDownloader.start(ctx, p)
    }
}

/** One line per pack step: ✓ done, … running, ✕ failed, ○ waiting. */
@Composable
internal fun PackSteps(pack: FlightPackDownloader.PackState) {
    pack.steps.forEach { s ->
        val (mark, col) = when (s.st) {
            FlightPackDownloader.St.DONE -> "✓" to Av.green
            FlightPackDownloader.St.SKIPPED -> "✓" to Av.green
            FlightPackDownloader.St.RUNNING -> "…" to Av.cyan
            FlightPackDownloader.St.FAILED -> "✕" to Av.red
            FlightPackDownloader.St.WAITING -> "○" to Av.dim
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(mark, color = col, fontSize = AvType.xl, fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, color = if (s.st == FlightPackDownloader.St.WAITING) Av.dim else Av.text, fontSize = AvType.lg)
                s.detail?.let { Text(it, color = if (s.st == FlightPackDownloader.St.FAILED) Av.red else Av.dim, fontSize = AvType.md, maxLines = 2) }
            }
        }
    }
}

/** Saved official plates (FAA) and LiveATC links for the flight's airports. */
@Composable
internal fun ChartsAtcSection(p: FlightPlan, pack: FlightPackDownloader.PackState, onBrowse: (String) -> Unit) {
    val ctx = LocalContext.current
    // Official charts the user saves by hand (USA: FAA plates). India has no public AAI plates.
    listOf(p.from, p.to).filter { ChartStore.sourceFor(it.ident) != null && !ChartStore.isIndian(it.ident) }.forEach { w ->
        val n = remember(w.ident, pack) { ChartStore.list(ctx, w.ident).size }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${w.ident} plates: ${if (n > 0) "$n saved" else "none saved"}", color = if (n > 0) Av.green else Av.dim, fontSize = AvType.base, modifier = Modifier.weight(1f))
            AvButton("BROWSE") { onBrowse(w.ident) }
        }
    }
    // LiveATC: opens the airport's page on liveatc.net (their player, their terms). India has no feeds.
    val atc = listOf(p.from, p.to).filter { !ChartStore.isIndian(it.ident) }.distinctBy { it.ident }
    if (atc.isNotEmpty() && featureOn(AppFeature.LIVEATC)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        atc.forEach { w ->
            AvChip("🎧 ${w.ident} ATC") {
                runCatching {
                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://www.liveatc.net/search/?icao=${w.ident}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        Text("Live audio on LiveATC.net (needs internet)", color = Av.dim, fontSize = AvType.sm)
    }
}

/** Saved METAR/TAF and winds aloft for a flight; readable in airplane mode. */
@Composable
fun WeatherSection(p: FlightPlan, pack: FlightPackDownloader.PackState?) {
    val ctx = LocalContext.current
    val wxDone = pack?.steps?.firstOrNull { it.key == "wx" }?.st
    val ids = listOf(p.from.ident, p.to.ident).distinct()
    val airports = remember(p.id, wxDone) { ids.mapNotNull { WeatherStore.airport(ctx, it) } }
    val winds = remember(p.id, wxDone) { WeatherStore.route(ctx, p.id) }
    if (airports.isEmpty() && winds == null) return
    val fetched = winds?.fetchedMs ?: airports.maxOf { it.fetchedMs }
    val ageMin = (System.currentTimeMillis() - fetched) / 60_000
    val age = when { ageMin < 1 -> "just now"; ageMin < 120 -> "$ageMin min ago"; else -> "${ageMin / 60} h ago" }
    Accordion("WEATHER  ·  saved $age", color = if (ageMin > 180) Av.amber else Av.dim) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            airports.forEach { a ->
                Text(a.metar ?: "${a.icao}: no METAR published", color = if (a.metar != null) Av.text else Av.dim, fontSize = AvType.md, fontFamily = Av.mono)
                a.taf?.let { Text(it, color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono) }
            }
            winds?.let { WeatherStore.summary(it, System.currentTimeMillis()) }?.let { (t, rows) ->
                val hh = java.text.SimpleDateFormat("HH'Z' dd MMM", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(t))
                Text("WINDS ALOFT  ·  forecast for $hh, mid-route", color = Av.dim, fontSize = AvType.md)
                rows.forEach { r ->
                    val comp = if (r.tailKt >= 0) "tail ${r.tailKt}" else "head ${-r.tailKt}"
                    Text("FL%03d  %-7s  %-8s  %s".format(r.fl, r.wind, comp, r.tempC?.let { "$it°C" } ?: ""),
                        color = Av.cyan, fontSize = AvType.base, fontFamily = Av.mono)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("NOAA aviationweather.gov · Open-Meteo (CC BY 4.0) · not for nav", color = Av.dim, fontSize = AvType.sm, modifier = Modifier.weight(1f))
                AvChip("REFRESH", enabled = pack?.running != true) { FlightPackDownloader.refreshWeather(ctx, p) }
            }
        }
    }
}

/** Flight Pack summary: what is on the phone for this trip, and what still needs doing before airplane mode. */
@Composable
private fun PreflightCard(nav: NavData, plan: FlightPlan?) {
    val ctx = LocalContext.current
    val packs by FlightPackDownloader.state.collectAsState()
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    val pack = remember(plan, packs) { plan?.let { FlightPackDownloader.status(ctx, it) } }
    val items = preflightItems(ctx, nav, plan, pack, unrestricted)
    val ready = items.count { it.first }
    AvCard(title = "PRE-FLIGHT CHECKLIST", subtitle = "Then: airplane mode on, location left on.",
        trailing = { AvPill("$ready/${items.size} READY", if (ready == items.size) Av.green else Av.amber, filled = ready == items.size) }) {
        items.forEachIndexed { i, (ok, t) ->
            if (i > 0) AvDivider()
            Row(Modifier.fillMaxWidth().heightIn(min = AvTouch), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val c = if (ok) Av.green else Av.amber
                Box(
                    Modifier.size(26.dp).clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if (ok) c else c.copy(alpha = 0.12f))
                        .border(1.5.dp, c, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text(if (ok) "✓" else "!", color = if (ok) Av.onAccent else c, style = AvType.label) }
                Text(t, color = if (ok) Av.text else Av.amber, style = AvType.bodyLarge, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The pre-flight checklist rows (shared with the GLASS DECK BRIEF checklist cards). */
internal fun preflightItems(
    ctx: android.content.Context, nav: NavData, plan: FlightPlan?, pack: FlightPackDownloader.PackState?, unrestricted: Boolean,
): List<Pair<Boolean, String>> = listOf(
    (plan != null) to "Flight selected${plan?.let { ": ${it.title}" } ?: ""}",
    (pack != null && pack.done == pack.steps.size) to "Flight pack downloaded",
    nav.gpsValid to "GPS fix seen (sit by a window)",
    unrestricted to "Battery use: Unrestricted (Settings › Flight recorder)",
    (nav.recording || prefsAutoRecord(ctx)) to "Recorder: AUTO on, or tap REC at the gate"
)

private fun prefsAutoRecord(ctx: android.content.Context): Boolean =
    runCatching { (ctx.applicationContext as VirtualCockpitApp).flight.autoRecord }.getOrDefault(false)

@Composable
private fun ScreenColumn(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .background(Av.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
        }
    }
}

@Composable
private fun Title(t: String) =
    Text(t, color = Av.text, fontSize = AvType.titleSize, fontFamily = Av.mono, fontWeight = FontWeight.Bold)

@Composable
private fun Label(t: String) =
    Text(t, color = Av.green, style = AvType.section, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun Card(content: @Composable () -> Unit) = AvCard { content() }

/** True on Wi-Fi or Ethernet (not a phone data plan): automatic downloads only then. */
internal fun unmeteredNetwork(ctx: android.content.Context): Boolean = runCatching {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}.getOrDefault(false)
