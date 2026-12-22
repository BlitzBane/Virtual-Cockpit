package com.adityaapte.virtualcockpit

import kotlinx.coroutines.launch
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.adityaapte.virtualcockpit.flightdata.DirectToPlan
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint

/*
 * Route / active-flight state, extracted verbatim from AppRoot so the classic root and the GLASS DECK
 * root share one implementation: persistence (route survives a process kill), procedure splicing,
 * airway leg sequencing, flight-tracker route swap, GPS NAV activation and clearing.
 * Behaviour-neutral: the code below is the code that lived in AppRoot.kt.
 */

internal const val KEY_ROUTE_FROM = "route_from"
internal const val KEY_ROUTE_TO = "route_to"
internal const val KEY_ROUTE_ACTIVE = "route_active"
internal const val KEY_ROUTE_VIA = "route_via"
internal const val KEY_ROUTE_LEG = "route_leg"

internal fun encodeWp(w: Waypoint?): String? =
    w?.let { listOf(it.ident, it.name.replace('|', ' '), it.lat.toString(), it.lon.toString()).joinToString("|") }

internal fun decodeWp(s: String?): Waypoint? {
    val p = s?.split('|') ?: return null
    if (p.size != 4) return null
    val lat = p[2].toDoubleOrNull() ?: return null
    val lon = p[3].toDoubleOrNull() ?: return null
    return Waypoint(p[0], p[1], lat, lon)
}

internal fun loadRoute(prefs: android.content.SharedPreferences): DirectToPlan {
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
internal fun rejoin(old: DirectToPlan, new: DirectToPlan, nav: NavData): DirectToPlan {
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

internal fun loadNavSource(prefs: android.content.SharedPreferences): NavSource =
    if (loadRoute(prefs).isActive) NavSource.GPS else NavSource.HDG

internal fun saveRoute(prefs: android.content.SharedPreferences, dt: DirectToPlan, src: NavSource) {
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


/** Holds the route and nav source; every mutation the UI needs is a method here. */
@Stable
class RouteController internal constructor(initialRoute: DirectToPlan, initialSource: NavSource) {
    var directTo by mutableStateOf(initialRoute)
    var navSource by mutableStateOf(initialSource)

    /** Live nav with the route applied (what every instrument and pane reads). */
    fun navUi(nav: NavData): NavData = nav.copy(navSource = navSource, directTo = directTo)

    /** ACTIVATE (GPS NAV). */
    fun activateGps(nav: NavData) {
        directTo.to ?: return
        val la = nav.lat ?: return
        val lo = nav.lon ?: return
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

    fun clearPlan() {
        navSource = NavSource.HDG
        directTo = DirectToPlan()
    }

    /** Map › use HDG: keep the route, stop GPS NAV. */
    fun useHdg() {
        navSource = NavSource.HDG
        directTo = directTo.copy(isActive = false)
    }

    fun setFrom(wp: Waypoint) {
        directTo = directTo.copy(from = wp, isActive = false, via = emptyList(), leg = 0)
        navSource = NavSource.HDG
    }

    fun setTo(wp: Waypoint) {
        directTo = directTo.copy(to = wp, isActive = false, via = emptyList(), leg = 0)
        navSource = NavSource.HDG
    }

    /** Switching AIRWAYS/DIRECT keeps GPS NAV on and rejoins the right leg. */
    fun setVia(via: List<Waypoint>, nav: NavData) {
        if (via.map { it.ident } != directTo.via.map { it.ident }) directTo = rejoin(directTo, directTo.copy(via = via), nav)
    }
}

/** The route controller plus its side effects (save, foreground GPS, procedures, legs, tracker). */
@Composable
fun rememberRouteController(flight: FlightDataSource, nav: NavData): RouteController {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE) }
    // The route survives an app restart mid-flight (the process can be killed in the background).
    val rc = remember { RouteController(loadRoute(prefs), loadNavSource(prefs)) }
    LaunchedEffect(rc.directTo, rc.navSource) { saveRoute(prefs, rc.directTo, rc.navSource) }
    // An active route (GPS NAV) keeps GPS tracking alive when the user switches apps (foreground service).
    LaunchedEffect(rc.directTo.isActive, rc.navSource) { flight.routeActive = rc.directTo.isActive && rc.navSource == NavSource.GPS }

    // Departure / arrival procedures picked on FMS › PROC, spliced into the route; saved per airport.
    val depSel by ProcSelection.dep.collectAsState()
    val arrSel by ProcSelection.arr.collectAsState()
    val routeKey = "${rc.directTo.from?.ident}-${rc.directTo.to?.ident}"
    var procLoaded by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(routeKey) { ProcSelection.load(ctx, rc.directTo.from?.ident, rc.directTo.to?.ident); procLoaded = routeKey }
    LaunchedEffect(depSel, arrSel, procLoaded, routeKey) {
        // Wait for this route's saved picks, else the start-up (empty) values would wipe the saved route.
        if (procLoaded != routeKey) return@LaunchedEffect
        // Read the flows directly: the collected values can lag one frame behind load(), and that stale
        // empty pick used to strip the procedure at start-up and reset the next fix to the first one (S13).
        val depNow = ProcSelection.dep.value; val arrNow = ProcSelection.arr.value
        val sid = depNow?.takeIf { it.airport == rc.directTo.from?.ident }?.pts.orEmpty()
        val star = arrNow?.takeIf { it.airport == rc.directTo.to?.ident }?.pts.orEmpty()
        if (sid.map { it.ident } == rc.directTo.sid.map { it.ident } && star.map { it.ident } == rc.directTo.star.map { it.ident }) return@LaunchedEffect
        rc.directTo = rejoin(rc.directTo, rc.directTo.copy(sid = sid, star = star), nav)
    }

    // Map trail: fed here (both roots) so it keeps growing while the map pane is not shown.
    LaunchedEffect(Unit) { TrailStore.load(ctx) }
    // Before the effect that adds points, so a demo's first point already goes to its own trail.
    LaunchedEffect(nav.isDemo) { TrailStore.setDemo(nav.isDemo) }
    LaunchedEffect(nav.lat, nav.lon, nav.gpsValid) {
        val la = nav.lat; val lo = nav.lon
        if (nav.gpsValid && la != null && lo != null) TrailStore.add(ctx, la, lo)
    }
    val trailRoute = rc.directTo.let { d -> if (d.from == null && d.to == null) null else "${d.from?.ident}>${d.to?.ident}" }
    LaunchedEffect(trailRoute) { TrailStore.onRoute(ctx, trailRoute) }
    // Taxiing out again after parking at a stand is a new flight: start a fresh trail.
    var lastPhase by remember { mutableStateOf(nav.phase) }
    LaunchedEffect(nav.phase) {
        if (lastPhase == com.adityaapte.virtualcockpit.navmath.Phase.PARKED && nav.phase == com.adityaapte.virtualcockpit.navmath.Phase.TAXI) TrailStore.clear(ctx)
        lastPhase = nav.phase
    }

    // Airway route: move to the next leg when its fix is reached or passed abeam.
    LaunchedEffect(nav.lat, nav.lon, rc.directTo.isActive, rc.navSource) {
        val la = nav.lat; val lo = nav.lon
        if (!rc.directTo.isActive || rc.navSource != NavSource.GPS || !rc.directTo.hasAirways || la == null || lo == null || !nav.gpsValid) return@LaunchedEffect
        val next = com.adityaapte.virtualcockpit.navmath.RouteLegs.advance(rc.directTo.points.map { it.lat to it.lon }, rc.directTo.leg, la, lo)
        if (next != rc.directTo.leg) rc.directTo = rc.directTo.copy(leg = next)
    }

    return rc
}

/** Start-up side effects shared by both roots (were in AppRoot). */
object AppStartup {
    suspend fun run(ctx: Context, flight: FlightDataSource) {
        Features.load(ctx); CabinSensors.start(ctx); WifiPortal.start(ctx)
        // Logbook entries without opening Relive: now, and whenever a recording stops.
        val appCtx = ctx.applicationContext
        flight.onRecordingChanged = { rec ->
            if (!rec) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { Logbook.ensureAll(appCtx, flight) } }
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { runCatching { Logbook.ensureAll(appCtx, flight) } }
        // A side-by-side test build never auto-records next to the flight build (double recording, battery).
        val ui = ctx.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
        if (BuildConfig.SIDE_BY_SIDE && !ui.getBoolean("sbs_autorec_init", false)) {
            flight.autoRecord = false
            ui.edit().putBoolean("sbs_autorec_init", true).apply()
        }
        // Short AUTO recordings left by GPS jitter or DEMO are not flights: clear them (and their log entries).
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            flight.cleanJunkRecordings()
            val sessions = runCatching { flight.recorder.sessions().map { it.id }.toSet() }.getOrNull()
            if (sessions != null) java.io.File(ctx.filesDir, "logbook").listFiles()?.forEach { f ->
                if (f.name.endsWith(".txt") && f.name.removeSuffix(".txt") !in sessions) f.delete()
            }
        }
    }
}
