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
import androidx.compose.foundation.shape.RoundedCornerShape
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
            Text("● ${cab.drSource ?: "DR"} %d:%02d ±%.0f NM".format(dr / 60, dr % 60, cab.drUncNm ?: 0.0), color = Av.amber, style = AvType.telemetrySmall)
        else Text(if (nav.gpsValid) "● GPS" else "● NO GPS", color = if (nav.gpsValid) Av.green else Av.red, style = AvType.telemetrySmall)
        if (cab.interference != null) Text("⚠ GNSS", color = Av.amber, style = AvType.telemetrySmall)
        if (nav.recording) Text("● REC", color = Av.red, style = AvType.telemetrySmall, fontWeight = FontWeight.Bold)
        if (nav.isDemo) Text("DEMO", color = Av.amber, style = AvType.telemetrySmall)
        nav.live?.let { l -> Text("ADS-B ${l.callsign ?: l.hex.uppercase()}", color = if (l.stale) Av.amber else Av.green, style = AvType.telemetrySmall) }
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
        style = AvType.telemetrySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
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
            .height(AvTouch),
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
                    style = AvType.label,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    softWrap = false
                )
                if (on) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .width(36.dp)
                            .height(3.dp)
                            .background(Av.cyan, RoundedCornerShape(topStart = AvRadius.xs, topEnd = AvRadius.xs))
                    )
                }
            }
        }
    }
}
