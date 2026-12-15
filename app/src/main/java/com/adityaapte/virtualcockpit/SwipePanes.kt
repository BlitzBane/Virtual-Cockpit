package com.adityaapte.virtualcockpit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.flightdata.AttitudeMode
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.flightdata.NavData
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Pane switcher (Aditya, 15 Dec: swiping clashed with moving maps and slid panes over the PFD when
 * unfolded). No swipe gestures at all: every finger gesture belongs to the pane (maps pan with one
 * finger again). A small ☰ pill at the bottom shows the current pane; tapping it opens a menu of all
 * panes (the usual "menu button + list" pattern), and the new pane cross-fades in place, clipped to
 * its own half on the Fold. Only the selected pane is composed (the map is heavy).
 *
 * [mapLike] and [blockOneFingerPan] are kept for callers but no longer change gestures.
 */
@Composable
fun <T> SwipePanes(
    panes: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") mapLike: (T) -> Boolean = { false },
    @Suppress("UNUSED_PARAMETER") blockOneFingerPan: (T) -> Boolean = { false },
    content: @Composable (T) -> Unit,
) {
    val idx = panes.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    var menuOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
    val menu = remember { Animatable(0f) }
    LaunchedEffect(menuOpen) { menu.animateTo(if (menuOpen) 1f else 0f, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        androidx.compose.animation.Crossfade(targetState = panes.getOrNull(idx)?.first ?: selected, animationSpec = tween(160), label = "pane") { k ->
            Box(Modifier.fillMaxSize()) { content(k) }
        }

        // Scrim: a tap outside the menu closes it.
        if (menu.value > 0.01f) {
            Box(
                Modifier.fillMaxSize().alpha(menu.value).background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { menuOpen = false }
            )
            // Menu card: one large row per pane, above the pill; scrolls if the half is short.
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 12.dp, end = 12.dp, bottom = 38.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight - 56.dp)
                    .graphicsLayer { alpha = menu.value; translationY = (1f - menu.value) * 40.dp.toPx() }
                    .clip(RoundedCornerShape(16.dp))
                    .background(AvViz.glass90)
                    .border(1.dp, AvViz.hairline15, RoundedCornerShape(16.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                panes.forEachIndexed { i, (key, label) ->
                    val on = i == idx
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (on) Av.cyan.copy(alpha = 0.18f) else Color.Transparent)
                            .semantics { contentDescription = "Show $label" }
                            .clickable { menuOpen = false; onSelect(key) }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(label, color = if (on) Av.cyan else Av.text, fontSize = AvType.xl, fontFamily = Av.mono,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, letterSpacing = 1.sp, maxLines = 1)
                    }
                }
            }
        }

        // The ☰ pill: current pane name, always visible, small enough to sit in the footer gap.
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 3.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (menuOpen) Av.cyan.copy(alpha = 0.25f) else AvViz.glass70)
                .border(1.dp, AvViz.hairline15, RoundedCornerShape(14.dp))
                .semantics { contentDescription = "Panes menu" }
                .clickable { menuOpen = !menuOpen }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                repeat(3) { Box(Modifier.width(12.dp).height(1.6.dp).background(Av.text)) }
            }
            Text(panes.getOrNull(idx)?.second.orEmpty(), color = Av.text, fontSize = AvType.md, fontFamily = Av.mono,
                fontWeight = FontWeight.Medium, letterSpacing = 1.sp, maxLines = 1)
            Text(if (menuOpen) "▾" else "▴", color = Av.dim, fontSize = AvType.md)
        }
    }
}

/** Round ≡ button that opens the PFD controls sheet; sits in the PFD's bottom-right corner. */
@Composable
fun PfdControlsHandle(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(AvViz.glass70)
            .border(1.dp, AvViz.hairline15, CircleShape)
            .semantics { contentDescription = "PFD controls" }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(3) { Box(Modifier.width(18.dp).height(2.dp).background(Av.text)) }
        }
    }
}

/**
 * PFD controls (ALT/QNH/HDG/ATT/LEVEL/REC/LOCK/DEMO) in a frosted bottom sheet over the PFD, replacing
 * the softkey rows that crammed the landscape screen. Drawn inside the PFD's own box, so on the Fold
 * and in landscape it covers only the PFD half. Scrim tap or ✕ closes it.
 */
@Composable
fun PfdControlsSheet(
    visible: Boolean,
    nav: NavData,
    flight: FlightDataSource,
    onDismiss: () -> Unit,
    onLock: () -> Unit,
    onNerds: (() -> Unit)?,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cabS by CabinSensors.state.collectAsState()
    val demoScope = rememberCoroutineScope()
    val shown = remember { Animatable(0f) }
    LaunchedEffect(visible) { shown.animateTo(if (visible) 1f else 0f, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) }
    if (!visible && shown.value < 0.01f) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().alpha(shown.value.coerceIn(0f, 1f)).background(AvViz.scrim38)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
        )
        val wide = maxWidth > 520.dp
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(8.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .heightIn(max = maxHeight - 16.dp)
                .graphicsLayer { translationY = (1f - shown.value) * size.height * 1.1f }
                .background(AvViz.glassSheet, RoundedCornerShape(20.dp))
                .border(1.dp, AvViz.hairline10, RoundedCornerShape(20.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PFD CONTROLS", color = Av.text, fontSize = AvType.xl, fontFamily = Av.mono, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(Modifier.size(40.dp).clip(CircleShape).semantics { contentDescription = "Close controls" }.clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Text("✕", color = Av.text, fontSize = AvType.xxl)
                }
            }
            val baroOn = featureOn(AppFeature.BARO_ALT)
            val compassOn = featureOn(AppFeature.COMPASS)
            val gpsAttOn = featureOn(AppFeature.GPS_ATTITUDE)
            val sensAttOn = featureOn(AppFeature.SENSOR_ATTITUDE)
            // QNH: one row with − / + / STD (long knob stays in the QNH sheet from the PFD's QNH box).
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AvViz.hairline5).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("QNH", color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono)
                    Text(if (baroOn) "%.0f hPa".format(nav.qnhHpa) else "no barometer", color = if (baroOn) Av.cyan else Av.dim, fontSize = AvType.heading3, fontFamily = Av.mono)
                }
                if (baroOn) {
                    SheetKey("−") { flight.setQnh(nav.qnhHpa - 1) }
                    SheetKey("+") { flight.setQnh(nav.qnhHpa + 1) }
                    SheetKey("STD") { flight.setQnh(1013.25) }
                }
            }
            val tiles = buildList<Triple<String, Pair<String, Color>, (() -> Unit)?>> {
                add(Triple("ALTITUDE", (if (baroOn) nav.altitudeMode.name else "GPS") to Av.text,
                    if (baroOn) ({ flight.setAltitudeMode(when (nav.altitudeMode) { AltitudeMode.AUTO -> AltitudeMode.BARO; AltitudeMode.BARO -> AltitudeMode.GPS; AltitudeMode.GPS -> AltitudeMode.AUTO }) }) else null))
                add(Triple("HEADING", (if (compassOn) when (nav.headingMode) { HeadingMode.AUTO -> "AUTO"; HeadingMode.MAG -> "MAG"; HeadingMode.TRACK -> "TRK" } else "TRK") to Av.text,
                    if (compassOn) ({ flight.setHeadingMode(when (nav.headingMode) { HeadingMode.AUTO -> HeadingMode.MAG; HeadingMode.MAG -> HeadingMode.TRACK; HeadingMode.TRACK -> HeadingMode.AUTO }) }) else null))
                add(Triple("ATTITUDE", when {
                    gpsAttOn && sensAttOn -> when (nav.attitudeMode) { AttitudeMode.AUTO -> "AUTO"; AttitudeMode.GPS -> "GPS"; AttitudeMode.SENSORS -> "SENSORS" }
                    gpsAttOn -> "GPS"; sensAttOn -> "SENSORS"; else -> "OFF"
                } to Av.text, if (gpsAttOn && sensAttOn) ({ flight.setAttitudeMode(when (nav.attitudeMode) { AttitudeMode.AUTO -> AttitudeMode.GPS; AttitudeMode.GPS -> AttitudeMode.SENSORS; AttitudeMode.SENSORS -> AttitudeMode.AUTO }) }) else null))
                add(Triple("LEVEL", "SET ZERO" to Av.green, { flight.levelNow(); onDismiss() }))
                add(Triple("RECORDER", (if (nav.recording) "● REC" else "OFF") to (if (nav.recording) Av.red else Av.dim),
                    { RecStop.press(ctx, flight) }))
                add(Triple("SCREEN", "LOCK" to Av.amber, { onDismiss(); onLock() }))
                if (cabS.soundOn) add(Triple("MICROPHONE", "● ON · STOP" to Av.red, { CabinSensors.setSound(ctx, false) }))
                add(Triple("DEMO", (if (nav.isDemo) "ON" else "OFF") to (if (nav.isDemo) Av.green else Av.dim),
                    { if (nav.isDemo) flight.stopDemo() else flight.startDemo() }))
                // Taxi + take-off at the departure airport, to check the ground views without a real fix.
                if (!nav.isDemo) add(Triple("GROUND DEMO", "START" to Av.dim, {
                    demoScope.launch {
                        val msg = GroundDemo.start(ctx, flight, nav) ?: "No airport found: pick a flight on PLAN"
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    Unit
                }))
                // 3 deg straight-in from 6 NM to the same runway: PAPI, approach and landing views.
                if (!nav.isDemo) add(Triple("APPROACH DEMO", "START" to Av.dim, {
                    demoScope.launch {
                        val msg = GroundDemo.start(ctx, flight, nav, approach = true) ?: "No airport found: pick a flight on PLAN"
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    Unit
                }))
                if (onNerds != null) add(Triple("STATS FOR NERDS", "OPEN ›" to Av.cyan, { onDismiss(); onNerds() }))
            }
            val cols = if (wide) 4 else 2
            tiles.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (k, v, on) -> SheetTile(k, v.first, v.second, on, Modifier.weight(1f)) }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun SheetKey(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(width = if (label.length > 1) 52.dp else 44.dp, height = 44.dp).clip(RoundedCornerShape(22.dp))
            .background(AvViz.hairline8).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(label, color = Av.text, fontSize = if (label.length > 1) AvType.lg else AvType.titleSize, fontFamily = Av.mono) }
}

@Composable
private fun SheetTile(key: String, value: String, color: Color, onClick: (() -> Unit)?, modifier: Modifier) {
    Column(
        modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AvViz.hairline5)
            .border(1.dp, AvViz.hairline8, RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier.alpha(0.45f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(key, color = Av.dim, fontSize = AvType.md, fontFamily = Av.mono, maxLines = 1)
        Text(value, color = color, fontSize = AvType.xl2, fontFamily = Av.mono, maxLines = 1)
    }
}

/** Fades the left/right edge of a horizontally scrolling row while more content hides there. */
fun Modifier.fadingEdgesX(state: ScrollState, width: androidx.compose.ui.unit.Dp = 24.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = width.toPx()
            if (state.value > 0) drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Av.bg), startX = 0f, endX = w),
                size = size.copy(width = w), blendMode = BlendMode.DstIn)
            if (state.value < state.maxValue) drawRect(
                Brush.horizontalGradient(listOf(Av.bg, Color.Transparent), startX = size.width - w, endX = size.width),
                topLeft = Offset(size.width - w, 0f), size = size.copy(width = w), blendMode = BlendMode.DstIn)
        }
