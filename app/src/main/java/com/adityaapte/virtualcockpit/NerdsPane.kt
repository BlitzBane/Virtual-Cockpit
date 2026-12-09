package com.adityaapte.virtualcockpit

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class NerdPage(val label: String) { SKY("SKY"), CABIN("CABIN"), GNSS("GNSS RAW") }

val constellationName = mapOf(1 to "GPS", 2 to "SBAS", 3 to "GLONASS", 4 to "QZSS", 5 to "BEIDOU", 6 to "GALILEO", 7 to "NavIC")
private val constellationColor = mapOf(1 to Color(0xFF45E07C), 2 to Color(0xFFFFC21A), 3 to Color(0xFFFF5A5A), 4 to Color(0xFFB388FF),
    5 to Color(0xFFFF8A3D), 6 to Color(0xFF3FD6FF), 7 to Color(0xFFFF5AD9))
private val GAGAN = setOf(127, 128, 132)

/** Stats for nerds: every raw number lives here, so the flying screens stay clean. */
@Composable
fun NerdsPane(nav: NavData, flight: FlightDataSource, modifier: Modifier = Modifier) {
    var page by rememberSaveable { mutableStateOf(NerdPage.SKY) }
    Column(modifier.fillMaxSize().background(Av.bg)) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NerdPage.entries.forEach { p -> AvChip(p.label, selected = page == p) { page = p } }
        }
        when (page) {
            NerdPage.GNSS -> RawDataScreen(nav = nav, flight = flight, modifier = Modifier.fillMaxSize())
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (page == NerdPage.SKY) Sky(nav) else CabinPage(nav)
            }
        }
    }
}

@Composable private fun L(t: String, c: Color = Av.text, s: Int = 12) = Text(t, color = c, fontSize = s.sp, fontFamily = Av.mono)

@Composable
private fun Sky(nav: NavData) {
    val cs by CabinSensors.state.collectAsState()
    cs.interference?.let { L("⚠ $it", Av.amber, 13) }
    val trk = nav.trackDeg
    // Sky dome: north up (or track up in flight), rings at 0/30/60 deg elevation; dot size = C/N0, filled = used.
    val up = if ((nav.groundSpeedKt ?: 0.0) > 50 && trk != null) trk else 0.0
    Canvas(Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(1f).padding(6.dp)) {
        val r = size.minDimension / 2 - 10
        val c = Offset(size.width / 2, size.height / 2)
        listOf(1f, 2 / 3f, 1 / 3f).forEach { drawCircle(Color(0x40FFFFFF), r * it, c, style = Stroke(1.5f)) }
        drawLine(Color(0x40FFFFFF), Offset(c.x, c.y - r), Offset(c.x, c.y + r)); drawLine(Color(0x40FFFFFF), Offset(c.x - r, c.y), Offset(c.x + r, c.y))
        nav.satellites.forEach { s ->
            val a = Math.toRadians(s.azimuthDeg - up)
            val d = r * (1 - s.elevationDeg / 90f)
            val p = Offset(c.x + (d * sin(a)).toFloat(), c.y - (d * cos(a)).toFloat())
            val col = constellationColor[s.constellation] ?: Color.White
            val rad = (3 + s.cn0DbHz / 6f).coerceIn(3f, 11f)
            if (s.usedInFix) drawCircle(col, rad, p) else drawCircle(col, rad, p, style = Stroke(2f))
        }
    }
    L(if (up != 0.0) "Track up: left of the plot = left of the aircraft" else "North up", Av.dim, 10)
    L(constellationName.entries.joinToString("  ") { (k, v) -> "$v ${nav.satellites.count { it.constellation == k && it.usedInFix }}/${nav.satellites.count { it.constellation == k }}" }, Av.text, 11)
    val gagan = nav.satellites.filter { it.constellation == 2 && it.svid in GAGAN }
    L("GAGAN (SBAS): " + if (gagan.isEmpty()) "not seen" else gagan.joinToString { "PRN ${it.svid} ${"%.0f".format(it.cn0DbHz)} dB-Hz${if (it.usedInFix) " in use" else ""}" },
        if (gagan.any { it.usedInFix }) Av.green else Av.dim, 11)
    val navic = nav.satellites.filter { it.constellation == 7 }
    L("NavIC: ${navic.count { it.usedInFix }} in use of ${navic.size} seen", if (navic.any { it.usedInFix }) Av.green else Av.dim, 11)
    cs.windowSide?.let { L("Window side: $it (fuselage shadows the far side)", Av.cyan, 13) }
    if (cs.cn0Left != null || cs.cn0Right != null) L("Low satellites C/N0  left ${cs.cn0Left?.let { "%.0f".format(it) } ?: "--"}  right ${cs.cn0Right?.let { "%.0f".format(it) } ?: "--"} dB-Hz", Av.dim, 11)
    L("GNSS clock: " + (cs.gnssUtcMs?.let { "${fmtUtc(it)}  phone ${if ((cs.clockOffsetMs ?: 0) >= 0) "+" else ""}${cs.clockOffsetMs} ms" } ?: if (cs.measurementsSupported == false) "raw measurements not supported" else "waiting"), Av.text, 11)
    if (cs.agcDb.isNotEmpty()) L("AGC " + cs.agcDb.entries.joinToString("  ") { "${constellationName[it.key] ?: it.key} ${"%.1f".format(it.value)} dB" }, Av.dim, 11)
    if (cs.channels.isNotEmpty()) L("CHANNELS  " + cs.channels.entries.joinToString("  ") { (k, v) -> (if (v) "✓" else "✕") + k }, Av.dim, 10)
    L("C/N0 drops, a satellite collapse or position jumps raise the interference note (GNSS jamming and spoofing are reported near some borders).", Av.dim, 9)
}

@Composable
private fun CabinPage(nav: NavData) {
    val ctx = LocalContext.current
    val cs by CabinSensors.state.collectAsState()
    val ch = cs.channels
    if (ch["Barometer"] == false) L("No barometer on this phone: cabin pressure pages are hidden; altitude uses GPS.", Av.dim, 11)
    if (ch["Barometer"] != false) L("CABIN ALT ${cs.cabinAltFt?.roundToInt() ?: "---"} ft   RATE ${cs.cabinRateFpm?.let { "%+d".format(it.roundToInt()) } ?: "---"} fpm", Av.cyan, 13)
    if (ch["Barometer"] != false) L("Cabin ${cs.cabinHpa?.let { "%.1f".format(it) } ?: "---"} hPa   ΔP ${cs.diffPsi?.let { "%.1f psi".format(it) } ?: "--- (needs GPS altitude)"}", Av.text)
    L("G ${cs.g?.let { "%.2f".format(it) } ?: "--"}   min ${cs.gMin?.let { "%.2f".format(it) } ?: "--"}   max ${cs.gMax?.let { "%.2f".format(it) } ?: "--"}", Av.text, 13)
    L("Turbulence now: ${cs.turb ?: "--"} (RMS ${cs.rmsG?.let { "%.3f".format(it) } ?: "--"} g)", when (cs.turb) {
        com.adityaapte.virtualcockpit.navmath.Cabin.Turb.MODERATE, com.adityaapte.virtualcockpit.navmath.Cabin.Turb.SEVERE -> Av.amber; else -> Av.text })
    if (cs.turbLog.isNotEmpty()) {
        val bad = cs.turbLog.count { it.cls >= com.adityaapte.virtualcockpit.navmath.Cabin.Turb.MODERATE }
        L("Turbulence log: ${cs.turbLog.size} min logged, $bad min moderate or worse", Av.dim, 11)
        Canvas(Modifier.fillMaxWidth().padding(vertical = 2.dp).aspectRatio(8f)) {
            val w = size.width / cs.turbLog.size.coerceAtLeast(1)
            cs.turbLog.forEachIndexed { i, t ->
                val col = when (t.cls) { com.adityaapte.virtualcockpit.navmath.Cabin.Turb.SMOOTH -> Color(0xFF2E7D32); com.adityaapte.virtualcockpit.navmath.Cabin.Turb.LIGHT -> Color(0xFFFFC21A)
                    com.adityaapte.virtualcockpit.navmath.Cabin.Turb.MODERATE -> Color(0xFFFF8A3D); else -> Color(0xFFE53935) }
                val h = (t.rmsG / 0.4).coerceIn(0.05, 1.0).toFloat() * size.height
                drawRect(col, Offset(i * w, size.height - h), androidx.compose.ui.geometry.Size(w.coerceAtLeast(1f), h))
            }
        }
    }
    L("Takeoff roll peak ${cs.takeoffAccelG?.let { "%.2f g".format(it) } ?: "--"}   Touchdown ${cs.touchdownG?.let { "%.2f g".format(it) } ?: "--"}", Av.text)
    if (ch["Light"] != false) L("Light ${cs.lux?.roundToInt() ?: "--"} lux", Av.text)
    cs.crabDeg?.let { L("Crab (compass vs track, experimental): ${if (it >= 0) "R" else "L"}${kotlin.math.abs(it).roundToInt()}°", Av.dim, 11) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) CabinSensors.setSound(ctx, true) }
    if (ch["Microphone"] != false) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AvChip(if (cs.soundOn) "SOUND ON" else "SOUND LEVEL", selected = cs.soundOn) {
            if (cs.soundOn) CabinSensors.setSound(ctx, false) else mic.launch(Manifest.permission.RECORD_AUDIO)
        }
        cs.soundDb?.let { L("≈ ${it.roundToInt()} dB (uncalibrated)", Av.text, 13) }
    }
    L("Sound: level only, nothing is recorded or kept. Phone sensors in a cabin are rough guides, not aircraft data.", Av.dim, 9)
}
