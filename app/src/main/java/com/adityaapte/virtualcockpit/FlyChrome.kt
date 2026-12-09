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

/**
 * Top of the Fly screen: annunciators on the first line, route status on the second.
 * Every tile reports where a value comes from, so the pilot never has to guess.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnnunciatorStrip(nav: NavData, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Av.panel)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Wraps to a second line on the narrow cover screen instead of cutting tiles off.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (isCompact()) 4.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // A PACK tile joins here once flight packs exist (later stage).

            if (nav.gpsValid) {
                val dim = if (nav.mslAltitudeM != null || nav.gpsAltitudeM != null) "3D" else "2D"
                AnnTile("GPS $dim·${nav.satsUsed ?: 0}", Av.green)
            } else {
                AnnTile("NO FIX", Av.red)
            }

            val altFallback = (nav.altitudeMode == AltitudeMode.GPS && nav.altitudeSource == AltitudeSource.BARO) ||
                (nav.altitudeMode == AltitudeMode.BARO && nav.altitudeSource == AltitudeSource.GPS)
            when (nav.altitudeSource) {
                AltitudeSource.BARO -> AnnTile("ALT BARO", if (altFallback) Av.amber else Av.green)
                AltitudeSource.GPS -> AnnTile("ALT GPS", if (altFallback) Av.amber else Av.cyan)
                AltitudeSource.NONE -> AnnTile("ALT ---", Av.red)
            }

            when (nav.headingSource) {
                HeadingSource.MAG -> AnnTile("HDG MAG", Av.green)
                HeadingSource.TRACK -> AnnTile("TRK GPS", Av.cyan)
                HeadingSource.NONE -> AnnTile("HDG ---", Av.red)
            }

            when (nav.attitudeSource) {
                AttitudeSource.GPS -> AnnTile("ATT GPS", Av.cyan)
                AttitudeSource.SENSORS -> AnnTile("ATT SENS", Av.green)
                AttitudeSource.NONE -> AnnTile("ATT ---", Av.red)
            }
            if (nav.recording) AnnTile("● REC", Av.red, filled = true)
            if (nav.isDemo) AnnTile("DEMO", Av.amber, filled = true)
            AnnTile("NOT FOR NAV", Av.amber)
        }

        RouteStatusLine(nav)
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
            val dtg = if (lat != null && lon != null) distanceNm(lat, lon, to.lat, to.lon) else null
            val eta = dtg?.let { formatEta(it, nav.groundSpeedKt) }
            val dtgText = dtg?.let { "${it.roundToInt()} NM" } ?: "--- NM"
            "D→ ${to.ident}   $dtgText   ETA ${eta ?: "---"}" to Av.magenta
        }
        to != null -> "TO ${to.ident} set · activate GPS NAV on the map" to Av.dim
        else -> "NO ACTIVE ROUTE · tap an airport on the map to set From / To" to Av.dim
    }
    Text(
        text,
        color = color,
        fontSize = 12.sp,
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
        AvButton("ALT ${nav.altitudeMode.name}", km) { onAltMode(nextAlt) }

        AvButton("QNH ${"%.0f".format(nav.qnhHpa)}", km, onClick = onQnh)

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
        AvButton(hdgLabel, km) { onHeadingMode(nextHdg) }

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
        AvButton(attLabel, km) { onAttitudeMode(nextAtt) }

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
