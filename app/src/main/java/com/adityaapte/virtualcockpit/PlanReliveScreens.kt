package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlin.math.roundToInt

/**
 * Plan: done on the ground, with internet. For now it shows the Direct-To set on the map.
 * Flight packs (route, charts, approach plates) arrive here in a later stage.
 */
@Composable
fun PlanScreen(
    nav: NavData,
    onOpenMap: () -> Unit,
    onActivate: () -> Unit,
    onClear: () -> Unit,
    onSetFrom: (Waypoint) -> Unit,
    onSetTo: (Waypoint) -> Unit,
    modifier: Modifier = Modifier
) {
    val dt = nav.directTo
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = remember { AirportRepository.get(ctx) }
    var fetching by remember { mutableStateOf<String?>(null) }
    var chartsVersion by remember { mutableStateOf(0) }
    val taxiStatus = remember { androidx.compose.runtime.mutableStateMapOf<String, String?>() }

    fetching?.let { icao ->
        ChartFetchScreen(icao = icao, onClose = { fetching = null; chartsVersion++ }, modifier = modifier)
        return
    }

    ScreenColumn(modifier) {
        Title("PLAN")
        Card {
            Label("TRIP")
            IcaoField("FROM", dt.from, onFound = onSetFrom, lookup = { code -> repo.findWaypoint(code) }, scope = scope)
            IcaoField("TO", dt.to, onFound = onSetTo, lookup = { code -> repo.findWaypoint(code) }, scope = scope)
            val f = dt.from
            val t = dt.to
            if (f != null && t != null) {
                val dist = distanceNm(f.lat, f.lon, t.lat, t.lon)
                val crs = trueToMagnetic(initialBearingDeg(f.lat, f.lon, t.lat, t.lon), nav.declinationDeg ?: 0.0)
                Text(
                    "${dist.roundToInt()} NM great circle  ·  initial course ${crs.roundToInt().toString().padStart(3, '0')}°M",
                    color = Av.magenta, fontSize = 14.sp, fontFamily = Av.mono
                )
            }
            val active = dt.isActive && nav.navSource == NavSource.GPS
            Text(
                if (active) "GPS NAV active: PFD shows DTK, XTK and distance to ${dt.to?.ident}"
                else "Not active. ACTIVATE once you have a GPS fix (at the gate or after takeoff).",
                color = if (active) Av.green else Av.dim, fontSize = 12.sp, fontFamily = Av.mono
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AvButton("PICK ON MAP", onClick = onOpenMap)
                AvButton("ACTIVATE", color = Av.magenta, enabled = dt.to != null && nav.lat != null, onClick = onActivate)
                AvButton("CLEAR", color = Av.red, enabled = dt.from != null || dt.to != null, onClick = onClear)
            }
        }
        RouteMapCard(dt.from, dt.to)
        Card {
            Label("CHARTS  ·  SAVED ON THIS PHONE")
            val apts = listOfNotNull(dt.from, dt.to).filter { it.ident != "POS" }
            if (apts.isEmpty()) {
                Text("Set From and To first.", color = Av.dim, fontSize = 13.sp)
            }
            apts.forEach { w ->
                val n = remember(w.ident, chartsVersion) { ChartStore.list(ctx, w.ident).size }
                val mb = remember(w.ident, chartsVersion) { ChartStore.sizeBytes(ctx, w.ident) / 1e6 }
                val src = ChartStore.sourceFor(w.ident)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(w.ident, color = Av.cyan, fontSize = 15.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
                        Text(
                            if (n > 0) "$n charts · ${"%.1f".format(mb)} MB" else (src?.first ?: "No free source yet"),
                            color = if (n > 0) Av.green else Av.dim, fontSize = 12.sp
                        )
                    }
                    if (ChartStore.isIndian(w.ident)) {
                        AvButton(if (n > 0) "UPDATE AD 2" else "GET AD 2") {
                            taxiStatus["ad2_${w.ident}"] = "Finding the current AAI amendment…"
                            scope.launch {
                                val r = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { ChartStore.fetchAaiAd2(ctx, w.ident) } }
                                taxiStatus["ad2_${w.ident}"] = r.fold(
                                    { f ->
                                        val parsed = withContext(kotlinx.coroutines.Dispatchers.IO) { AipStore.load(ctx, w.ident) }
                                        "Saved ${f.name} (${ChartStore.aaiAmendmentOf(ctx, w.ident) ?: ""})" +
                                            (parsed?.let { " · read: ${aipSummary(it.data)}" } ?: " · could not read runway data from it")
                                    },
                                    { "AD 2 fetch failed: ${it.message}" })
                                chartsVersion++
                            }
                        }
                    }
                    AvButton("BROWSE", enabled = src != null) { fetching = w.ident }
                }
                taxiStatus["ad2_${w.ident}"]?.let { Text(it, color = Av.amber, fontSize = 12.sp) }
                var aipRec by remember(w.ident) { mutableStateOf<AipRecord?>(null) }
                LaunchedEffect(w.ident, chartsVersion) { aipRec = withContext(kotlinx.coroutines.Dispatchers.IO) { AipStore.ensure(ctx, w.ident) } }
                aipRec?.let { Text("AD 2 data: ${aipSummary(it.data)} · INFO, DIAGRAM and ILS views in Fly › CHARTS", color = Av.green, fontSize = 12.sp) }
                val hasTaxi = remember(w.ident, chartsVersion) { GroundStore.has(ctx, w.ident) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        taxiStatus[w.ident] ?: if (hasTaxi) "Taxi map saved (${"%.1f".format(GroundStore.sizeBytes(ctx, w.ident) / 1e6)} MB)" else "Taxi map: not saved",
                        color = if (hasTaxi) Av.green else Av.dim, fontSize = 12.sp, modifier = Modifier.weight(1f)
                    )
                    AvButton(if (hasTaxi) "UPDATE TAXI" else "TAXI MAP") {
                        taxiStatus[w.ident] = "Fetching from OpenStreetMap…"
                        scope.launch {
                            val r = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { GroundStore.fetch(ctx, w.ident, w.lat, w.lon) } }
                            taxiStatus[w.ident] = r.fold({ null }, { "Taxi map failed: ${it.message}" })
                            chartsVersion++
                        }
                    }
                }
            }
            Text(
                "India: GET AD 2 saves the airport's official AAI eAIP AD 2 document for the current amendment and reads its " +
                    "runways, frequencies and ILS on the phone. From that (plus OpenStreetMap taxiways from TAXI MAP) the app draws an " +
                    "airport diagram and an ILS picture per runway, marked as generated. AAI does not publish its chart graphics " +
                    "(AD 2.24) publicly, so official plates, minima and missed approaches are not available. USA: BROWSE the FAA site and tap each plate. " +
                    "Saved files show in Fly › CHARTS, even in airplane mode, and are never shared or uploaded.",
                color = Av.dim, fontSize = 12.sp, lineHeight = 16.sp
            )
        }
        PreflightCard(nav)
    }
}

/** Flight Pack summary: what is on the phone for this trip, and what still needs doing before airplane mode. */
@Composable
private fun PreflightCard(nav: NavData) {
    val ctx = LocalContext.current
    val dt = nav.directTo
    val mgr = remember { OfflineDownloadManager(ctx) }
    val routeLabel = mgr.routeDownloadLabel()
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    val from = dt.from?.ident?.takeIf { it != "POS" }
    val to = dt.to?.ident
    val items = listOf(
        (from != null && to != null) to "Trip set: ${from ?: "—"} → ${to ?: "—"}",
        (dt.from != null && dt.to != null && (
            BasemapPacks.installed(ctx).filter { it.id != "world-low" }.any { it.covers(dt.from!!.lat, dt.from!!.lon) && it.covers(dt.to!!.lat, dt.to!!.lon) } ||
                (routeLabel != null && routeLabel.startsWith("$from-$to")))) to "Offline map for the route (basemap pack or cached route)",
        (to != null && ChartStore.list(ctx, to).isNotEmpty()) to "Destination AD 2 / charts saved",
        (from != null && ChartStore.list(ctx, from).isNotEmpty()) to "Departure AD 2 / charts saved",
        (from != null && to != null && GroundStore.has(ctx, from) && GroundStore.has(ctx, to)) to "Taxi maps saved for both airports",
        nav.gpsValid to "GPS fix seen (sit by a window)",
        unrestricted to "Battery use: Unrestricted (Settings › Flight recorder)",
        (nav.recording || prefsAutoRecord(ctx)) to "Recorder: AUTO on, or tap REC at the gate"
    )
    Card {
        Label("PRE-FLIGHT CHECKLIST")
        items.forEach { (ok, t) ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (ok) "✓" else "!", color = if (ok) Av.green else Av.amber, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(t, color = if (ok) Av.text else Av.amber, fontSize = 13.sp)
            }
        }
        Text("Then: airplane mode on, GPS (location) left on.", color = Av.dim, fontSize = 12.sp)
    }
}

private fun prefsAutoRecord(ctx: android.content.Context): Boolean =
    runCatching { (ctx.applicationContext as VirtualCockpitApp).flight.autoRecord }.getOrDefault(false)

@Composable
private fun IcaoField(
    label: String,
    current: Waypoint?,
    onFound: (Waypoint) -> Unit,
    lookup: suspend (String) -> Waypoint?,
    scope: kotlinx.coroutines.CoroutineScope
) {
    var text by remember(current?.ident) { mutableStateOf(current?.ident ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    val submit: () -> Unit = {
        val code = text.trim().uppercase()
        if (code.length >= 3) scope.launch {
            val wp = lookup(code)
            if (wp != null) { error = null; text = wp.ident; onFound(wp) } else error = "$code not found"
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Av.dim, fontSize = 13.sp, fontFamily = Av.mono, modifier = Modifier.widthIn(min = 48.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(4); error = null },
            singleLine = true,
            placeholder = { Text("ICAO", color = Av.dim) },
            textStyle = androidx.compose.ui.text.TextStyle(color = Av.cyan, fontSize = 18.sp, fontFamily = Av.mono),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.width(110.dp)
        )
        AvButton("SET", onClick = submit)
        Text(
            error ?: current?.name ?: "",
            color = if (error != null) Av.red else Av.text, fontSize = 12.sp, maxLines = 2,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Downloads the map corridor along From -> To so the moving map works in airplane mode. */
@Composable
private fun RouteMapCard(from: Waypoint?, to: Waypoint?) {
    val ctx = LocalContext.current
    val mgr = remember { OfflineDownloadManager(ctx) }
    var zoom by remember { mutableStateOf(10) }
    var status by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<OfflineDownloadManager.RouteProgress?>(null) }
    var running by remember { mutableStateOf(false) }
    var doneLabel by remember { mutableStateOf(mgr.routeDownloadLabel()) }

    Card {
        Label("ROUTE MAP  ·  FOR AIRPLANE MODE")
        if (from == null || to == null) {
            Text("Set From and To above, then download the map along the route while you have Wi-Fi.",
                color = Av.dim, fontSize = 13.sp, lineHeight = 18.sp)
            doneLabel?.let { Text("Saved on this phone: $it", color = Av.green, fontSize = 12.sp, fontFamily = Av.mono) }
            return@Card
        }
        val pmCovered = BasemapPacks.installed(ctx).filter { it.id != "world-low" }
            .any { it.covers(from.lat, from.lon) && it.covers(to.lat, to.lon) }
        if (pmCovered) {
            Text("✓ Covered by an offline basemap pack (Settings › Offline maps). Nothing to download for this route.",
                color = Av.green, fontSize = 13.sp)
            return@Card
        }
        Text("No offline basemap pack covers this route. Install one in Settings › Offline maps, or cache the route below.",
            color = Av.amber, fontSize = 12.sp)
        val label = "${from.ident}-${to.ident} z$zoom"
        val boxes = remember(from, to) { mgr.routeBoxes(from.lat, from.lon, to.lat, to.lon) }
        val tiles = remember(boxes, zoom) { mgr.estimateTiles(boxes, 0, zoom) }
        Text("Detail level (zoom). Higher shows towns and roads but takes longer.", color = Av.dim, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (z in listOf(9, 10, 11)) AvButton("Z$z", selected = zoom == z, enabled = !running, onClick = { zoom = z })
        }
        Text(
            "About ${"%,d".format(tiles)} tiles, roughly ${(tiles * 25 / 1024).coerceAtLeast(1)} MB or less " +
                "(${boxes.size} segments, ±45 NM either side of the line).",
            color = Av.text, fontSize = 12.sp, fontFamily = Av.mono
        )
        doneLabel?.let { Text("Saved on this phone: $it", color = Av.green, fontSize = 12.sp, fontFamily = Av.mono) }
        progress?.let { p ->
            if (!p.isComplete) {
                LinearProgressIndicator(
                    progress = { p.overallPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = Av.cyan, trackColor = Av.line
                )
                Text("Part ${p.segment + 1} of ${p.segments} · ${p.overallPercent}%", color = Av.dim, fontSize = 12.sp, fontFamily = Av.mono)
            }
        }
        status?.let { Text(it, color = Av.amber, fontSize = 12.sp) }
        AvButton(
            if (running) "DOWNLOADING…" else if (doneLabel == label) "DOWNLOAD AGAIN" else "DOWNLOAD ROUTE MAP",
            color = Av.cyan, enabled = !running,
            onClick = {
                running = true
                status = null
                mgr.startRouteDownload(
                    label = label,
                    pixelRatio = ctx.resources.displayMetrics.density,
                    fromLat = from.lat, fromLon = from.lon, toLat = to.lat, toLon = to.lon,
                    maxZoom = zoom,
                    onProgress = { progress = it },
                    onComplete = { running = false; doneLabel = label; status = null },
                    onError = { msg -> status = msg; if (!msg.startsWith("Network hiccup")) running = false }
                )
            }
        )
        Text("Test it: turn on airplane mode and open the map along the route.", color = Av.dim, fontSize = 12.sp)
    }
}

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
    Text(t, color = Av.text, fontSize = 20.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)

@Composable
private fun Label(t: String) =
    Text(t, color = Av.green, fontSize = 12.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)

@Composable
private fun Card(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Av.panel, RoundedCornerShape(8.dp))
            .border(1.dp, Av.line, RoundedCornerShape(8.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun WpRow(label: String, wp: Waypoint?) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Av.dim, fontSize = 13.sp, fontFamily = Av.mono, modifier = Modifier.widthIn(min = 56.dp))
        Text(
            wp?.let { "${it.ident}  ${it.name}" } ?: "—",
            color = if (wp != null) Av.cyan else Av.dim, fontSize = 13.sp, fontFamily = Av.mono, maxLines = 1
        )
    }
}
