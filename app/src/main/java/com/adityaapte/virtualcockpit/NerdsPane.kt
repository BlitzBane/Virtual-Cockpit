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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.DisposableEffect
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

private enum class NerdPage(val label: String) { LIVE("ADS-B"), SKY("SKY"), CABIN("CABIN"), SOUND("SOUND"), WIFI("WI-FI"), HORIZON("HORIZON"), EVENTS("EVENTS"), GNSS("GNSS RAW"), CONTROLS("CONTROLS") }

val constellationName = mapOf(1 to "GPS", 2 to "SBAS", 3 to "GLONASS", 4 to "QZSS", 5 to "BEIDOU", 6 to "GALILEO", 7 to "NavIC")
private val constellationColor = mapOf(1 to Color(0xFF45E07C), 2 to Color(0xFFFFC21A), 3 to Color(0xFFFF5A5A), 4 to Color(0xFFB388FF),
    5 to Color(0xFFFF8A3D), 6 to Color(0xFF3FD6FF), 7 to Color(0xFFFF5AD9))
/** SBAS PRN -> system, worldwide (PRN assignments as broadcast in 2026; a PRN not listed shows as "SBAS"). */
private val SBAS_SYSTEM = mapOf(
    131 to "WAAS", 133 to "WAAS", 135 to "WAAS", 138 to "WAAS",
    121 to "EGNOS", 123 to "EGNOS", 126 to "EGNOS", 136 to "EGNOS",
    129 to "MSAS", 137 to "MSAS",
    127 to "GAGAN", 128 to "GAGAN", 132 to "GAGAN",
    125 to "SDCM", 140 to "SDCM", 141 to "SDCM",
    130 to "BDSBAS", 143 to "BDSBAS", 144 to "BDSBAS",
    134 to "KASS",
    122 to "SouthPAN",
)

/** Stats for nerds: every raw number lives here, so the flying screens stay clean. */
@Composable
fun NerdsPane(nav: NavData, flight: FlightDataSource, modifier: Modifier = Modifier) {
    var page by rememberSaveable { mutableStateOf(NerdPage.SKY) }
    val cs by CabinSensors.state.collectAsState()
    val off by Features.off.collectAsState()
    val ch = cs.channels
    fun on(f: AppFeature) = f.name !in off && ch[f.channel] != false
    // A page shows only when at least one of its functions has its input channel and is switched on.
    val pages = NerdPage.entries.filter { p -> when (p) {
        NerdPage.SOUND -> on(AppFeature.SOUND) || on(AppFeature.ENGINE_TONE) || on(AppFeature.CHIMES)
        NerdPage.WIFI -> (AppFeature.WIFI_PORTAL.name !in off) || (AppFeature.WIFI_AIRLINE.name !in off)
        NerdPage.HORIZON -> on(AppFeature.CAMERA_HORIZON)
        NerdPage.LIVE -> nav.live != null
        else -> true
    } }
    val cur = if (page in pages) page else NerdPage.SKY
    Column(modifier.fillMaxSize().background(Av.bg)) {
        val tabScroll = rememberScrollState()
        Row(Modifier.fillMaxWidth().fadingEdgesX(tabScroll).horizontalScroll(tabScroll).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pages.forEach { p -> AvChip(p.label, selected = cur == p) { page = p } }
        }
        when (cur) {
            NerdPage.GNSS -> RawDataScreen(nav = nav, flight = flight, modifier = Modifier.fillMaxSize())
            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                when (cur) {
                    NerdPage.SKY -> Sky(nav)
                    NerdPage.LIVE -> LivePage(nav)
                    NerdPage.CABIN -> CabinPage(nav)
                    NerdPage.SOUND -> SoundPage()
                    NerdPage.WIFI -> WifiPage()
                    NerdPage.HORIZON -> HorizonPage()
                    NerdPage.EVENTS -> EventsPage()
                    NerdPage.CONTROLS -> FeatureControlPanel(LocalContext.current, ch)
                    NerdPage.GNSS -> Unit
                }
            }
        }
    }
}

@Composable private fun L(t: String, c: Color = Av.text, s: Int = 12) = Text(t, color = c, fontSize = s.sp, fontFamily = Av.mono)

/** Flight tracker: every field of the last adsb.lol report, raw, plus what the instruments derive from it. */
@Composable
private fun LivePage(nav: NavData) {
    val l = nav.live ?: return
    val f = l.last
    L("${f.callsign ?: "-"} · ${f.reg ?: "-"} · ${f.type ?: "-"} · hex ${f.hex.uppercase()}", Av.green, 14)
    L("Report age %.1f s (position seen %.1f s before the response) · source ${f.source ?: "?"}".format(l.ageS, f.posAgeS), if (l.stale) Av.amber else Av.text, 11)
    L("Shown: bank %.1f° (%s) · pitch %.1f° (flight path + body angle) · turn %.2f°/s".format(l.rollDeg, if (l.rollMeasured) "broadcast roll" else "from turn rate", l.pitchDeg, l.turnRateDps), Av.cyan, 11)
    L("Altitude shown %s ft = pressure alt %s ft corrected by the aircraft's altimeter setting %s".format(
        f.indicatedAltFt?.let { "%,.0f".format(it) } ?: "-", f.altBaroFt?.let { "%,.0f".format(it) } ?: "-", f.navQnhHpa?.let { "%.1f hPa".format(it) } ?: "(not broadcast)"), Av.dim, 11)
    L("Raw report", Av.dim, 11)
    f.raw.forEach { (k, v) -> L("$k  $v", Av.text, 11) }
    L(LiveTrackStore.ATTRIBUTION, Av.dim, 10)
}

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
    val sbas = nav.satellites.filter { it.constellation == 2 }
    L("SBAS: " + if (sbas.isEmpty()) "none seen" else sbas.sortedBy { it.svid }.joinToString { "${SBAS_SYSTEM[it.svid] ?: "SBAS"} PRN ${it.svid} ${"%.0f".format(it.cn0DbHz)} dB-Hz${if (it.usedInFix) " in use" else ""}" },
        if (sbas.any { it.usedInFix }) Av.green else Av.dim, 11)
    val navic = nav.satellites.filter { it.constellation == 7 }
    L("NavIC: ${navic.count { it.usedInFix }} in use of ${navic.size} seen", if (navic.any { it.usedInFix }) Av.green else Av.dim, 11)
    cs.windowSide?.let { L("Window side: $it (fuselage shadows the far side)", Av.cyan, 13) }
    if (cs.cn0Left != null || cs.cn0Right != null) L("Low satellites C/N0  left ${cs.cn0Left?.let { "%.0f".format(it) } ?: "--"}  right ${cs.cn0Right?.let { "%.0f".format(it) } ?: "--"} dB-Hz", Av.dim, 11)
    if (featureOn(AppFeature.SUN_COMPASS) && nav.lat != null && nav.lon != null) {
        val now = System.currentTimeMillis()
        val el = com.adityaapte.virtualcockpit.navmath.Fms.sunElevationDeg(now, nav.lat!!, nav.lon!!)
        val az = com.adityaapte.virtualcockpit.navmath.Fms.sunAzimuthDeg(now, nav.lat!!, nav.lon!!)
        val dip = com.adityaapte.virtualcockpit.navmath.Fms.horizonDipDeg(nav.indicatedAltitudeFt ?: 0.0)
        val rel = trk?.let { com.adityaapte.virtualcockpit.navmath.Fms.sunClock(az, it) }
        L("SUN az ${az.roundToInt()}° el ${"%.1f".format(el)}°" + (rel?.let { "  ${it.first} o'clock, ${it.second}" } ?: "") +
            if (el < 0 && el > -dip) "  (below horizon on the ground, visible from altitude)" else "", if (el > -dip) Av.amber else Av.dim, 11)
    }
    if (featureOn(AppFeature.IONOSPHERE) && cs.channels["Dual-frequency L5/E5"] == true)
        L("IONO slant TEC ${cs.ionoTecu?.let { "%.0f TECU (L1 delay ≈ %.1f m)".format(it, com.adityaapte.virtualcockpit.navmath.Ionosphere.l1DelayM(it)) } ?: "waiting"}  · ${cs.ionoSats} sats L1+L5 (uncalibrated)", Av.text, 11)
    if (featureOn(AppFeature.GNSS_CLOCK)) L("GNSS clock: " + (cs.gnssUtcMs?.let { "${fmtUtc(it)}  phone ${if ((cs.clockOffsetMs ?: 0) >= 0) "+" else ""}${cs.clockOffsetMs} ms" } ?: if (cs.measurementsSupported == false) "raw measurements not supported" else "waiting"), Av.text, 11)
    if (featureOn(AppFeature.GNSS_CLOCK) && cs.agcDb.isNotEmpty()) L("AGC " + cs.agcDb.entries.joinToString("  ") { "${constellationName[it.key] ?: it.key} ${"%.1f".format(it.value)} dB" }, Av.dim, 11)
    if (cs.channels.isNotEmpty()) L("CHANNELS  " + cs.channels.entries.joinToString("  ") { (k, v) -> (if (v) "✓" else "✕") + k }, Av.dim, 10)
    L("C/N0 drops, a satellite collapse or position jumps raise the interference note (GNSS jamming and spoofing are reported near some borders).", Av.dim, 9)
}

@Composable
private fun CabinPage(nav: NavData) {
    val ctx = LocalContext.current
    val cs by CabinSensors.state.collectAsState()
    val ch = cs.channels
    if (ch["Barometer"] == false) L("No barometer on this phone: cabin pressure pages are hidden; altitude uses GPS.", Av.dim, 11)
    val press = ch["Barometer"] != false && featureOn(AppFeature.CABIN_PRESSURE)
    if (press) EcamCabPress(cs, nav)
    if (press) L("CABIN ALT ${cs.cabinAltFt?.roundToInt() ?: "---"} ft   RATE ${cs.cabinRateFpm?.let { "%+d".format(it.roundToInt()) } ?: "---"} fpm", Av.cyan, 13)
    if (press) L("Cabin ${cs.cabinHpa?.let { "%.1f".format(it) } ?: "---"} hPa   ΔP ${cs.diffPsi?.let { "%.1f psi".format(it) } ?: "--- (needs GPS altitude)"}", Av.text)
    if (featureOn(AppFeature.G_METER)) L("G ${cs.g?.let { "%.2f".format(it) } ?: "--"}   min ${cs.gMin?.let { "%.2f".format(it) } ?: "--"}   max ${cs.gMax?.let { "%.2f".format(it) } ?: "--"}", Av.text, 13)
    if (featureOn(AppFeature.G_METER)) L("Turbulence now: ${cs.turb ?: "--"} (RMS ${cs.rmsG?.let { "%.3f".format(it) } ?: "--"} g)", when (cs.turb) {
        com.adityaapte.virtualcockpit.navmath.Cabin.Turb.MODERATE, com.adityaapte.virtualcockpit.navmath.Cabin.Turb.SEVERE -> Av.amber; else -> Av.text })
    if (featureOn(AppFeature.G_METER) && cs.turbLog.isNotEmpty()) {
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
    if (featureOn(AppFeature.TAKEOFF_TOUCHDOWN)) L("Takeoff roll peak ${cs.takeoffAccelG?.let { "%.2f g".format(it) } ?: "--"}   Touchdown ${cs.touchdownG?.let { "%.2f g".format(it) } ?: "--"}", Av.text)
    if (ch["Light"] != false && featureOn(AppFeature.LIGHT)) L("Light ${cs.lux?.roundToInt() ?: "--"} lux", Av.text)
    cs.crabDeg?.let { L("Crab (compass vs track, experimental): ${if (it >= 0) "R" else "L"}${kotlin.math.abs(it).roundToInt()}°", Av.dim, 11) }
    L("Phone sensors in a cabin are rough guides, not aircraft data.", Av.dim, 9)
}

/** ECAM-style CAB PRESS: cabin altitude and rate, differential pressure and landing elevation. */
@Composable
private fun EcamCabPress(cs: CabinSensors.State, nav: NavData) {
    val ctx = LocalContext.current
    val to = nav.directTo.to
    val ldg = androidx.compose.runtime.remember(to?.ident) { to?.let { AipStore.load(ctx, it.ident)?.data?.elevationFt } }
    Column(Modifier.fillMaxWidth().background(Color(0xFF0B0F14)).padding(6.dp)) {
        L("CAB PRESS", Av.text, 12)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            EcamGauge("ΔP PSI", cs.diffPsi, -1.0, 9.0, 8.6)
            EcamGauge("V/S FT/MIN", cs.cabinRateFpm, -2000.0, 2000.0, 1800.0, signed = true)
            EcamGauge("CAB ALT FT", cs.cabinAltFt, -1000.0, 10000.0, 8800.0)
        }
        L("LDG ELEV " + (ldg?.let { "${it.roundToInt()} FT (AUTO)" } ?: "--"), Av.green, 11)
    }
}

@Composable
private fun EcamGauge(label: String, v: Double?, min: Double, max: Double, amberAt: Double, signed: Boolean = false) {
    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Canvas(Modifier.padding(2.dp).widthIn(max = 110.dp).fillMaxWidth(0.3f).aspectRatio(1.4f)) {
            val r = size.minDimension * 0.6f
            val c = Offset(size.width / 2, size.height * 0.85f)
            fun ang(x: Double) = Math.toRadians(200.0 + 140.0 * ((x - min) / (max - min)).coerceIn(0.0, 1.0))
            drawArc(Color.White, 200f, 140f, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r), style = Stroke(3f))
            val a0 = 200f + 140f * ((amberAt - min) / (max - min)).toFloat()
            drawArc(Color(0xFFFFC21A), a0, 340f - a0, false, Offset(c.x - r, c.y - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r), style = Stroke(5f))
            if (v != null) {
                val a = ang(v)
                val col = if (kotlin.math.abs(v) >= amberAt) Color(0xFFFFC21A) else Color(0xFF45E07C)
                drawLine(col, c, Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()), strokeWidth = 5f)
            }
        }
        val txt = v?.let { if (label.startsWith("ΔP")) "%.1f".format(it) else if (signed) "%+d".format((it / 50).roundToInt() * 50) else "${(it / 50).roundToInt() * 50}" } ?: "XX"
        L(txt, if (v == null) Av.amber else Av.green, 14)
        L(label, Av.dim, 9)
    }
}

@Composable
private fun SoundPage() {
    val ctx = LocalContext.current
    val cs by CabinSensors.state.collectAsState()
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) CabinSensors.setSound(ctx, true) }
    // Privacy: the microphone only runs while this page is on screen.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { CabinSensors.setSound(ctx, false) } }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AvChip(if (cs.soundOn) "STOP MIC" else "START MIC", selected = cs.soundOn) {
            if (cs.soundOn) CabinSensors.setSound(ctx, false) else mic.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (featureOn(AppFeature.ENGINE_TONE) && cs.soundOn) {
            AvChip("SET T/O REF") { CabinSensors.setToneReference() }
            if (cs.toneRefHz != null) AvChip("CLEAR REF") { CabinSensors.setToneReference(clear = true) }
        }
    }
    L(if (cs.soundOn) "Microphone on while this page is open; nothing is recorded or stored. It stops when you leave the page." else
        "Microphone off.", Av.dim, 10)
    if (featureOn(AppFeature.SOUND)) cs.soundDb?.let { L("Cabin ≈ ${it.roundToInt()} dB (uncalibrated)", Av.text, 13) }
    if (featureOn(AppFeature.ENGINE_TONE)) {
        L("ENGINE TONE ${cs.toneHz?.let { "%.0f Hz".format(it) } ?: "--"}   N1 ${cs.n1Pct?.let { "≈ %.0f %%".format(it) } ?: "-- (needs takeoff reference)"}", Av.cyan, 13)
        cs.spectrum?.let { sp ->
            Canvas(Modifier.fillMaxWidth().aspectRatio(3f).padding(vertical = 4.dp)) {
                val w = size.width / sp.size
                sp.forEachIndexed { i, db ->
                    val h = ((db + 100f) / 80f).coerceIn(0f, 1f) * size.height
                    drawRect(Color(0xFF3FD6FF), Offset(i * w, size.height - h), androidx.compose.ui.geometry.Size(w * 0.8f, h))
                }
                cs.toneHz?.let { hz ->
                    val x = (kotlin.math.ln(hz / 50.0) / kotlin.math.ln(160.0) * size.width).toFloat()
                    drawLine(Color(0xFFFFC21A), Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
                }
            }
            L("50 Hz … 8 kHz (log). Amber line = tracked fan tone.", Av.dim, 9)
        }
        L("The fan tone scales with N1. The reference is taken automatically on the takeoff roll (taken as 92 % N1), or tap SET T/O REF at takeoff power.", Av.dim, 9)
    }
    if (featureOn(AppFeature.CHIMES)) {
        val ch = cs.events.filter { it.kind == "chime" }
        L("CHIMES heard: ${ch.size}" + (ch.lastOrNull()?.let { "  last ${fmtUtc(it.utcMs)} (${it.detail})" } ?: ""), Av.text, 11)
    }
    L("Audio is analysed in memory in quarter-second blocks and discarded. Nothing is recorded or stored.", Av.dim, 9)
}

@Composable
private fun WifiPage() {
    val w by WifiPortal.state.collectAsState()
    L(w.status, if (w.fresh()) Av.green else Av.dim, 12)
    w.ssid?.let { L("Network: $it" + (w.airlineGuess?.let { g -> "  ·  $g" } ?: ""), Av.text, 11) }
    w.data?.let { d ->
        d.flight?.let { L("Flight $it" + (d.tail?.let { t -> "  ·  $t" } ?: "") + (d.airline?.let { a -> "  ·  $a" } ?: ""), Av.cyan, 13) }
        if (d.origin != null || d.destination != null) L("${d.origin ?: "?"} → ${d.destination ?: "?"}", Av.text, 12)
        L("POS ${d.lat?.let { "%.3f".format(it) } ?: "--"}, ${d.lon?.let { "%.3f".format(it) } ?: "--"}   ALT ${d.altFt?.roundToInt() ?: "--"} ft   GS ${d.gsKt?.roundToInt() ?: "--"} kt", Av.text, 11)
        if (d.headingDeg != null || d.oatC != null) L("HDG ${d.headingDeg?.roundToInt() ?: "--"}°   OAT ${d.oatC?.roundToInt() ?: "--"}", Av.text, 11)
        if (d.minutesToGo != null || d.distToGoNm != null) L("To go: ${d.distToGoNm?.roundToInt()?.let { "$it NM" } ?: "--"}  ${d.minutesToGo?.roundToInt()?.let { "$it min" } ?: ""}", Av.text, 11)
    }
    L("Reads only the flight data an airline portal shows every passenger for free. No login, no paid access, nothing bypassed. When the phone's GPS drops, dead reckoning re-anchors on this position.", Av.dim, 9)
}

@Composable
private fun HorizonPage() {
    val ctx = LocalContext.current
    val h by CameraHorizon.state.collectAsState()
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) CameraHorizon.start(ctx) }
    DisposableEffect(Unit) { onDispose { CameraHorizon.stop() } }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AvChip(if (h.running) "STOP CAMERA" else "START CAMERA", selected = h.running) {
            if (h.running) CameraHorizon.stop()
            else if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) CameraHorizon.start(ctx)
            else perm.launch(Manifest.permission.CAMERA)
        }
    }
    h.error?.let { L(it, Av.amber, 11) }
    h.grid?.let { g ->
        Canvas(Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(CameraHorizon.GW / CameraHorizon.GH.toFloat())) {
            val cw = size.width / CameraHorizon.GW; val chh = size.height / CameraHorizon.GH
            for (y in 0 until CameraHorizon.GH) for (x in 0 until CameraHorizon.GW) {
                val v = g[y * CameraHorizon.GW + x]
                drawRect(Color(v, v, v), Offset(x * cw, y * chh), androidx.compose.ui.geometry.Size(cw + 1, chh + 1))
            }
            h.line?.let { (a, b) ->
                drawLine(Color(0xFFFFC21A), Offset(0f, (a * chh + chh / 2).toFloat()), Offset(size.width, ((a + b * CameraHorizon.GW) * chh + chh / 2).toFloat()), strokeWidth = 4f)
            }
        }
    }
    if (h.running) L("Horizon tilt ${h.tiltDeg?.let { "%+.1f°".format(it) } ?: "--"}   height ${h.offsetDeg?.let { "%+.1f°".format(it) } ?: "--"}   confidence ${(h.confidence * 100).roundToInt()} %",
        if (h.confidence > 0.5) Av.green else Av.dim, 12)
    L("Hold the phone against a side window, camera facing out, screen upright. Tilt follows pitch, height follows bank. Frames are analysed in memory and dropped; nothing is saved.", Av.dim, 9)
}

@Composable
private fun EventsPage() {
    val cs by CabinSensors.state.collectAsState()
    if (cs.events.isEmpty()) L("No events yet. Touchdown g, chimes and vibration steps appear here and in Relive.", Av.dim, 11)
    cs.events.asReversed().take(100).forEach { e -> L("${fmtUtc(e.utcMs)}  ${e.kind.replace('_', ' ').uppercase()}  ${e.detail}", Av.text, 11) }
}
