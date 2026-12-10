package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.AttitudeMode
import com.adityaapte.virtualcockpit.flightdata.AttitudeSource
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.formatEta
import kotlin.math.roundToInt

/** Slim line for tabs without the PFD: GPS dot, REC, and the active route (if any). */
@Composable
fun StatusLine(nav: NavData, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(Av.panel).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val cab by CabinSensors.state.collectAsState()
        val dr = cab.drSinceS
        if (!nav.gpsValid && dr != null)
            Text("● ${cab.drSource ?: "DR"} %d:%02d ±%.0f NM".format(dr / 60, dr % 60, cab.drUncNm ?: 0.0), color = Av.amber, fontSize = 11.sp, fontFamily = Av.mono)
        else Text(if (nav.gpsValid) "● GPS" else "● NO GPS", color = if (nav.gpsValid) Av.green else Av.red, fontSize = 11.sp, fontFamily = Av.mono)
        if (cab.interference != null) Text("⚠ GNSS", color = Av.amber, fontSize = 11.sp, fontFamily = Av.mono)
        if (nav.recording) Text("● REC", color = Av.red, fontSize = 11.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)
        if (nav.isDemo) Text("DEMO", color = Av.amber, fontSize = 11.sp, fontFamily = Av.mono)
        nav.live?.let { l -> Text("ADS-B ${l.callsign ?: l.hex.uppercase()}", color = if (l.stale) Av.amber else Av.green, fontSize = 11.sp, fontFamily = Av.mono) }
        Box(Modifier.weight(1f)) { RouteStatusLine(nav) }
    }
}

@Composable
private fun RouteStatusLine(nav: NavData) {
    val dt = nav.directTo
    val to = dt.to
    val lat = nav.lat
    val lon = nav.lon
    val (text, color) = when {
        to != null && dt.isActive && nav.navSource == NavSource.GPS -> {
            val dtg = if (lat != null && lon != null) dt.remainingNm(lat, lon) else null
            val eta = dtg?.let { formatEta(it, nav.groundSpeedKt) }
            val dtgText = dtg?.let { "${it.roundToInt()} NM" } ?: "--- NM"
            val next = dt.legTo
            val nextText = if (dt.hasAirways && next != null && next.ident != to.ident && lat != null && lon != null)
                "→ ${next.ident} ${distanceNm(lat, lon, next.lat, next.lon).roundToInt()}  " else ""
            "$nextText${to.ident} $dtgText  ETE ${eta ?: "---"}" to Av.magenta
        }
        to != null -> "TO ${to.ident} · not active" to Av.dim
        else -> return // nothing to say: keep the line for real route data only
    }
    Text(
        text,
        color = color,
        fontSize = 11.sp,
        fontFamily = Av.mono,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** Softkeys along the bottom of the Fly screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlySoftkeys(
    nav: NavData,
    onAltMode: (AltitudeMode) -> Unit,
    onQnh: () -> Unit,
    onHeadingMode: (HeadingMode) -> Unit,
    onAttitudeMode: (AttitudeMode) -> Unit,
    onRecord: () -> Unit,
    onLock: () -> Unit,
    onLevel: () -> Unit,
    modifier: Modifier = Modifier
) {
    // All seven keys always visible: one row when wide, two rows (4 + 3) on the cover screen.
    BoxWithConstraints(modifier.fillMaxWidth().background(Av.panel)) {
    val perRow = if (maxWidth < 600.dp) 4 else 7
    FlowRow(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = if (maxWidth < 600.dp) 3.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(if (maxWidth < 600.dp) 4.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (maxWidth < 600.dp) 4.dp else 6.dp),
        maxItemsInEachRow = perRow
    ) {
        val km = Modifier.weight(1f)
        val nextAlt = when (nav.altitudeMode) {
            AltitudeMode.AUTO -> AltitudeMode.BARO
            AltitudeMode.BARO -> AltitudeMode.GPS
            AltitudeMode.GPS -> AltitudeMode.AUTO
        }
        // A source switched off on Stats for nerds › CONTROLS greys out its key (the fallback is fixed).
        val baroOn = featureOn(AppFeature.BARO_ALT)
        val compassOn = featureOn(AppFeature.COMPASS)
        val gpsAttOn = featureOn(AppFeature.GPS_ATTITUDE)
        val sensAttOn = featureOn(AppFeature.SENSOR_ATTITUDE)
        AvButton(if (baroOn) "ALT ${nav.altitudeMode.name}" else "ALT GPS", km, enabled = baroOn) { onAltMode(nextAlt) }

        AvButton("QNH ${"%.0f".format(nav.qnhHpa)}", km, enabled = baroOn, onClick = onQnh)

        val nextHdg = when (nav.headingMode) {
            HeadingMode.AUTO -> HeadingMode.MAG
            HeadingMode.MAG -> HeadingMode.TRACK
            HeadingMode.TRACK -> HeadingMode.AUTO
        }
        val hdgLabel = when (nav.headingMode) {
            HeadingMode.AUTO -> "HDG AUTO"
            HeadingMode.MAG -> "HDG MAG"
            HeadingMode.TRACK -> "HDG TRK"
        }
        AvButton(if (compassOn) hdgLabel else "HDG TRK", km, enabled = compassOn) { onHeadingMode(nextHdg) }

        val nextAtt = when (nav.attitudeMode) {
            AttitudeMode.AUTO -> AttitudeMode.GPS
            AttitudeMode.GPS -> AttitudeMode.SENSORS
            AttitudeMode.SENSORS -> AttitudeMode.AUTO
        }
        val attLabel = when (nav.attitudeMode) {
            AttitudeMode.AUTO -> "ATT AUTO"
            AttitudeMode.GPS -> "ATT GPS"
            AttitudeMode.SENSORS -> "ATT SENS"
        }
        AvButton(when {
            gpsAttOn && sensAttOn -> attLabel
            gpsAttOn -> "ATT GPS"
            sensAttOn -> "ATT SENS"
            else -> "ATT OFF"
        }, km, enabled = gpsAttOn && sensAttOn) { onAttitudeMode(nextAtt) }

        AvButton("LEVEL", km, color = Av.green, onClick = onLevel)
        AvButton(if (nav.recording) "● REC" else "REC", km, selected = nav.recording, color = Av.red, onClick = onRecord)
        AvButton("LOCK", km, color = Av.amber, onClick = onLock)
    }
    }
}

/** Row of pane tabs (PFD / MAP / GNSS on the cover screen, MAP / GNSS on the MFD). */
@Composable
fun <T> PaneTabs(
    tabs: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Av.panel)
            .height(if (isCompact()) 34.dp else 40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEach { (key, label) ->
            val on = key == selected
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelect(key) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (on) Av.cyan else Av.dim,
                    fontSize = 13.sp,
                    fontFamily = Av.mono,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false
                )
                if (on) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .width(36.dp)
                            .height(2.dp)
                            .background(Av.cyan)
                    )
                }
            }
        }
    }
}
