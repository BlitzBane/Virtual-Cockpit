package com.adityaapte.virtualcockpit.ui.reimagined.hud

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.SpotView
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*

/** Glass telemetry chips (SPEC §5.7): label over a tabular numeral. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TelemetryChips(nav: NavData, modifier: Modifier = Modifier, onGnss: (() -> Unit)? = null) {
    val t = G.t
    // Wraps onto a second line in a narrow pane (the GNSS chip was cut off at the edge, Fold test build 274).
    androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("GS KT", HudFormat.spd(nav.groundSpeedKt))
        Chip("ALT FT", HudFormat.alt(nav.indicatedAltitudeFt), if (nav.indicatedAltitudeFt == null) t.alert else t.ink)
        Chip("VS FPM", HudFormat.vs(nav.vsiFpm))
        Chip(if (nav.headingSource.name == "TRACK") "TRK" else "HDG", HudFormat.hdg(nav.displayHeadingMagDeg))
        Chip("GNSS", "${nav.satsUsed ?: 0}/${nav.satsInView ?: 0}", if (nav.gpsValid) t.valid else t.alert, onGnss)
    }
}

@Composable
private fun Chip(label: String, value: String, color: Color = G.t.ink, onClick: (() -> Unit)? = null) {
    Column(Modifier.glass(GlassShapes.chip, GlassElevation.E1).defaultMinSize(minHeight = 48.dp)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick).semantics { contentDescription = "$label $value, open Stats for nerds" } else Modifier).padding(horizontal = 12.dp, vertical = 5.dp)) {
        Text(label, style = GlassType.capsule, color = G.t.inkDim)
        Text(value, style = GlassType.numeral, color = color)
    }
}

/** SPOT camera switcher (SPEC §5.8): one glass segmented control. */
@Composable
fun CameraSwitcher(cam: SpotView.Cam, onCam: (SpotView.Cam) -> Unit, modifier: Modifier = Modifier) {
    val t = G.t
    val pick by androidx.compose.runtime.rememberUpdatedState(onCam)
    Row(modifier.glass(GlassShapes.pill, GlassElevation.E2).padding(4.dp)) {
        SpotView.Cam.entries.forEach { c ->
            val on = c == cam
            Box(
                Modifier.heightIn(min = 44.dp).widthIn(min = 64.dp)
                    .then(if (on) Modifier.glass(GlassShapes.pill, GlassElevation.E0, tokens = t.copy(glass = t.guidanceGlow, glassStrong = t.guidanceGlow)) else Modifier)
                    // Switch on touch-down: a tap that rolled a little during a janky frame was dropped as a drag
                    // (TOWER/WING "sometimes don't switch", Fold test build 285). clickable stays for accessibility.
                    .pointerInput(c) { awaitEachGesture { awaitFirstDown(); pick(c) } }
                    .clickable { pick(c) }.semantics { selected = on; contentDescription = "${c.label} camera" }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) { Text(c.label, style = GlassType.capsule, color = if (on) t.ink else t.inkDim) }
        }
    }
}
