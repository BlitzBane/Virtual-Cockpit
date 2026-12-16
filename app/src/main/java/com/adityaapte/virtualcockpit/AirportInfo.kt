package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.navmath.Ad2Data
import com.adityaapte.virtualcockpit.navmath.GeoPoint
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import com.adityaapte.virtualcockpit.navmath.wrap360
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt

private val SERVICE_ORDER = listOf("ATIS", "OTHER", "DEL", "SMC", "GND", "TWR", "APP", "RADAR", "ACC", "FIS", "ALRS", "SAR")
private val SERVICE_NAME = mapOf("SMC" to "GROUND", "OTHER" to "DELIVERY / OTHER", "ALRS" to "EMERGENCY")

fun fmtMhz(v: Double): String = "%.3f".format(v).let { s -> if (s.endsWith("00")) s.dropLast(1) else s }

private fun fmtLatLon(p: GeoPoint): String {
    fun dms(v: Double, pos: Char, neg: Char, w: Int): String {
        val a = abs(v); val d = a.toInt(); val m = ((a - d) * 60).toInt(); val s = ((a - d) * 3600 - m * 60)
        return "%0${w}d°%02d'%04.1f\"%c".format(d, m, s, if (v >= 0) pos else neg)
    }
    return dms(p.lat, 'N', 'S', 2) + " " + dms(p.lon, 'E', 'W', 3)
}

/** Clean airport facts card from the parsed official AD 2: runways, frequencies and radio aids. */
@Composable
fun AirportInfoCard(rec: AipRecord, modifier: Modifier = Modifier, name: String? = null) {
    val ad = rec.data
    val year = remember { Calendar.getInstance().let { it.get(Calendar.YEAR) + it.get(Calendar.DAY_OF_YEAR) / 366.0 } }
    val mv = ad.magVarAt(year)
    Column(modifier.fillMaxSize().background(Av.bg).verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            Text(ad.icao + (name?.let { " · ${it.uppercase()}" } ?: ""), color = Av.text, fontSize = AvType.titleSize, fontWeight = FontWeight.Bold, fontFamily = Av.mono)
            Text(
                listOfNotNull(
                    ad.elevationFt?.let { "ELEV ${it.roundToInt()} ft" },
                    mv?.let { "VAR %.1f°%s".format(abs(it), if (it >= 0) "E" else "W") },
                    ad.arp?.let { "ARP ${fmtLatLon(it)}" },
                ).joinToString("  ·  "),
                color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono,
            )
        }

        val ctx = androidx.compose.ui.platform.LocalContext.current
        val wx = remember(ad.icao) { WeatherStore.airport(ctx, ad.icao) }
        if (wx != null && (wx.metar != null || wx.taf != null)) {
            val min = (System.currentTimeMillis() - wx.fetchedMs) / 60_000
            Accordion("WX  ·  saved ${if (min < 120) "$min min" else "${min / 60} h"} ago", color = if (min > 180) Av.amber else Av.dim) {
                Column {
                    wx.metar?.let { Text(it, color = Av.text, fontSize = AvType.md, fontFamily = Av.mono) }
                    wx.taf?.let { Text(it, color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono) }
                }
            }
        }

        // Threshold elevations the AIP leaves out: Copernicus DEM samples (marked ~), downloaded on demand.
        var demThr by remember(ad.icao) { mutableStateOf<Map<String, Int>>(emptyMap()) }
        LaunchedEffect(ad.icao) {
            if (ad.runways.any { it.thrElevFt == null }) demThr = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ThresholdStore.forAirport(ctx, ad.icao) }
        }
        Section("RUNWAYS") {
            // Fits a phone width without sideways scrolling; notes go on a line under the runway.
            Column {
                HeaderRow(listOf("RWY" to 40.dp, "°M" to 44.dp, "SIZE m" to 84.dp, "THR ft" to 48.dp, "TORA" to 48.dp, "LDA" to 48.dp))
                ad.runways.forEach { r ->
                    val mag = mv?.let { "%03.0f".format(wrap360(trueToMagnetic(r.trueBearingDeg, it))) } ?: "—"
                    DataRow(
                        listOf(
                            r.designator to 40.dp, mag to 44.dp,
                            (if (r.lengthM != null) "${r.lengthM}x${r.widthM ?: "—"}" else "—") to 84.dp,
                            (r.thrElevFt?.roundToInt()?.toString() ?: demThr[r.designator.uppercase()]?.let { "~$it" } ?: "—") to 48.dp,
                            (r.tora?.toString() ?: "—") to 48.dp, (r.lda?.toString() ?: "—") to 48.dp,
                        ),
                        highlight = 0,
                    )
                    val note = listOfNotNull(r.displacedM?.let { "THR displaced $it m" }, r.surface).joinToString(", ")
                    if (note.isNotBlank()) Text(note, color = Av.dim, fontSize = AvType.md, modifier = Modifier.padding(start = 40.dp, bottom = 2.dp))
                }
            }
        }

        Section("FREQUENCIES (MHz)") {
            val groups = ad.frequencies.groupBy { it.service }.toList().sortedBy { (svc, _) -> SERVICE_ORDER.indexOf(svc).let { if (it < 0) 99 else it } }
            groups.forEach { (svc, list) ->
                list.groupBy { it.callsign }.forEach { (call, fs) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(SERVICE_NAME[svc] ?: svc, color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono, modifier = Modifier.width(92.dp))
                        Text(fs.joinToString("  ") { fmtMhz(it.mhz) }, color = Av.cyan, fontSize = AvType.xl, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(call, color = Av.text, fontSize = AvType.md, maxLines = 1, modifier = Modifier.width(130.dp))
                    }
                }
            }
            if (ad.frequencies.isEmpty()) Text("None found in AD 2.18.", color = Av.amber, fontSize = AvType.base)
        }

        Section("ILS") {
            if (ad.ilsRunways.isEmpty()) Text("No ILS in AD 2.19.", color = Av.dim, fontSize = AvType.base)
            ad.ilsRunways.forEach { rw ->
                val (loc, gp, dme) = ad.ils(rw)!!
                val crs = ad.runway(rw)?.trueBearingDeg?.let { t -> mv?.let { "%03d°".format(wrap360(trueToMagnetic(t, it)).roundToInt().let { v -> if (v == 0) 360 else v }) } } ?: "—"
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text("RWY $rw", color = Av.text, fontSize = AvType.lg, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.width(72.dp))
                    Text("${loc.ident ?: "—"}  ${loc.freq?.let { "%.2f".format(it) } ?: "—"}", color = Av.green, fontSize = AvType.lg, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.width(120.dp))
                    Text(
                        listOfNotNull("CRS $crs", gp?.glideAngleDeg?.let { "GS %.1f°".format(it) }, dme?.channel?.let { "DME $it" }, loc.category).joinToString(" · "),
                        color = Av.text, fontSize = AvType.base, fontFamily = Av.mono,
                    )
                }
                listOfNotNull(loc, gp, dme).flatMap { aid -> aid.remarks.map { "${aid.type}: $it" } }.forEach {
                    Text("⚠ $it", color = Av.amber, fontSize = AvType.base, modifier = Modifier.padding(start = 72.dp, bottom = 2.dp))
                }
            }
        }

        val others = ad.navaids.filter { it.runway == null }
        if (others.isNotEmpty()) Section("NAVAIDS") {
            others.forEach { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(a.type, color = Av.dim, fontSize = AvType.base, fontFamily = Av.mono, modifier = Modifier.width(92.dp))
                    Text(a.ident ?: "—", color = Av.green, fontSize = AvType.lg, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                    Text(
                        listOfNotNull(a.freq?.let { if (a.freqUnit == "KHZ") "${it.roundToInt()} kHz" else "%.2f".format(it) }, a.channel?.let { "CH $it" }).joinToString(" · "),
                        color = Av.text, fontSize = AvType.base, fontFamily = Av.mono,
                    )
                }
                a.remarks.forEach { Text("⚠ $it", color = Av.amber, fontSize = AvType.base, modifier = Modifier.padding(start = 92.dp, bottom = 2.dp)) }
            }
        }

        if (ad.warnings.isNotEmpty()) Section("DATA CHECKS", Av.amber) {
            ad.warnings.forEach { Text("• $it", color = Av.text, fontSize = AvType.base) }
        }
        Text(
            "Source: AAI eAIP AD 2${rec.amendment?.let { " ($it)" } ?: ""}. Check NOTAMs. Not for navigation.",
            color = Av.dim, fontSize = AvType.md,
        )
    }
}

@Composable
private fun Section(title: String, color: Color = Av.cyan, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().border(1.dp, Av.line).background(Av.panel).padding(8.dp)) {
        Text(title, color = color, fontSize = AvType.base, fontWeight = FontWeight.Bold, fontFamily = Av.mono, modifier = Modifier.padding(bottom = 4.dp))
        content()
    }
}

@Composable
private fun HeaderRow(cols: List<Pair<String, Dp>>) = Row {
    cols.forEach { (t, w) -> Text(t, color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono, modifier = Modifier.width(w).padding(vertical = 2.dp)) }
}

@Composable
private fun DataRow(cols: List<Pair<String, Dp>>, highlight: Int) = Row {
    cols.forEachIndexed { i, (t, w) ->
        Text(
            t, color = if (i == highlight) Av.text else Av.text.copy(alpha = 0.9f), fontSize = AvType.base, fontFamily = Av.mono,
            fontWeight = if (i == highlight) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
            modifier = Modifier.width(w).padding(vertical = 2.dp),
        )
    }
}

/** One-line summary for Plan: "2 runways · 2 ILS · 5 frequencies". */
fun aipSummary(ad: Ad2Data) = listOf(
    "${ad.runways.size / 2} runway${if (ad.runways.size / 2 == 1) "" else "s"}",
    "${ad.ilsRunways.size} ILS",
    "${ad.frequencies.size} frequencies",
).joinToString(" · ") + if (ad.warnings.isNotEmpty()) " · ${ad.warnings.size} data check${if (ad.warnings.size == 1) "" else "s"}" else ""
