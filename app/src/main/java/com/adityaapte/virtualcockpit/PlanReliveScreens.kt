package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.navmath.distanceNm
import com.adityaapte.virtualcockpit.navmath.initialBearingDeg
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import kotlin.math.roundToInt

/**
 * Plan: done on the ground, with internet. For now it shows the Direct-To set on the map.
 * Flight packs (route, charts, approach plates) arrive here in a later stage.
 */
@Composable
fun PlanScreen(
    nav: NavData,
    onOpenMap: () -> Unit,
    onActivate: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dt = nav.directTo
    ScreenColumn(modifier) {
        Title("PLAN")
        Card {
            Label("DIRECT-TO")
            WpRow("FROM", dt.from)
            WpRow("TO", dt.to)
            val f = dt.from
            val t = dt.to
            if (f != null && t != null) {
                val dist = distanceNm(f.lat, f.lon, t.lat, t.lon)
                val crs = trueToMagnetic(initialBearingDeg(f.lat, f.lon, t.lat, t.lon), nav.declinationDeg ?: 0.0)
                Text(
                    "${dist.roundToInt()} NM  ·  course ${crs.roundToInt().toString().padStart(3, '0')}°M",
                    color = Av.magenta, fontSize = 14.sp, fontFamily = Av.mono
                )
            }
            val active = dt.isActive && nav.navSource == NavSource.GPS
            Text(
                if (active) "GPS NAV active" else "Not active",
                color = if (active) Av.green else Av.dim, fontSize = 12.sp, fontFamily = Av.mono
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AvButton("PICK ON MAP", onClick = onOpenMap)
                AvButton("ACTIVATE", color = Av.magenta, enabled = dt.to != null && nav.lat != null, onClick = onActivate)
                AvButton("CLEAR", color = Av.red, enabled = dt.from != null || dt.to != null, onClick = onClear)
            }
        }
        Card {
            Label("FLIGHT PACK  ·  COMING IN A LATER UPDATE")
            Text(
                "Set From and To while you still have internet, and the app will download what the flight needs: " +
                    "route, airport diagrams, approach plates and en-route maps. In the air it then works from " +
                    "GPS and the phone's sensors only.",
                color = Av.dim, fontSize = 13.sp, lineHeight = 18.sp
            )
        }
    }
}

/** Relive: replay of recorded flights. Placeholder until recording lands. */
@Composable
fun ReliveScreen(modifier: Modifier = Modifier) {
    ScreenColumn(modifier) {
        Title("RELIVE")
        Card {
            Label("COMING IN A LATER UPDATE")
            Text(
                "Every flight will be recorded on the phone (track, altitude, speed, attitude) so you can replay " +
                    "it on the map and instruments, and export it as GPX or KML.",
                color = Av.dim, fontSize = 13.sp, lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun ScreenColumn(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .background(Av.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
        }
    }
}

@Composable
private fun Title(t: String) =
    Text(t, color = Av.text, fontSize = 20.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)

@Composable
private fun Label(t: String) =
    Text(t, color = Av.green, fontSize = 12.sp, fontFamily = Av.mono, fontWeight = FontWeight.Bold)

@Composable
private fun Card(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Av.panel, RoundedCornerShape(8.dp))
            .border(1.dp, Av.line, RoundedCornerShape(8.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun WpRow(label: String, wp: Waypoint?) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = Av.dim, fontSize = 13.sp, fontFamily = Av.mono, modifier = Modifier.widthIn(min = 56.dp))
        Text(
            wp?.let { "${it.ident}  ${it.name}" } ?: "—",
            color = if (wp != null) Av.cyan else Av.dim, fontSize = 13.sp, fontFamily = Av.mono, maxLines = 1
        )
    }
}
