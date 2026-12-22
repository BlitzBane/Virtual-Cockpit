package com.adityaapte.virtualcockpit.ui.reimagined.command

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.ui.reimagined.state.DeckMode
import com.adityaapte.virtualcockpit.ui.reimagined.state.FlightPhase
import com.adityaapte.virtualcockpit.ui.reimagined.state.Lens
import com.adityaapte.virtualcockpit.ui.reimagined.theme.*
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Capsule dot colour: Emerald GPS, Amber DEMO, Crimson no fix (SPEC §5.1). */
fun capsuleColor(nav: NavData, t: GlassTokens): Color = when {
    nav.isDemo -> t.caution
    nav.gpsValid -> t.valid
    else -> t.alert
}

/**
 * Floating Command Pill: phase capsule · BRIEF/FLY/LOGBOOK lens segment · deck chips (FLY) · REC · ⋯.
 * Horizontal swipe cycles the deck, drag up opens the drawer, long-press opens the quick menu.
 * In HUD it fades to 35 % after 6 s without a touch.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CommandPill(
    nav: NavData,
    phase: FlightPhase?,
    lens: Lens,
    deck: DeckMode,
    recording: Boolean,
    vertical: Boolean,
    onLens: (Lens) -> Unit,
    onDeck: (DeckMode) -> Unit,
    onRec: () -> Unit,
    onDrawer: () -> Unit,
    onLock: () -> Unit,
    onDemo: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /** Unfolded dual deck: the right half's pane, picked from the same ☰ menu. Null = one deck. */
    rightDeck: DeckMode? = null,
    onRightDeck: (DeckMode) -> Unit = {},
    /** Quad and tabletop layouts: every pane by name, picked from the same menu (replaces left/right). */
    panes: List<Pair<String, DeckMode>>? = null,
    onPane: (Int, DeckMode) -> Unit = { _, _ -> },
    /** Unfolded: the 2-pane / quad switch (null = not offered). */
    quad: Boolean? = null,
    onQuad: (Boolean) -> Unit = {},
) {
    val t = G.t
    var touchedAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var faded by remember { mutableStateOf(false) }
    LaunchedEffect(touchedAt, deck, lens) { faded = false; delay(6_000); faded = lens == Lens.FLY && deck == DeckMode.HUD }
    val a by animateFloatAsState(if (faded) 0.35f else 1f, label = "pillFade")
    var menu by remember { mutableStateOf(false) }
    var lensMenu by remember { mutableStateOf(false) }
    var deckMenu by remember { mutableStateOf(false) }
    // The full pill needs ~620 dp; below that (cover screen, its landscape rail) lens and deck collapse.
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val compact = (if (vertical) cfg.screenHeightDp else cfg.screenWidthDp) < 640
    val touch = { touchedAt = System.currentTimeMillis() }
    val content: @Composable () -> Unit = {
        // Phase capsule
        Row(
            Modifier.heightIn(min = 48.dp).combinedClickable(onClick = { touch(); onDrawer() }, onLongClick = { touch(); menu = true })
                .semantics { contentDescription = "Flight phase ${phase?.label ?: "—"}; long-press for quick menu" }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(9.dp).background(capsuleColor(nav, t), GlassShapes.pill))
            Spacer(Modifier.width(6.dp))
            Text(
                (phase?.label ?: "—") + if (nav.isDemo) " · DEMO" else "",
                style = GlassType.capsule, color = t.ink
            )
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Lock") }, onClick = { menu = false; onLock() })
                DropdownMenuItem(text = { Text(if (nav.isDemo) "Stop demo" else "Demo flight") }, onClick = { menu = false; onDemo() })
                DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; onSettings() })
            }
        }
        if (!compact) {
            // Lens segment
            Lens.entries.forEach { l ->
                Seg(l.label, l == lens, Modifier.width(GlassTouch.pillLensWidth)) { touch(); onLens(l) }
            }
        } else {
            // Cover screen / narrow (TAXI and ⋯ used to fall off the bar): one lens button and one deck
            // button, each opening a short list.
            Box {
                Seg(lens.label + " ▾", true, Modifier.widthIn(min = 64.dp)) { touch(); lensMenu = true }
                DropdownMenu(lensMenu, onDismissRequest = { lensMenu = false }) {
                    Lens.entries.forEach { l -> DropdownMenuItem(text = { Text(l.label) }, onClick = { lensMenu = false; onLens(l) }) }
                }
            }
        }
        // One pane menu in every layout, like the standard shell's ☰ pill (Aditya's item 8: menu navigation,
        // no swipes). Unfolded it lists both halves.
        if (lens == Lens.FLY) Box {
            val label = "☰ " + when {
                quad == true -> "QUAD"
                // The side rail stays narrow: naming both panes would take width from them.
                vertical && rightDeck != null -> "PANES"
                panes != null -> panes.joinToString(" | ") { it.second.label }
                else -> deck.label + (rightDeck?.let { " | " + it.label } ?: "")
            } + " ▾"
            // Two steps when there are several panes: pick the pane, then its view. One long list of every pane's
            // views scrolled the TABLE section off the tabletop screen (Fold test, build 271).
            val paneList = panes ?: if (rightDeck != null) listOf("LEFT PANE" to deck, "RIGHT PANE" to rightDeck) else listOf("PANE" to deck)
            var menuPane by remember { mutableStateOf(-1) }
            val shownPane = if (paneList.size == 1) 0 else menuPane
            val pick: (Int, DeckMode) -> Unit = { i, d ->
                deckMenu = false; menuPane = -1
                when { panes != null -> onPane(i, d); i == 0 -> onDeck(d); else -> onRightDeck(d) }
            }
            Seg(label, true, Modifier.widthIn(min = 72.dp)) { touch(); menuPane = -1; deckMenu = true }
            DropdownMenu(deckMenu, onDismissRequest = { deckMenu = false; menuPane = -1 }) {
                if (shownPane < 0) {
                    if (quad != null) DropdownMenuItem(text = { Text(if (quad) "◫  Two panes" else "▦  Quad split") }, onClick = { deckMenu = false; onQuad(!quad) })
                    paneList.forEachIndexed { i, (name, cur) ->
                        DropdownMenuItem(text = { Text("$name  ·  ${cur.label}  ▸") }, onClick = { menuPane = i })
                    }
                } else {
                    val (name, cur) = paneList[shownPane]
                    if (paneList.size > 1) DropdownMenuItem(text = { Text("◂  $name", style = GlassType.capsule, color = t.inkDim) }, onClick = { menuPane = -1 })
                    DeckMode.entries.forEach { d ->
                        DropdownMenuItem(text = { Text((if (d == cur) "● " else "   ") + d.label) }, onClick = { pick(shownPane, d) })
                    }
                }
            }
        }
        Seg(if (recording) "● REC" else "REC", recording, Modifier.widthIn(min = 56.dp), on = t.alert) { touch(); onRec() }
        Seg("⋯", false, Modifier.width(GlassTouch.min)) { touch(); onDrawer() }
    }
    val drag = Modifier.pointerInput(lens, deck) {
        var dx = 0f; var dy = 0f
        detectDragGestures(
            onDragStart = { dx = 0f; dy = 0f; touch() },
            onDrag = { ch, d -> ch.consume(); dx += d.x; dy += d.y },
            onDragEnd = {
                // Swipe up opens the drawer. Sideways swipes no longer change the pane (menu only, item 8).
                if (dy < -60f && abs(dy) > abs(dx)) onDrawer()
            }
        )
    }
    val base = modifier.alpha(a).glass(GlassShapes.pill, GlassElevation.E4).then(drag).padding(4.dp)
    if (vertical) Column(base.heightIn(min = GlassTouch.pillHeight), horizontalAlignment = Alignment.CenterHorizontally) { content() }
    else Row(base.height(GlassTouch.pillHeight), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun Seg(label: String, selected: Boolean, modifier: Modifier, on: Color = G.t.guidance, onClick: () -> Unit) {
    val t = G.t
    Box(
        modifier.heightIn(min = 48.dp).padding(2.dp)
            .then(if (selected) Modifier.background(on.copy(alpha = 0.22f), GlassShapes.pill) else Modifier)
            .combinedClickableCompat(onClick).semantics { this.selected = selected; contentDescription = label },
        contentAlignment = Alignment.Center
    ) { Text(label, style = GlassType.capsule, color = if (selected) t.ink else t.inkDim) }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)
