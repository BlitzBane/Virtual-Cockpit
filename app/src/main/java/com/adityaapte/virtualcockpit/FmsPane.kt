package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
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
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.Fms
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private const val PREFS = "ui_prefs"
fun cruiseFl(ctx: Context): Int = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("crz_fl", 350)
fun setCruiseFl(ctx: Context, fl: Int) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("crz_fl", fl.coerceIn(50, 450)).apply()

private val utc = SimpleDateFormat("HH:mm'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
fun fmtUtc(ms: Long): String = utc.format(Date(ms))
private val utcDay = SimpleDateFormat("dd MMM HH:mm'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
/** Date and time (UTC), for validity windows that may be another day. */
fun fmtUtcDay(ms: Long): String = utcDay.format(Date(ms))

/** NAT message status now: VALID, NOT YET VALID (starts in …) or EXPIRED; null when the times are unknown. */
fun natStatus(from: Long?, to: Long?, now: Long = System.currentTimeMillis()): String? = when {
    to == null -> null
    now >= to -> "EXPIRED"
    from != null && now < from -> "NOT YET VALID (starts in ${(from - now) / 3_600_000}h ${((from - now) / 60_000) % 60}m)"
    else -> "VALID NOW"
}

/** Altitude to use for FMS figures: the displayed altitude, else GPS MSL. */
fun fmsAltFt(nav: NavData): Double? = nav.indicatedAltitudeFt ?: nav.mslAltitudeM?.let { it / 0.3048 }

private enum class FmsPage(val label: String) { PROC("PROC"), PROG("PROG"), VSD("TERRAIN"), AIR("AIR DATA"), ATC("ATC"), DIVERT("NEAREST"), SUN("SUN") }

/**
 * Airliner-style FMS pages for following a flight from the cabin: progress (fixes, ETAs, TOC/TOD,
 * descent path), air data (wind, OAT, ISA deviation, TAS, Mach from the saved forecast and GPS),
 * nearest airports with equal-time point, and sunrise/sunset at altitude. Estimates only.
 */
@Composable
fun FmsPane(nav: NavData, modifier: Modifier = Modifier) {
    var page by rememberSaveable { mutableStateOf(FmsPage.PROG) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2000); tick++ } }
    Column(modifier.fillMaxSize().background(AvInstr.bg).padding(6.dp)) {
        val tabScroll = rememberScrollState()
        Row(Modifier.fillMaxWidth().fadingEdgesX(tabScroll).horizontalScroll(tabScroll), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val off by Features.off.collectAsState()
            FmsPage.entries.filter { p -> when (p) {
                FmsPage.VSD -> AppFeature.TERRAIN.name !in off
                FmsPage.AIR -> AppFeature.WINDS.name !in off
                FmsPage.ATC -> AppFeature.FIR.name !in off || AppFeature.NAT_TRACKS.name !in off
                FmsPage.PROC -> AppFeature.PROCEDURES.name !in off || AppFeature.TYPICAL_TRACKS.name !in off
                else -> true
            } }.forEach { p -> AvChip(p.label, selected = page == p) { page = p } }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            when (page) {
                FmsPage.PROG -> ProgPage(nav, tick)
                FmsPage.VSD -> TerrainPage(nav, tick)
                FmsPage.AIR -> AirPage(nav, tick)
                FmsPage.ATC -> AtcPage(nav, tick)
                FmsPage.PROC -> ProcPage(nav)
                FmsPage.DIVERT -> DivertPage(nav, tick)
                FmsPage.SUN -> SunPage(nav, tick)
            }
        }
        Text("Estimates from GPS and saved forecasts · not for navigation", color = AvInstr.dim, fontSize = AvType.xs)
    }
}

@Composable private fun H(t: String, c: Color = AvInstr.dim) = Text(t, color = c, fontSize = AvType.md, fontFamily = AvInstr.mono, fontWeight = FontWeight.Bold)
@Composable private fun R(t: String, c: Color = AvInstr.text, size: Int = 13) = Text(t, color = c, fontSize = size.sp, fontFamily = AvInstr.mono, maxLines = 1)

@Composable
private fun Cols(vararg cells: Pair<String, Int>, color: Color = AvInstr.text) = Row {
    cells.forEach { (t, w) -> Text(t, color = color, fontSize = AvType.base, fontFamily = AvInstr.mono, maxLines = 1, modifier = Modifier.width(w.dp)) }
}

/** The plan in use (to read its saved weather), if any. */
private fun currentPlan(ctx: Context, nav: NavData): FlightPlan? {
    val dt = nav.directTo
    return FlightPlanStore.all(ctx).firstOrNull { it.to.ident == dt.to?.ident && (it.from.ident == dt.from?.ident || dt.from?.ident == "POS") }
}

@Composable
private fun ProgPage(nav: NavData, tick: Int) {
    val ctx = LocalContext.current
    val dt = nav.directTo
    val to = dt.to
    if (to == null) { R("No route. Pick a flight on PLAN.", AvInstr.dim); return }
    var crz by remember { mutableStateOf(cruiseFl(ctx)) }
    val destElev = remember(to.ident) { AipStore.load(ctx, to.ident)?.data?.elevationFt ?: 0.0 }
    val lat = nav.lat; val lon = nav.lon
    val gs = nav.groundSpeedKt?.takeIf { it > 40 }
    val alt = fmsAltFt(nav)
    val now = System.currentTimeMillis()
    val active = dt.isActive && nav.navSource == NavSource.GPS

    val pts = dt.points
    val startIdx = if (active && dt.hasAirways) pts.indexOf(dt.legTo).coerceAtLeast(1) else 1
    val dtg = if (lat != null && lon != null) dt.remainingNm(lat, lon) else null
    R("${dt.from?.ident ?: "—"} → ${to.ident}   DTG ${dtg?.roundToInt() ?: "---"} NM", AvInstr.magenta, 14)
    R("ETE ${dtg?.let { d -> gs?.let { fmtEte(d / it * 60) } } ?: "--:--"}   ETA ${dtg?.let { d -> gs?.let { fmtUtc(now + (d / it * 3_600_000).toLong()) } } ?: "---"}   GS ${gs?.roundToInt() ?: "---"}")

    // Cruise level, TOC, TOD, vertical deviation.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        H("CRZ FL")
        AvChip("−") { crz -= 10; setCruiseFl(ctx, crz); crz = cruiseFl(ctx) }
        R("%03d".format(crz), AvInstr.cyan, 15)
        AvChip("+") { crz += 10; setCruiseFl(ctx, crz); crz = cruiseFl(ctx) }
    }
    val crzFt = crz * 100.0
    val tod = Fms.todDistNm(crzFt, destElev)
    val toc = alt?.let { Fms.tocDistNm(it, crzFt, nav.vsiFpm, gs) }
    toc?.let { R("TOC in ${it.roundToInt()} NM" + (gs?.let { g -> "  ${fmtUtc(now + (it / g * 3_600_000).toLong())}" } ?: ""), AvInstr.cyan) }
    if (dtg != null) {
        if (dtg > tod) R("TOD in ${(dtg - tod).roundToInt()} NM" + (gs?.let { g -> "  ${fmtUtc(now + ((dtg - tod) / g * 3_600_000).toLong())}" } ?: "") +
            "  (${tod.roundToInt()} NM out)", AvInstr.cyan)
        else alt?.let { a ->
            val v = Fms.vdevFt(a, dtg, destElev)
            val c = if (kotlin.math.abs(v) < 500) AvInstr.green else AvInstr.amber
            R("PAST TOD · VDEV ${if (v >= 0) "+" else ""}${(v / 10).roundToInt() * 10} ft ${if (v > 0) "high" else "low"}", c)
            R("Path wants ${(destElev + (dtg - 10).coerceAtLeast(0.0) * Fms.FT_PER_NM_3DEG).roundToInt()} ft here (3°)", AvInstr.dim, 11)
        }
    }

    // Fix list.
    H("FIX      VIA   DTK  LEG  DTG   ETA")
    var cum = if (lat != null && lon != null && startIdx < pts.size) distanceNm(lat, lon, pts[startIdx].lat, pts[startIdx].lon) else 0.0
    for (i in startIdx until pts.size) {
        val w = pts[i]; val prev = pts[i - 1]
        val leg = distanceNm(prev.lat, prev.lon, w.lat, w.lon)
        if (i > startIdx) cum += leg
        val dtk = trueToMagnetic(initialBearingDeg(prev.lat, prev.lon, w.lat, w.lon), nav.declinationDeg ?: 0.0)
        val via = if (i == pts.size - 1) "DCT" else w.name.takeIf { it.length <= 5 } ?: "DCT"
        val isNext = active && i == startIdx
        Cols(
            w.ident to 62, via to 46, "%03d".format(((dtk % 360) + 360).roundToInt() % 360) to 36, leg.roundToInt().toString() to 40,
            cum.roundToInt().toString() to 46, (gs?.let { fmtUtc(now + (cum / it * 3_600_000).toLong()) } ?: "---") to 60,
            color = if (isNext) AvInstr.magenta else AvInstr.text
        )
    }
    @Suppress("UNUSED_EXPRESSION") tick
}

fun fmtEte(min: Double): String = "%d:%02d".format((min / 60).toInt(), (min % 60).toInt())

@Composable
private fun AirPage(nav: NavData, tick: Int) {
    val ctx = LocalContext.current
    val alt = fmsAltFt(nav)
    val lat = nav.lat; val lon = nav.lon
    val gs = nav.groundSpeedKt; val trk = nav.trackDeg
    val plan = remember(nav.directTo.to?.ident, tick / 15) { currentPlan(ctx, nav) }
    val winds = remember(plan?.id, tick / 15) { plan?.let { WeatherStore.route(ctx, it.id) } }
    R("ALT ${alt?.roundToInt() ?: "---"} ft   FL${alt?.let { "%03d".format((it / 100).roundToInt().coerceAtLeast(0)) } ?: "---"}", AvInstr.cyan, 14)
    R("GS ${gs?.roundToInt() ?: "---"} kt   TRK ${trk?.let { "%03d°T".format(it.roundToInt() % 360) } ?: "---"}")
    if (winds == null || lat == null || lon == null || alt == null) {
        R("No saved winds for this flight. Download the Flight Pack on PLAN (Weather).", AvInstr.dim, 11); return
    }
    val pt = winds.points.minByOrNull { distanceNm(lat, lon, it.lat, it.lon) }!!
    val i = com.adityaapte.virtualcockpit.navmath.Weather.nearestHour(winds.times, System.currentTimeMillis())
    val lv = pt.levels.mapNotNull { s ->
        val d = s.dir.getOrNull(i); val k = s.kt.getOrNull(i); val t = s.tempC.getOrNull(i)
        if (d == null || k == null || t == null || d.isNaN() || k.isNaN() || t.isNaN()) null
        else Triple(com.adityaapte.virtualcockpit.navmath.Weather.flightLevel(s.hPa), d to k, t)
    }
    val fl = (alt / 100).roundToInt().coerceAtLeast(0)
    val w = Fms.interpolate(lv, fl) ?: run { R("Forecast has no levels here.", AvInstr.dim); return }
    val (wd, wk, oat) = w
    val isa = Fms.isaTempC(alt.coerceAtLeast(0.0))
    H("FORECAST AT FL%03d · %s, %d NM away".format(fl, fmtUtc(winds.times[i]), distanceNm(lat, lon, pt.lat, pt.lon).roundToInt()))
    R("WIND ${com.adityaapte.virtualcockpit.navmath.Weather.formatWind(wd, wk)} kt", AvInstr.cyan, 15)
    R("OAT ${oat.roundToInt()}°C   ISA ${if (oat - isa >= 0) "+" else ""}${(oat - isa).roundToInt()}°C")
    if (gs != null && trk != null && gs > 80) {
        val (tas, hdg) = Fms.airVector(gs, trk, wd, wk)
        val m = Fms.mach(tas, oat)
        val comp = com.adityaapte.virtualcockpit.navmath.Weather.tailwindKt(wd, wk, trk)
        val drift = ((trk - hdg + 540) % 360) - 180
        R("TAS ${tas.roundToInt()} kt   M%.2f".format(m), AvInstr.green, 15)
        R("${if (comp >= 0) "TAIL" else "HEAD"}WIND ${kotlin.math.abs(comp).roundToInt()} kt   DRIFT ${if (drift >= 0) "R" else "L"}${kotlin.math.abs(drift).roundToInt()}°")
        R("HDG (est) %03d°T".format(hdg.roundToInt() % 360), AvInstr.dim)
        // Total air temperature at this Mach (recovery factor ~1).
        val tat = (oat + 273.15) * (1 + 0.2 * m * m) - 273.15
        R("TAT ${tat.roundToInt()}°C (est)", AvInstr.dim)
    } else R("TAS and Mach appear in flight (GS above 80 kt).", AvInstr.dim, 11)
}

@Composable
private fun DivertPage(nav: NavData, tick: Int) {
    val ctx = LocalContext.current
    val repo = remember { AirportRepository.get(ctx) }
    val lat = nav.lat; val lon = nav.lon
    var near by remember { mutableStateOf<List<Pair<AirportEntity, Double>>>(emptyList()) }
    LaunchedEffect(lat?.let { (it * 10).roundToInt() }, lon?.let { (it * 10).roundToInt() }) {
        if (lat != null && lon != null) near = repo.nearestAirports(lat, lon, count = 8, radiusDeg = 5.0, types = setOf("large_airport", "medium_airport"))
    }
    if (lat == null || lon == null) { R("Waiting for a GPS fix…", AvInstr.dim); return }
    val gs = nav.groundSpeedKt?.takeIf { it > 40 }
    H("NEAREST         BRG  DIST  ETE")
    near.forEach { (a, d) ->
        val brg = trueToMagnetic(initialBearingDeg(lat, lon, a.lat, a.lon), nav.declinationDeg ?: 0.0)
        Cols((a.icao ?: "") to 52, (a.municipality ?: a.name).take(10) to 96, "%03d".format(((brg % 360 + 360) % 360).roundToInt() % 360) to 40,
            d.roundToInt().toString() to 46, (gs?.let { fmtEte(d / it * 60) } ?: "--") to 50)
    }
    // Equal-time point between departure and destination, with the forecast cruise wind.
    val dt = nav.directTo
    val a = dt.from?.takeIf { it.ident != "POS" } ?: currentPlan(ctx, nav)?.from
    val b = dt.to
    if (a != null && b != null) {
        val plan = currentPlan(ctx, nav)
        val tail = plan?.let { WeatherStore.route(ctx, it.id) }?.let { WeatherStore.summary(it, System.currentTimeMillis()) }?.second
            ?.minByOrNull { kotlin.math.abs(it.fl - cruiseFl(ctx)) }?.tailKt?.toDouble() ?: 0.0
        val tas = 450.0
        val d = distanceNm(a.lat, a.lon, b.lat, b.lon)
        val etp = Fms.etpFromANm(d, tas + tail, tas - tail)
        val passed = distanceNm(a.lat, a.lon, lat, lon)
        H("EQUAL-TIME POINT ${a.ident}/${b.ident}")
        R("${etp.roundToInt()} NM from ${a.ident} (wind ${if (tail >= 0) "+" else ""}${tail.roundToInt()} kt, TAS 450)")
        R(if (passed < etp) "ETP in ${(etp - passed).roundToInt()} NM: before it, ${a.ident} is quicker" else "Past the ETP: ${b.ident} is quicker", AvInstr.cyan)
    }
    @Suppress("UNUSED_EXPRESSION") tick
}

@Composable
private fun SunPage(nav: NavData, tick: Int) {
    val lat = nav.lat; val lon = nav.lon
    if (lat == null || lon == null) { R("Waiting for a GPS fix…", AvInstr.dim); return }
    val alt = fmsAltFt(nav) ?: 0.0
    val now = System.currentTimeMillis()
    val el = Fms.sunElevationDeg(now, lat, lon)
    val dip = Fms.horizonDipDeg(alt)
    R("SUN %+.1f° above the horizon".format(el + dip), if (el + dip > 0) AvInstr.amber else AvInstr.cyan, 15)
    R("Horizon dip at ${alt.roundToInt()} ft: %.1f°".format(dip), AvInstr.dim)
    val high = Fms.nextSunEvent(now, lat, lon, alt)
    val ground = Fms.nextSunEvent(now, lat, lon, 0.0)
    high?.let { (t, rise) ->
        R("${if (rise) "SUNRISE" else "SUNSET"} up here ${fmtUtc(t)} (in ${fmtEte((t - now) / 60000.0)})", AvInstr.amber)
    }
    ground?.let { (t, rise) -> R("On the ground below: ${if (rise) "sunrise" else "sunset"} ${fmtUtc(t)}", AvInstr.dim) }
    if (high != null && ground != null && high.second == ground.second)
        R("Altitude shifts it by ${kotlin.math.abs((ground.first - high.first) / 60000)} min", AvInstr.dim, 11)
    R("Window side: sun is %s".format(sunSide(nav, now)), AvInstr.text)
    @Suppress("UNUSED_EXPRESSION") tick
}

private fun sunSide(nav: NavData, now: Long): String {
    val lat = nav.lat ?: return "—"; val lon = nav.lon ?: return "—"
    val trk = nav.trackDeg ?: return "unknown (no track yet)"
    val az = Fms.sunAzimuthDeg(now, lat, lon)
    val (clock, side) = Fms.sunClock(az, trk)
    val where = when (side) { "AHEAD" -> "ahead"; "BEHIND" -> "behind"; "RIGHT" -> "on the RIGHT"; else -> "on the LEFT" }
    return if (Features.isOn(AppFeature.SUN_COMPASS)) "$where ($clock o'clock, azimuth ${az.roundToInt()}°)" else where
}

@Composable
private fun AtcPage(nav: NavData, tick: Int) {
    val ctx = LocalContext.current
    val lat = nav.lat; val lon = nav.lon
    if (featureOn(AppFeature.NAT_TRACKS)) {
        val nat = remember(tick / 30) { NatStore.load(ctx) }
        if (nat != null) {
            val status = natStatus(nat.validFromUtcMs, nat.validToUtcMs)
            val valid = status == "VALID NOW"
            H("NORTH ATLANTIC TRACKS" + (nat.tmi?.let { " · TMI $it" } ?: ""))
            R((nat.validFromUtcMs?.let { fmtUtcDay(it) } ?: "?") + " – " + (nat.validToUtcMs?.let { fmtUtcDay(it) } ?: "?") +
                "  " + (status ?: "VALIDITY UNKNOWN"), if (valid) AvInstr.text else AvInstr.amber, 11)
            if (!valid) R("Not the tracks in force now: refresh the pack near departure.", AvInstr.dim, 10)
            if (valid) nat.tracks.forEach { t ->
                Text("${t.letter}  ${t.route}  ${if (t.westLevels.isNotEmpty()) "W " + t.westLevels.joinToString(" ") { (it / 10).toString() } else ""}${if (t.eastLevels.isNotEmpty()) "E " + t.eastLevels.joinToString(" ") { (it / 10).toString() } else ""}",
                    color = AvInstr.cyan, fontSize = AvType.md, fontFamily = AvInstr.mono)
            }
        }
    }
    var firs by remember { mutableStateOf<List<com.adityaapte.virtualcockpit.navmath.Region>?>(null) }
    LaunchedEffect(Unit) { firs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { FirStore.all(ctx) } }
    val f = firs
    if (f == null) { R("Loading FIR boundaries…", AvInstr.dim); return }
    if (f.isEmpty()) { R("FIR boundaries are not in this build.", AvInstr.dim); return }
    if (lat == null || lon == null) { R("Waiting for a GPS fix…", AvInstr.dim); return }
    val here = remember(lat.times(20).roundToInt(), lon.times(20).roundToInt()) { com.adityaapte.virtualcockpit.navmath.Regions.at(f, lat, lon) }
    H("FIR NOW")
    R(here?.let { "${it.id}  ${it.name.uppercase()}" } ?: "Outside known FIRs", AvInstr.cyan, 15)
    // FIR crossings ahead along the remaining route.
    val dt = nav.directTo
    val gs = nav.groundSpeedKt?.takeIf { it > 40 }
    val ahead = remember(dt, lat.times(10).roundToInt(), lon.times(10).roundToInt()) {
        val nextIdx = dt.points.indexOf(dt.legTo).takeIf { it >= 0 } ?: return@remember emptyList()
        val pts = listOf(lat to lon) + dt.points.drop(nextIdx).map { it.lat to it.lon }
        com.adityaapte.virtualcockpit.navmath.Regions.crossings(f, pts)
    }
    if (ahead.isNotEmpty()) {
        H("BOUNDARIES AHEAD          DIST   ETA")
        val now = System.currentTimeMillis()
        ahead.forEach { c ->
            val label = c.to?.let { r -> r.id + (r.name.substringBefore(" (").trim().takeIf { it.isNotBlank() && !it.equals(r.id, true) }?.let { " " + it.take(16) } ?: "") }
                ?: "leaving FIR data"
            Cols(("→ " + label) to 190, "${c.alongNm.roundToInt()}" to 50,
                (gs?.let { fmtUtc(now + (c.alongNm / it * 3_600_000).toLong()) } ?: "---") to 60, color = AvInstr.text)
        }
    } else if (dt.to != null) R("No FIR boundary before ${dt.to?.ident}.", AvInstr.dim)
    // Tower/approach frequencies of airports close by (OurAirports).
    val repo = remember { AirportRepository.get(ctx) }
    var freqs by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(lat.times(5).roundToInt(), lon.times(5).roundToInt()) {
        freqs = runCatching {
            repo.nearestAirports(lat, lon, count = 3, radiusDeg = 1.0, types = setOf("large_airport", "medium_airport")).flatMap { (a, _) ->
                AirportDatabase.get(ctx).dao().freqsByAirport(a.icao!!).filter { it.frequency_mhz != null }
                    .filter { (it.type ?: "").uppercase().let { t -> t.contains("APP") || t.contains("DEP") || t.contains("TWR") || t.contains("ATIS") || t.contains("CTR") || t.contains("RDR") } }
                    .map { "${a.icao} ${it.type}" to "%.3f".format(it.frequency_mhz) }
            }
        }.getOrDefault(emptyList())
    }
    if (freqs.isNotEmpty()) {
        H("NEARBY AIRPORT FREQUENCIES")
        freqs.take(12).forEach { (k, v) -> Cols(k to 150, v to 80) }
    }
    Text("FIRs: VAT-Spy data project (CC BY-SA 4.0), simulation data close to the real boundaries. Area control frequencies are not in open data. Frequencies: OurAirports.",
        color = AvInstr.dim, fontSize = AvType.xs)
    @Suppress("UNUSED_EXPRESSION") tick
}

/** Vertical situation: terrain along the route (corridor max), TAWS colours, aircraft, cruise and 3° path. */
@Composable
private fun TerrainPage(nav: NavData, tick: Int) {
    val ctx = LocalContext.current
    val plan = remember(nav.directTo.to?.ident, tick / 15) { currentPlan(ctx, nav) }
    val data = remember(plan?.id, tick / 15) { plan?.let { TerrainStore.load(ctx, it.id) } }
    val packs by FlightPackDownloader.state.collectAsState()
    val loading = plan?.let { p -> packs[p.id]?.steps?.firstOrNull { it.key == "terrain" && it.st == FlightPackDownloader.St.RUNNING }?.let { it.detail ?: "Loading…" } }
    if (loading != null) R("Terrain loading in the background: $loading", AvInstr.amber, 11)
    if (plan == null || data == null || data.profile.isEmpty()) {
        if (loading == null) R("No terrain saved for this flight. Download the Flight Pack on PLAN.", AvInstr.dim, 11)
        return
    }
    val lat = nav.lat; val lon = nav.lon
    val alt = fmsAltFt(nav)
    val total = data.profile.last().first
    val togo = if (lat != null && lon != null) nav.directTo.remainingNm(lat, lon) else null
    val pos = togo?.let { (total - it).coerceIn(0.0, total) }
    val crz = cruiseFl(ctx) * 100.0
    val destElev = remember(plan.to.ident) { AipStore.load(ctx, plan.to.ident)?.data?.elevationFt ?: 0.0 }
    val top = maxOf(crz, data.profile.maxOf { it.second }, alt ?: 0.0) + 4000
    val here = pos?.let { p -> data.profile.minByOrNull { kotlin.math.abs(it.first - p) } }
    val cellMora = if (lat != null && lon != null) data.gridMora[kotlin.math.floor(lat).toInt() to kotlin.math.floor(lon).toInt()] else null
    R("TERRAIN  ${plan.title}   highest ${data.profile.maxOf { it.second }.roundToInt()} ft", AvInstr.cyan, 13)
    R("Below now ${here?.second?.roundToInt() ?: "---"} ft · grid MORA ${cellMora ?: "---"} ft · ALT ${alt?.roundToInt() ?: "---"} ft", AvInstr.text, 12)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(200.dp).background(AvViz.profileWell)) {
        val w = size.width; val h = size.height
        fun x(a: Double) = (a / total * w).toFloat()
        fun y(ft: Double) = (h - ft / top * h).toFloat()
        // Terrain columns, coloured TAWS-style against the current altitude.
        val colW = (w / data.profile.size).coerceAtLeast(1f) + 1f
        data.profile.forEach { (a, e) ->
            val c = alt?.let { when (com.adityaapte.virtualcockpit.navmath.Terrain.taws(e, it)) {
                com.adityaapte.virtualcockpit.navmath.Terrain.Taws.WARNING -> AvViz.alertRed
                com.adityaapte.virtualcockpit.navmath.Terrain.Taws.CAUTION -> AvViz.alertAmber
                else -> AvViz.terrainBrown } } ?: AvViz.terrainBrown
            drawRect(c, androidx.compose.ui.geometry.Offset(x(a), y(e)), androidx.compose.ui.geometry.Size(colW, h - y(e)))
        }
        // Cruise level and the 3° descent path into the destination.
        val todNm = Fms.todDistNm(crz, destElev)
        drawLine(AvInstr.cyan, androidx.compose.ui.geometry.Offset(0f, y(crz)), androidx.compose.ui.geometry.Offset(x(total - todNm), y(crz)), 2f,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        drawLine(AvInstr.cyan, androidx.compose.ui.geometry.Offset(x(total - todNm), y(crz)), androidx.compose.ui.geometry.Offset(x(total - 10), y(destElev + 1500)), 2f,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        // Aircraft.
        if (pos != null && alt != null) {
            drawCircle(Color.White, 7f, androidx.compose.ui.geometry.Offset(x(pos), y(alt)))
            drawLine(Color.White, androidx.compose.ui.geometry.Offset(x(pos), y(alt)), androidx.compose.ui.geometry.Offset(x(pos) + 30f, y(alt)), 3f)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("■ within 500 ft", color = AvViz.alertRed, fontSize = AvType.sm)
        Text("■ within 2000 ft", color = AvViz.alertAmber, fontSize = AvType.sm)
        Text("- - cruise / 3° path", color = AvInstr.cyan, fontSize = AvType.sm)
    }
    // MORA per 1° cell along the route.
    H("GRID MORA ALONG ROUTE (1° cells)")
    Text(data.gridMora.entries.sortedBy { it.key.first * 1000 + it.key.second }.joinToString("  ") { (k, v) -> "${k.first}/${k.second}:${v / 100}" },
        color = AvInstr.text, fontSize = AvType.md, fontFamily = AvInstr.mono)
    Text("Elevations sampled 2 NM along and up to 8 NM either side (" + (data.source.ifBlank { "source not recorded: refetch the pack" }) + "; highest point of each ~1.85 km cell). Grid MORA uses the whole 1° cell. MORA = highest + 1,000 ft (2,000 ft above 5,000 ft). Estimates, not charted values.",
        color = AvInstr.dim, fontSize = AvType.xs)
}

/** Joins a procedure's pieces in flown order for the chosen transition. */
fun assembleProcedure(all: List<com.adityaapte.virtualcockpit.navmath.Arinc424.Procedure>, ident: String, kind: Char, transition: String):
    com.adityaapte.virtualcockpit.navmath.Arinc424.Procedure? {
    val parts = all.filter { it.ident == ident && it.kind == kind && (it.transition == transition || it.transition.isBlank() || it.transition == "ALL") }
    if (parts.isEmpty()) return null
    fun order(p: com.adityaapte.virtualcockpit.navmath.Arinc424.Procedure) = when (p.kind) {
        'F' -> if (p.routeType == 'A') 0 else 1
        else -> when (p.routeType) { '1', '4', 'F' -> 0; '2', '5', 'M' -> 1; else -> 2 }
    }
    val legs = parts.sortedBy { order(it) }.flatMap { it.legs }
    val dedup = legs.filterIndexed { i, l -> i == 0 || l.fix == null || l.fix != legs[i - 1].fix }
    return parts.first().copy(transition = transition, legs = dedup)
}

/**
 * FMS › PROC: one DEPARTURE and one ARRIVAL pick. Departures = published SIDs (FAA CIFP, US only) and
 * typical as-flown departure tracks; arrivals = STARs and approaches (CIFP) and typical arrival tracks.
 * A pick is spliced into the active route (the magenta line joins its end / start).
 */
@Composable
private fun ProcPage(nav: NavData) {
    val ctx = LocalContext.current
    val dt = nav.directTo
    val dep = dt.from?.ident?.takeIf { it != "POS" } ?: currentPlan(ctx, nav)?.from?.ident
    val arr = dt.to?.ident
    if (dep == null && arr == null) { R("No route. Pick a flight on PLAN.", AvInstr.dim); return }
    val depSel by ProcSelection.dep.collectAsState()
    val arrSel by ProcSelection.arr.collectAsState()
    dep?.let { ProcSide("DEP", it, depSel) }
    arr?.let { ProcSide("ARR", it, arrSel) }
    Text("Typical tracks: ${AdsbStore.ATTRIBUTION}, paths actually flown in the last 7 days (ATC vectors vary). " +
        "Published procedures: FAA CIFP (public domain), US airports only. Not for navigation.", color = AvInstr.dim, fontSize = AvType.xs)
}

@Composable
private fun ProcSide(side: String, ap: String, sel: ProcSelection.Sel?) {
    val ctx = LocalContext.current
    val isDep = side == "DEP"
    H(if (isDep) "DEPARTURE · $ap" else "ARRIVAL · $ap")
    if (sel != null && sel.airport == ap) {
        // CLEAR first, then the (wrapping) name, so CLEAR is always on screen.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AvChip("CLEAR") { ProcSelection.set(ctx, side, ap, null) }
            Text("IN ROUTE: ${sel.label}", color = if (sel.source == "CIFP") AvInstr.cyan else AvInstr.magenta, fontSize = AvType.base, modifier = Modifier.weight(1f))
        }
        if (sel.source == "CIFP") sel.pts.zip(sel.marks).forEach { (w, m) -> Cols(w.ident to 80, m to 100, color = AvInstr.text) }
        else R("${sel.pts.size} points · ${if (isDep) "joins the route at its last point" else "leaves the route at its first point"}", AvInstr.dim, 10)
    } else R(if (isDep) "None picked: the route starts straight from $ap." else "None picked: the route ends straight at $ap.", AvInstr.dim, 10)

    // Published procedures (FAA CIFP).
    if (featureOn(AppFeature.PROCEDURES) && CifpStore.isUs(ap)) {
        val data = remember(ap) { CifpStore.load(ctx, ap) }
        if (data == null) R("$ap procedures not downloaded. Get the Flight Pack on PLAN.", AvInstr.dim, 11)
        else (if (isDep) listOf('D') else listOf('E', 'F')).forEach { k ->
            val byIdent = data.procedures.filter { it.kind == k }.groupBy { it.ident }
            if (byIdent.isEmpty()) return@forEach
            Text(when (k) { 'D' -> "SIDs"; 'E' -> "STARs"; else -> "APPROACHES" }, color = AvInstr.dim, fontSize = AvType.sm, fontFamily = AvInstr.mono)
            byIdent.forEach { (ident, parts) ->
                val transitions = parts.map { it.transition }.filter { it.isNotBlank() && it != "ALL" }.distinct().ifEmpty { listOf("") }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(ident, color = AvInstr.text, fontSize = AvType.base, fontFamily = AvInstr.mono, modifier = Modifier.width(64.dp))
                    transitions.forEach { t ->
                        val on = sel?.let { it.source == "CIFP" && it.airport == ap && it.ident == ident && it.kind == k && it.transition == t } == true
                        AvChip(t.ifBlank { "SELECT" }, selected = on) {
                            val pick = if (on) null else assembleProcedure(data.procedures, ident, k, t)?.let { ProcSelection.fromCifp(side, it, data.fixes) }
                            ProcSelection.set(ctx, side, ap, pick)
                        }
                    }
                }
            }
        }
    }
    // Typical as-flown tracks (adsb.lol), any airport.
    if (featureOn(AppFeature.TYPICAL_TRACKS)) {
        val list = remember(ap) { AdsbStore.typical(ctx, ap) }.filter { it.kind == side }
        if (list.isNotEmpty()) {
            Text("TYPICAL TRACKS (as flown, not published)", color = AvInstr.dim, fontSize = AvType.sm, fontFamily = AvInstr.mono)
            list.forEach { t ->
                val on = sel?.let { it.source == "TYP" && it.airport == ap && it.ident == ProcSelection.typicalId(t) } == true
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AvChip(if (on) "SELECTED" else "SELECT", selected = on) { ProcSelection.set(ctx, side, ap, if (on) null else ProcSelection.fromTypical(t)) }
                    R("${t.label} · ${t.n} flights · ±${"%.1f".format(t.spreadNm)} NM", AvInstr.text, 11)
                }
            }
        } else if (!AdsbStore.hasTypical(ctx, ap)) R("$ap typical tracks not downloaded. Get the Flight Pack on PLAN.", AvInstr.dim, 11)
        else R("$ap: no typical ${if (isDep) "departures" else "arrivals"} yet (needs 3+ flights seen by adsb.lol feeders).", AvInstr.dim, 11)
    }
}
