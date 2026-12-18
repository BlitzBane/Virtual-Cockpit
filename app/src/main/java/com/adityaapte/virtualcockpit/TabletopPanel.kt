package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.AttitudeMode
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.formatEta
import kotlin.math.roundToInt

/**
 * Bottom (flat) half in tabletop posture: large readouts and large controls you can hit
 * without looking, instead of a small map.
 */
@Composable
fun TabletopControls(
    nav: NavData,
    flight: FlightDataSource,
    onOpenQnh: () -> Unit,
    onLock: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(
        modifier
            .fillMaxSize()
            .background(Av.bg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Readouts (a little taller than the key rows: three lines of text)
        Row(Modifier.fillMaxWidth().weight(1.25f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Readout("GS", nav.groundSpeedKt?.let { "${it.roundToInt()}" }, "KT", Modifier.weight(1f))
            val altUnit = when (nav.altitudeSource) {
                AltitudeSource.BARO -> "FT BARO"
                AltitudeSource.GPS -> "FT GPS"
                AltitudeSource.NONE -> "FT"
            }
            Readout("ALT", nav.indicatedAltitudeFt?.let { "${it.roundToInt()}" }, altUnit, Modifier.weight(1f))
            Readout("VS", nav.vsiFpm?.let { "${it.roundToInt()}" }, "FPM", Modifier.weight(1f))
            val hdgTitle = if (nav.headingSource == HeadingSource.TRACK) "TRK" else "HDG"
            Readout(hdgTitle, nav.displayHeadingMagDeg?.let { it.roundToInt().toString().padStart(3, '0') + "°" }, "MAG", Modifier.weight(1f))
            val to = nav.directTo.to
            val lat = nav.lat
            val lon = nav.lon
            if (to != null && nav.directTo.isActive && nav.navSource == NavSource.GPS && lat != null && lon != null) {
                val dtg = nav.directTo.remainingNm(lat, lon) ?: distanceNm(lat, lon, to.lat, to.lon)
                Readout("D→ ${to.ident}", "${dtg.roundToInt()}", "NM · ETE ${formatEta(dtg, nav.groundSpeedKt)}", Modifier.weight(1.3f), Av.magenta)
            }
        }

        // Controls
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HoldButton("QNH −", Modifier.weight(1f).fillMaxHeight()) { flight.adjustQnh(-1.0) }
            BigKey("QNH\n${"%.0f".format(nav.qnhHpa)}", Modifier.weight(1f), Av.cyan, onOpenQnh)
            HoldButton("QNH +", Modifier.weight(1f).fillMaxHeight()) { flight.adjustQnh(+1.0) }
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val nextAlt = when (nav.altitudeMode) {
                AltitudeMode.AUTO -> AltitudeMode.BARO
                AltitudeMode.BARO -> AltitudeMode.GPS
                AltitudeMode.GPS -> AltitudeMode.AUTO
            }
            BigKey("ALT SRC\n${nav.altitudeMode.name}", Modifier.weight(1f), Av.cyan) { flight.setAltitudeMode(nextAlt) }
            val nextHdg = when (nav.headingMode) {
                HeadingMode.AUTO -> HeadingMode.MAG
                HeadingMode.MAG -> HeadingMode.TRACK
                HeadingMode.TRACK -> HeadingMode.AUTO
            }
            val hdgMode = when (nav.headingMode) {
                HeadingMode.AUTO -> "AUTO"
                HeadingMode.MAG -> "COMPASS"
                HeadingMode.TRACK -> "GPS TRK"
            }
            BigKey("HDG REF\n$hdgMode", Modifier.weight(1f), Av.cyan) { flight.setHeadingMode(nextHdg) }
            val nextAtt = when (nav.attitudeMode) {
                AttitudeMode.AUTO -> AttitudeMode.GPS
                AttitudeMode.GPS -> AttitudeMode.SENSORS
                AttitudeMode.SENSORS -> AttitudeMode.AUTO
            }
            BigKey("ATT\n${nav.attitudeMode.name}", Modifier.weight(1f), Av.cyan) { flight.setAttitudeMode(nextAtt) }
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigKey("LEVEL", Modifier.weight(1f), Av.green) { flight.levelNow() }
            BigKey(if (nav.recording) "● REC\nSTOP" else "REC", Modifier.weight(1f), Av.red) {
                RecStop.press(ctx, flight)
            }
            BigKey("LOCK", Modifier.weight(1f), Av.amber, onLock)
        }
    }
}

@Composable
private fun Readout(title: String, value: String?, unit: String, modifier: Modifier, color: Color = Av.green) {
    // Sized to the tile: in a quad or tabletop pane the fixed display size wrapped "248°" (the ° showed as a stray
    // glyph under the 2) and pushed the unit line out of the tile (Fold test, build 274).
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .fillMaxHeight()
            .background(Av.panel, RoundedCornerShape(8.dp))
            .border(1.dp, Av.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        val v = value ?: "---"
        // Sizes in sp grow with the system font scale: divide it out so three lines always fit the tile height
        // (the unit line was still cut in the shorter tabletop tiles, Fold test build 275).
        val fs = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val byWidth = maxWidth.value / (v.length.coerceAtLeast(2) * 0.62f) / fs
        val byHeight = maxHeight.value * 0.34f / fs
        val big = minOf(AvType.displayS.value, byWidth, byHeight).coerceAtLeast(9f)
        val small = minOf(AvType.base.value, maxHeight.value * 0.16f / fs).coerceAtLeast(7f)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, color = Av.dim, fontSize = small.sp, lineHeight = (small * 1.15f).sp, fontFamily = Av.mono, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(v, color = if (value == null) Av.red else color,
                fontSize = big.sp, lineHeight = (big * 1.1f).sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            Text(unit, color = Av.dim, fontSize = (small * 0.9f).sp, lineHeight = (small * 1.05f).sp, fontFamily = Av.mono, maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BigKey(label: String, modifier: Modifier, color: Color, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxHeight()
            .background(Av.raised, RoundedCornerShape(10.dp))
            .border(1.dp, Av.line, RoundedCornerShape(10.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = color, fontSize = AvType.heading2, fontFamily = Av.mono, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
