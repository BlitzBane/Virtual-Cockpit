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
 * Swipeable panes without a tab row (Aditya, 10 Dec): drag sideways or tap a dot to change pane;
 * the pane name fades in over the content and out again. Only the selected pane is composed
 * (the map is heavy), so the swipe moves the current pane and springs the next one in.
 *
 * On [mapLike] panes (map, charts, taxi) ONE finger swipes panes from anywhere and TWO fingers
 * move / zoom / rotate the map (Aditya, 10 Dec): single-finger drags are taken before the map sees
 * them (it gets a cancel), a second finger landing before that leaves the whole gesture to the map,
 * and taps are never touched. On other panes the child goes first (chip rows and lists still scroll).
 */
@Composable
fun <T> SwipePanes(
    panes: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    mapLike: (T) -> Boolean = { false },
    /** Map-like panes where a one-finger VERTICAL drag is blocked too (the map). Elsewhere it goes to the
     *  child, so lists and generated ILS pictures in CHARTS still scroll. */
    blockOneFingerPan: (T) -> Boolean = { false },
    content: @Composable (T) -> Unit,
) {
    val idx = panes.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val offset = remember { Animatable(0f) }
    // Neighbouring panes are composed while a swipe is in progress, so the next page follows the
    // finger instead of a black gap (Aditya, 10 Dec). Keyed by pane, so the page that lands keeps
    // its state (the map is not rebuilt).
    var neighbours by remember { androidx.compose.runtime.mutableStateOf(false) }
    val nameAlpha = remember { Animatable(0f) }
    val hintAlpha = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hintPrefs = remember { ctx.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    val slop = LocalViewConfiguration.current.touchSlop
    val idxNow by rememberUpdatedState(idx)
    val panesNow by rememberUpdatedState(panes)
    val onSelectNow by rememberUpdatedState(onSelect)
    val mapLikeNow by rememberUpdatedState(mapLike)
    val blockNow by rememberUpdatedState(blockOneFingerPan)
    var lastHintMs by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    fun showHint() {
        val now = System.currentTimeMillis()
        if (now - lastHintMs < 30_000) return
        lastHintMs = now
        scope.launch {
            hintAlpha.animateTo(1f, tween(180)); delay(1800); hintAlpha.animateTo(0f, tween(500))
        }
    }
    // Page dots: shown on a pane change or any touch, faded out after a few seconds (Aditya, 10 Dec).
    val dotsAlpha = remember { Animatable(1f) }
    var pokes by remember { mutableIntStateOf(0) }
    LaunchedEffect(idx, pokes) {
        dotsAlpha.animateTo(1f, tween(150))
        delay(2500)
        dotsAlpha.animateTo(0f, tween(600))
    }
    // Name overlay only when the pane changes (not on first show).
    var shownIdx by remember { mutableIntStateOf(-1) }
    LaunchedEffect(idx) {
        if (shownIdx != -1 && shownIdx != idx) {
            nameAlpha.snapTo(0f)
            nameAlpha.animateTo(1f, tween(140))
            delay(1100)
            nameAlpha.animateTo(0f, tween(500))
        }
        shownIdx = idx
        // First time a map-like pane is shown: say once how to move the map.
        val key = panes.getOrNull(idx)?.first
        if (key != null && mapLike(key) && !hintPrefs.getBoolean("hint_two_finger", false)) {
            hintPrefs.edit().putBoolean("hint_two_finger", true).apply()
            delay(900); showHint()
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val widthNow by rememberUpdatedState(widthPx)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pokes++
                        val key = panesNow.getOrNull(idxNow)?.first
                        val onMap = key != null && mapLikeNow(key)
                        // Map-like panes: claimed before the map sees the drag; elsewhere the child goes first.
                        val pass = if (onMap) PointerEventPass.Initial else PointerEventPass.Main
                        var dx = 0f; var dy = 0f
                        var claimed = false      // map-like: one-finger drag taken from the map
                        var dragging = false     // horizontal pane swipe in progress
                        val id = down.id
                        while (true) {
                            val ev = awaitPointerEvent(pass)
                            val ch = ev.changes.firstOrNull { it.id == id } ?: break
                            if (!ch.pressed) break
                            // The DOWN itself arrives again on the Main pass, already consumed by a tap
                            // detector (PFD, list rows): that is not a child scroll, so skip it.
                            if (!ch.previousPressed) continue
                            if (!claimed && !dragging && ev.changes.count { it.pressed } > 1) return@awaitEachGesture   // 2 fingers: the map's
                            val d = ch.positionChange()
                            if (!claimed && !dragging) {
                                if (!onMap && ch.isConsumed) return@awaitEachGesture   // a child scrolled
                                dx += d.x; dy += d.y
                                if (onMap) {
                                    if (abs(dx) > slop || abs(dy) > slop) {
                                        if (abs(dx) > abs(dy) * 1.2f) { claimed = true; dragging = true }
                                        else if (key != null && blockNow(key)) { claimed = true; showHint() }
                                        else return@awaitEachGesture          // vertical: the child scrolls
                                    }
                                } else {
                                    if (abs(dy) > slop && abs(dy) > abs(dx)) return@awaitEachGesture   // vertical scroll
                                    if (abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.6f) dragging = true
                                }
                                if (claimed) ev.changes.forEach { it.consume() }
                            } else {
                                ev.changes.forEach { it.consume() }
                                if (dragging) {
                                    neighbours = true
                                    dx += d.x
                                    val atEnd = (idxNow == 0 && dx > 0) || (idxNow == panesNow.lastIndex && dx < 0)
                                    scope.launch { offset.snapTo(if (atEnd) dx * 0.25f else dx) }
                                }
                            }
                        }
                        if (!dragging) return@awaitEachGesture
                        val w = widthNow
                        val target = when {
                            dx < -w * 0.16f && idxNow < panesNow.lastIndex -> idxNow + 1
                            dx > w * 0.16f && idxNow > 0 -> idxNow - 1
                            else -> idxNow
                        }
                        scope.launch {
                            if (target == idxNow) {
                                offset.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
                            } else {
                                val dir = if (target > idxNow) -1f else 1f
                                offset.animateTo(dir * w, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow))
                                // Same frame: the new pane becomes "selected" at offset 0, exactly where it already is.
                                onSelectNow(panesNow[target].first)
                                offset.snapTo(0f)
                            }
                            neighbours = false
                        }
                    }
                }
        ) {
            val shown = if (neighbours) (idx - 1..idx + 1).filter { it in panes.indices } else listOf(idx)
            shown.forEach { i ->
                val k = panes[i].first
                androidx.compose.runtime.key(k) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = offset.value + (i - idx) * widthPx }
                    ) { content(k) }
                }
            }
        }

        // "2 fingers to move map": once on the first map-like pane, and when a one-finger drag there is blocked.
        if (hintAlpha.value > 0.01f) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .padding(top = maxHeight * 0.2f)
                    .alpha(hintAlpha.value)
                    .background(AvViz.glass70, RoundedCornerShape(14.dp))
                    .border(1.dp, AvViz.hairline12, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("2 fingers to move map · 1 finger to change page", color = AvViz.textGlass93, fontSize = AvType.lg, fontFamily = AvInstr.mono)
            }
        }

        // Pane name: small glass pill at the bottom, above the dots; fades in and out.
        if (nameAlpha.value > 0.01f) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp)
                    .alpha(nameAlpha.value)
                    .graphicsLayer { val s = 0.94f + 0.06f * nameAlpha.value; scaleX = s; scaleY = s }
                    .background(AvViz.glass60, RoundedCornerShape(12.dp))
                    .border(1.dp, AvViz.hairline12, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    panes.getOrNull(idx)?.second.orEmpty().toCharArray().joinToString("\u2009"),
                    color = AvViz.textGlass93, fontSize = AvType.xl2, fontFamily = AvInstr.mono, fontWeight = FontWeight.Medium,
                    letterSpacing = 2.sp, maxLines = 1
                )
            }
        }

        // Page dots, tappable even while faded out (a tap on a hidden dot still changes pane).
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .alpha(dotsAlpha.value)
                .padding(bottom = 4.dp)
                .background(AvViz.glass40, RoundedCornerShape(12.dp))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            panes.forEachIndexed { i, (key, label) ->
                val on = i == idx
                val w by animateDpAsState(if (on) 16.dp else 6.dp, spring(dampingRatio = 0.6f), label = "dot")
                Box(
                    Modifier
                        .size(width = 22.dp, height = 26.dp)
                        .semantics { contentDescription = "Show $label" }
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { pokes++; onSelect(key) },
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.width(w).height(6.dp).clip(CircleShape).background(if (on) AvInstr.text else AvViz.textGhost30))
                }
            }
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
            repeat(3) { Box(Modifier.width(18.dp).height(2.dp).background(AvInstr.text)) }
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
                Text("PFD CONTROLS", color = AvInstr.text, fontSize = AvType.xl, fontFamily = AvInstr.mono, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(Modifier.size(40.dp).clip(CircleShape).semantics { contentDescription = "Close controls" }.clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Text("✕", color = AvInstr.text, fontSize = AvType.xxl)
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
                    Text("QNH", color = AvInstr.dim, fontSize = AvType.md, fontFamily = AvInstr.mono)
                    Text(if (baroOn) "%.0f hPa".format(nav.qnhHpa) else "no barometer", color = if (baroOn) AvInstr.cyan else AvInstr.dim, fontSize = AvType.heading3, fontFamily = AvInstr.mono)
                }
                if (baroOn) {
                    SheetKey("−") { flight.setQnh(nav.qnhHpa - 1) }
                    SheetKey("+") { flight.setQnh(nav.qnhHpa + 1) }
                    SheetKey("STD") { flight.setQnh(1013.25) }
                }
            }
            val liveOn = featureOn(AppFeature.LIVE_TRACK)
            val tr by LiveTrackStore.state.collectAsState()
            val tiles = buildList<Triple<String, Pair<String, Color>, (() -> Unit)?>> {
                add(Triple("ALTITUDE", (if (baroOn) nav.altitudeMode.name else "GPS") to AvInstr.text,
                    if (baroOn) ({ flight.setAltitudeMode(when (nav.altitudeMode) { AltitudeMode.AUTO -> AltitudeMode.BARO; AltitudeMode.BARO -> AltitudeMode.GPS; AltitudeMode.GPS -> AltitudeMode.AUTO }) }) else null))
                add(Triple("HEADING", (if (compassOn) when (nav.headingMode) { HeadingMode.AUTO -> "AUTO"; HeadingMode.MAG -> "MAG"; HeadingMode.TRACK -> "TRK" } else "TRK") to AvInstr.text,
                    if (compassOn) ({ flight.setHeadingMode(when (nav.headingMode) { HeadingMode.AUTO -> HeadingMode.MAG; HeadingMode.MAG -> HeadingMode.TRACK; HeadingMode.TRACK -> HeadingMode.AUTO }) }) else null))
                add(Triple("ATTITUDE", when {
                    gpsAttOn && sensAttOn -> when (nav.attitudeMode) { AttitudeMode.AUTO -> "AUTO"; AttitudeMode.GPS -> "GPS"; AttitudeMode.SENSORS -> "SENSORS" }
                    gpsAttOn -> "GPS"; sensAttOn -> "SENSORS"; else -> "OFF"
                } to AvInstr.text, if (gpsAttOn && sensAttOn) ({ flight.setAttitudeMode(when (nav.attitudeMode) { AttitudeMode.AUTO -> AttitudeMode.GPS; AttitudeMode.GPS -> AttitudeMode.SENSORS; AttitudeMode.SENSORS -> AttitudeMode.AUTO }) }) else null))
                add(Triple("LEVEL", "SET ZERO" to AvInstr.green, { flight.levelNow(); onDismiss() }))
                add(Triple("RECORDER", (if (nav.recording) "● REC" else "OFF") to (if (nav.recording) AvInstr.red else AvInstr.dim),
                    { if (nav.recording) flight.stopRecording("user") else flight.startRecording("user") }))
                add(Triple("SCREEN", "LOCK" to AvInstr.amber, { onDismiss(); onLock() }))
                add(Triple("DEMO", (if (nav.isDemo) "ON" else "OFF") to (if (nav.isDemo) AvInstr.green else AvInstr.dim),
                    { if (nav.isDemo) flight.stopDemo() else flight.startDemo() }))
                if (liveOn) {
                    add(Triple("LIVE TRACK", (if (tr.tracking) (tr.label ?: "ON") else "FIND ›") to (if (tr.tracking) AvInstr.green else AvInstr.cyan),
                        { onDismiss(); TrackerUi.open.value = true }))
                }
                if (onNerds != null) add(Triple("STATS FOR NERDS", "OPEN ›" to AvInstr.cyan, { onDismiss(); onNerds() }))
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
    ) { Text(label, color = AvInstr.text, fontSize = if (label.length > 1) AvType.lg else AvType.titleSize, fontFamily = AvInstr.mono) }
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
        Text(key, color = AvInstr.dim, fontSize = AvType.md, fontFamily = AvInstr.mono, maxLines = 1)
        Text(value, color = color, fontSize = AvType.xl2, fontFamily = AvInstr.mono, maxLines = 1)
    }
}

/** Fades the left/right edge of a horizontally scrolling row while more content hides there. */
fun Modifier.fadingEdgesX(state: ScrollState, width: androidx.compose.ui.unit.Dp = 24.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val w = width.toPx()
            if (state.value > 0) drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = w),
                size = size.copy(width = w), blendMode = BlendMode.DstIn)
            if (state.value < state.maxValue) drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - w, endX = size.width),
                topLeft = Offset(size.width - w, 0f), size = size.copy(width = w), blendMode = BlendMode.DstIn)
        }
