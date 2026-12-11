package com.adityaapte.virtualcockpit

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Cities with at least 15,000 people (GeoNames, CC BY 4.0), loaded once from assets. */
object CityIndex {
    class City(val name: String, val country: String, val lat: Double, val lon: Double, val population: Int)

    @Volatile private var cities: List<City>? = null

    fun get(ctx: Context): List<City> = cities ?: synchronized(this) {
        cities ?: runCatching {
            ctx.assets.open("data/cities15k.csv").bufferedReader().useLines { lines ->
                lines.drop(1).mapNotNull { l ->
                    val c = l.split(',')
                    if (c.size < 5) null else City(c[0], c[1], c[2].toDouble(), c[3].toDouble(), c[4].toInt())
                }.toList()
            }
        }.getOrDefault(emptyList()).also { cities = it }
    }
}

/** Position projected along a great circle: dead reckoning from the last fix. */
private fun project(lat: Double, lon: Double, trackDeg: Double, distNm: Double): Pair<Double, Double> {
    val d = distNm / 3440.065
    val p1 = Math.toRadians(lat)
    val l1 = Math.toRadians(lon)
    val t = Math.toRadians(trackDeg)
    val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(t))
    val l2 = l1 + atan2(sin(t) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
    return Math.toDegrees(p2) to ((Math.toDegrees(l2) + 540) % 360 - 180)
}

private class Around(
    val estimated: Boolean,
    val fixAgeS: Long?,
    val lat: Double,
    val lon: Double,
    val trackDeg: Double?,
    val airports: List<Item>,
    val cities: List<Item>
)

private class Item(val title: String, val sub: String, val distNm: Double, val bearingMag: Double, val rel: Double?, val extra: String = "")

/**
 * AROUND: what is near the aircraft, from GPS and bundled data only (works in airplane mode).
 * Nearest airports, cities below and out of each window, fix age, and a dead-reckoned position
 * through GPS dropouts (last ground speed and track, held for up to 15 minutes).
 */
@Composable
fun AroundPane(nav: NavData, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val repo = remember { AirportRepository.get(ctx) }
    var state by remember { mutableStateOf<Around?>(null) }
    var tick by remember { mutableStateOf(0) }

    // Last good fix, kept for dead reckoning.
    val lastRef = remember { arrayOfNulls<NavData>(1) }
    if (nav.gpsValid && nav.lat != null && nav.lon != null) lastRef[0] = nav

    LaunchedEffect(Unit) { while (true) { delay(3000); tick++ } }

    LaunchedEffect(tick, nav.gpsValid) {
        val l = lastRef[0] ?: return@LaunchedEffect
        val la = l.lat ?: return@LaunchedEffect
        val lo = l.lon ?: return@LaunchedEffect
        val ageS = l.fixTimeMs?.let { (SystemClock.elapsedRealtime() - it) / 1000 }
        val gs = l.speedMps?.let { it * 1.943844 }
        val trk = l.trackDeg
        val estimated = !nav.gpsValid
        val (lat, lon) = if (estimated && ageS != null && ageS < 900 && gs != null && gs > 40 && trk != null) {
            project(la, lo, trk, gs * ageS / 3600.0)
        } else la to lo
        val decl = nav.declinationDeg ?: l.declinationDeg ?: 0.0
        val altFt = l.mslAltitudeM?.let { it * M_TO_FT } ?: l.indicatedAltitudeFt
        fun rel(brgTrue: Double) = trk?.takeIf { (gs ?: 0.0) > 40 }?.let { ((brgTrue - it) % 360 + 360) % 360 }

        val result = withContext(Dispatchers.IO) {
            val apts = runCatching { repo.nearestAirports(lat, lon, 6, radiusDeg = 3.0, types = setOf("large_airport", "medium_airport")) }
                .getOrDefault(emptyList()).map { (a, d) ->
                    val b = initialBearingDeg(lat, lon, a.lat, a.lon)
                    // Illustrative only: an airliner glides roughly 3 NM per 1,000 ft.
                    val glide = altFt?.let { if (it > 3000 && d < it / 1000.0 * 3.0) "within glide range (est.)" else "" } ?: ""
                    Item(a.icao ?: "?", a.name, d, trueToMagnetic(b, decl), rel(b), glide)
                }
            val cities = CityIndex.get(ctx).asSequence()
                .filter { abs(it.lat - lat) < 1.2 && abs(it.lon - lon) < 1.4 }
                .map { it to distanceNm(lat, lon, it.lat, it.lon) }
                .filter { it.second < 60 }
                .sortedByDescending { (c, d) -> c.population / (1.0 + d * d / 25.0) } // big and close first
                .take(10)
                .sortedBy { it.second }
                .map { (c, d) ->
                    val b = initialBearingDeg(lat, lon, c.lat, c.lon)
                    Item(c.name, "pop. ${"%,d".format(c.population)}", d, trueToMagnetic(b, decl), rel(b))
                }.toList()
            Around(estimated, ageS, lat, lon, trk, apts, cities)
        }
        state = result
    }

    Column(
        modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val s = state
        // Fix status
        Section("POSITION") {
            when {
                s == null -> Line("Waiting for a GPS fix…", Av.dim)
                s.estimated -> {
                    Line("GPS LOST · DEAD RECKONING", Av.amber, bold = true)
                    Line("Last fix ${s.fixAgeS?.let { fmtAge(it) } ?: "—"} ago. Position estimated from the last ground speed and track.", Av.amber)
                }
                else -> Line("GPS fix · age ${s.fixAgeS?.let { fmtAge(it) } ?: "—"} · ${nav.gpsRateHz?.let { "%.1f Hz".format(it) } ?: "— Hz"}", Av.green)
            }
            if (s != null) Line("%.4f°, %.4f°".format(s.lat, s.lon), Av.text)
            nav.pressureHpa?.let { p ->
                val cabinFt = com.adityaapte.virtualcockpit.navmath.baroAltitudeM(p, 1013.25) * M_TO_FT
                Line("Cabin altitude ${"%,d".format((cabinFt / 50).roundToInt() * 50)} ft (from the phone's barometer)", Av.dim)
            }
            DrEta(nav, s)
        }
        Section("OUT THE WINDOW") {
            if (s == null) Line("Waiting for a GPS fix…", Av.dim)
            else if (s.cities.isEmpty()) Line("No towns of 15,000+ people within 60 NM.", Av.dim)
            s?.cities?.forEach { RowLine(it) }
            if (s?.trackDeg == null) Line("Left/right sides appear once moving faster than 40 kt.", Av.dim)
        }
        Section("NEAREST AIRPORTS") {
            if (s == null) Line("Waiting for a GPS fix…", Av.dim)
            else if (s.airports.isEmpty()) Line("None within about 180 NM.", Av.dim)
            s?.airports?.forEach { RowLine(it) }
        }
        Text(
            "For curiosity, not for navigation. Places: GeoNames (CC BY 4.0). Airports: OurAirports.",
            color = Av.dim, fontSize = AvType.md
        )
    }
}

@Composable
private fun DrEta(nav: NavData, s: Around?) {
    val to = nav.directTo.to ?: return
    if (s == null) return
    val d = distanceNm(s.lat, s.lon, to.lat, to.lon)
    val gs = nav.groundSpeedKt ?: nav.speedMps?.let { it * 1.943844 }
    val ete = if (gs != null && gs > 40) d / gs * 60 else null
    Line(
        "→ ${to.ident} ${"%,d".format(d.roundToInt())} NM" +
            (ete?.let { " · ETE %d:%02d".format((it / 60).toInt(), (it % 60).toInt()) } ?: "") +
            if (s.estimated) " (estimated)" else "",
        if (s.estimated) Av.amber else Av.magenta, bold = true
    )
}

private fun fmtAge(s: Long) = if (s < 120) "$s s" else "${s / 60} min"

/** "LEFT · 10 o'clock" style side cue from the relative bearing. */
private fun side(rel: Double?, dist: Double): Pair<String, Color> {
    if (dist < 4) return "BELOW" to Av.green
    if (rel == null) return "" to Av.dim
    val clock = ((rel / 30.0).roundToInt().let { if (it == 0) 12 else it }).let { if (it > 12) it - 12 else it }
    return when {
        rel < 20 || rel > 340 -> "AHEAD · $clock o'clock" to Av.cyan
        rel in 160.0..200.0 -> "BEHIND" to Av.dim
        rel < 180 -> "RIGHT · $clock o'clock" to Av.green
        else -> "LEFT · $clock o'clock" to Av.amber
    }
}

@Composable
private fun RowLine(r: Item) {
    val (sd, col) = side(r.rel, r.distNm)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(r.title, color = Av.text, fontSize = AvType.xl2, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.sub + if (r.extra.isNotEmpty()) " · ${r.extra}" else "", color = Av.dim, fontSize = AvType.md, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.width(150.dp)) {
            Text("${r.distNm.roundToInt()} NM · ${r.bearingMag.roundToInt().toString().padStart(3, '0')}°", color = Av.text, fontSize = AvType.xl, fontFamily = Av.mono)
            if (sd.isNotEmpty()) Text(sd, color = col, fontSize = AvType.base, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Av.panel, RoundedCornerShape(8.dp)).border(1.dp, Av.line, RoundedCornerShape(8.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = Av.green, fontSize = AvType.base, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun Line(t: String, c: Color, bold: Boolean = false) =
    Text(t, color = c, fontSize = AvType.lg, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, lineHeight = AvType.heading3)
