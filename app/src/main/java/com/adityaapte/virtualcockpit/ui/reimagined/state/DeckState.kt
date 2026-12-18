package com.adityaapte.virtualcockpit.ui.reimagined.state

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// ─────────────────────────── GLASS DECK state machine (SPEC §3) ───────────────────────────

/** The three lenses on the pill. FLY is home. */
enum class Lens(val label: String) { BRIEF("BRIEF"), FLY("FLY"), LOGBOOK("LOGBOOK") }

/** What fills the world layer in FLY. */
enum class DeckMode(val label: String) {
    HUD("HUD"), MAP("MAP"), SPOT("SPOT"), TAXI("TAXI"),
    // Pane-only views for the split and quad layouts (Aditya 16 Dec: any pane can show any view).
    PFD("PFD"), CHARTS("CHARTS"), FMS("FMS"), CONTROLS("CONTROLS"),
}

/** Tools and overlays presented as glass sheets (one at a time). */
@Immutable
sealed interface ActiveSheet {
    val title: String
    data object None : ActiveSheet { override val title = "" }
    data object Fms : ActiveSheet { override val title = "FMS" }
    data object Nearest : ActiveSheet { override val title = "Nearest" }
    data class Charts(val auto: String? = null) : ActiveSheet { override val title = "Charts" }
    data object Taxi : ActiveSheet { override val title = "Taxi" }
    data object Nerds : ActiveSheet { override val title = "Stats for nerds" }
    data object RawData : ActiveSheet { override val title = "Raw GNSS" }
    data object Recorder : ActiveSheet { override val title = "Recorder" }
    data object Satellite : ActiveSheet { override val title = "Scenery" }
    data object Instruments : ActiveSheet { override val title = "Instruments" }
    data object Qnh : ActiveSheet { override val title = "QNH" }
    data object OfflineMaps : ActiveSheet { override val title = "Offline maps" }
    data object Settings : ActiveSheet { override val title = "Settings" }
}

/** Sheet resting positions (SPEC §5.6): PEEK 96 dp, HALF 50 %, FULL 92 % of the height. */
enum class SheetDetent { PEEK, HALF, FULL }

/** The default detent a sheet opens at. */
fun ActiveSheet.defaultDetent(): SheetDetent = when (this) {
    ActiveSheet.Settings, ActiveSheet.RawData, ActiveSheet.Nerds, ActiveSheet.Recorder, ActiveSheet.OfflineMaps -> SheetDetent.FULL
    else -> SheetDetent.HALF
}

@Immutable
data class DeckUiState(
    val lens: Lens = Lens.FLY,
    val deck: DeckMode = DeckMode.HUD,
    /** Right deck in the unfolded dual deck. */
    val rightDeck: DeckMode = DeckMode.MAP,
    /** Quad layout: bottom-left and bottom-right panes (tabletop: [pane4] is the table pane beside the controls). */
    val pane3: DeckMode = DeckMode.CHARTS,
    val pane4: DeckMode = DeckMode.PFD,
    val sheet: ActiveSheet = ActiveSheet.None,
    val detent: SheetDetent = SheetDetent.HALF,
    val drawerOpen: Boolean = false,
    val locked: Boolean = false,
    val hudDeclutter: Boolean = false,
)

/** Result of a system back press. */
enum class BackResult { CONSUMED, EXIT_GESTURE }

/** The only new state holder. Pure: intents in, state out (unit tested on the JVM). */
@Stable
class DeckController(initial: DeckUiState = DeckUiState()) {
    var state by mutableStateOf(initial)
        private set

    fun selectLens(l: Lens) { if (!state.locked) state = state.copy(lens = l, drawerOpen = false, sheet = ActiveSheet.None) }
    // Picking what the other half already shows swaps the halves, so the unfolded deck never shows the same
    // pane twice (tapping MAP set both halves to MAP, Fold test build 250).
    fun selectDeck(d: DeckMode) {
        if (state.locked) return
        state = if (d == state.rightDeck && d != state.deck) state.copy(lens = Lens.FLY, deck = d, rightDeck = state.deck)
        else state.copy(lens = Lens.FLY, deck = d)
    }
    fun selectRightDeck(d: DeckMode) {
        if (state.locked) return
        state = if (d == state.deck && d != state.rightDeck) state.copy(lens = Lens.FLY, rightDeck = d, deck = state.rightDeck)
        else state.copy(lens = Lens.FLY, rightDeck = d)
    }
    /** The four panes in reading order: top-left, top-right, bottom-left, bottom-right. */
    fun panes() = listOf(state.deck, state.rightDeck, state.pane3, state.pane4)
    /** Puts [d] in pane [i]; if another pane shows it, the two swap (no view shown twice). */
    fun selectPane(i: Int, d: DeckMode) {
        if (state.locked || i !in 0..3) return
        val p = panes().toMutableList()
        val j = p.indexOf(d)
        if (j >= 0 && j != i) p[j] = p[i]
        p[i] = d
        state = state.copy(lens = Lens.FLY, deck = p[0], rightDeck = p[1], pane3 = p[2], pane4 = p[3])
    }
    /**
     * One GL (3D) view on screen at a time. Keeps pane [keep], the user's newest pick, and turns every other 3D pane
     * among [visible] into a 2D view: the view [keep] showed before ([prev]) if that is free and 2D, else the first
     * free one. The renderer used to blank the newer pane silently, so the pill read "SPOT | HUD" over a MAP
     * (Fold test build 271).
     */
    fun keepOneGl(keep: Int, visible: List<Int>, is3d: (DeckMode) -> Boolean, prev: DeckMode? = null) {
        val p = panes().toMutableList()
        if (keep !in p.indices || !is3d(p[keep])) return
        var changed = false
        for (k in visible) if (k != keep && k in p.indices && is3d(p[k])) {
            p[k] = prev?.takeIf { !is3d(it) && it !in p } ?: FREE_2D.firstOrNull { it !in p } ?: DeckMode.MAP
            changed = true
        }
        if (changed) state = state.copy(deck = p[0], rightDeck = p[1], pane3 = p[2], pane4 = p[3])
    }
    private companion object {
        val FREE_2D = listOf(DeckMode.MAP, DeckMode.PFD, DeckMode.CHARTS, DeckMode.FMS, DeckMode.TAXI)
    }
    fun swapDecks() { state = state.copy(deck = state.rightDeck, rightDeck = state.deck) }
    fun open(sheet: ActiveSheet, detent: SheetDetent = sheet.defaultDetent()) {
        if (state.locked) return
        state = state.copy(sheet = sheet, detent = detent, drawerOpen = false)
    }
    fun setDetent(d: SheetDetent) { state = state.copy(detent = d) }
    fun dismissSheet() { state = state.copy(sheet = ActiveSheet.None) }
    fun toggleDrawer() { if (!state.locked) state = state.copy(drawerOpen = !state.drawerOpen) }
    fun closeDrawer() { state = state.copy(drawerOpen = false) }
    fun toggleDeclutter() { state = state.copy(hudDeclutter = !state.hudDeclutter) }
    fun lock() { state = state.copy(locked = true, drawerOpen = false, sheet = ActiveSheet.None) }
    fun unlock() { state = state.copy(locked = false) }

    /** Back order (SPEC §3.2): sheet -> drawer -> lens != FLY -> FLY -> legacy double-back exit. */
    fun back(): BackResult {
        val s = state
        when {
            s.locked -> return BackResult.CONSUMED
            s.sheet != ActiveSheet.None -> state = s.copy(sheet = ActiveSheet.None)
            s.drawerOpen -> state = s.copy(drawerOpen = false)
            s.lens != Lens.FLY -> state = s.copy(lens = Lens.FLY)
            else -> return BackResult.EXIT_GESTURE
        }
        return BackResult.CONSUMED
    }

    /**
     * Auto-deck on a debounced phase EDGE (SPEC §3.3), only when enabled and only from MAP, so a deck
     * the pilot picked is never fought. [chartsAvailable] = destination has saved charts.
     */
    fun onPhaseEdge(prev: FlightPhase?, next: FlightPhase, autoSwitch: Boolean, chartsAvailable: Boolean, dual: Boolean) {
        if (prev == null || prev == next || !autoSwitch || state.locked) return
        val s = state
        val target = if (dual) s.rightDeck else s.deck
        val setTarget: (DeckMode) -> DeckUiState = { m -> if (dual) s.copy(rightDeck = m) else s.copy(deck = m) }
        state = when {
            next == FlightPhase.TAXI && target == DeckMode.MAP -> setTarget(DeckMode.TAXI)
            next.airborne && !prev.airborne && target == DeckMode.TAXI -> setTarget(DeckMode.MAP)
            // Only from the FLY lens on MAP, like the classic shell (the ILS chart opened over BRIEF, Fold test build 240).
            next == FlightPhase.APPROACH && chartsAvailable && s.lens == Lens.FLY && target == DeckMode.MAP && s.sheet == ActiveSheet.None ->
                s.copy(sheet = ActiveSheet.Charts(auto = "ILS"), detent = SheetDetent.HALF)
            else -> s
        }
    }
}

// ─────────────────────────── Flight phase (SPEC §3.3) ───────────────────────────

enum class FlightPhase(val label: String, val airborne: Boolean) {
    PREFLIGHT("PREFLIGHT", false), TAXI("TAXI", false), TAKEOFF("TAKEOFF", true), CLIMB("CLIMB", true),
    CRUISE("CRUISE", true), DESCENT("DESCENT", true), APPROACH("APPROACH", true), LANDED("LANDED", false),
    PARKED("PARKED", false),
    REPLAY("REPLAY", false),
}

/** Inputs, kept free of Android types so the derivation is JVM-testable. */
data class PhaseInputs(
    val groundSpeedKt: Double?,
    val vsiFpm: Double?,
    /** Same predicate as the classic AppRoot `approaching` (VS < -500, GS > 80, < 60 NM to dest, GPS valid). */
    val approaching: Boolean,
    val wasAirborne: Boolean,
    /** NavData.takeoffRoll: fast on the ground before the first climb. */
    val takeoffRoll: Boolean = false,
    /** Indicated altitude, ft: a descent below [APPROACH_BELOW_FT] reads APPROACH even without a route. */
    val altFt: Double? = null,
    /** NavData.landingRoll: level and braking after a descent. */
    val landingRoll: Boolean = false,
)

const val APPROACH_BELOW_FT = 4000.0

/** Same thresholds as the legacy rawPhase (AIR > 60 kt, GROUND < 40 kt). */
fun phaseOf(i: PhaseInputs): FlightPhase {
    val gs = i.groundSpeedKt ?: return FlightPhase.PREFLIGHT
    val vs = i.vsiFpm ?: 0.0
    return when {
        gs < 40 && i.wasAirborne -> FlightPhase.LANDED
        gs < 3 -> FlightPhase.PREFLIGHT
        gs < 40 -> FlightPhase.TAXI
        i.landingRoll -> FlightPhase.LANDED
        gs <= 60 || i.takeoffRoll -> FlightPhase.TAKEOFF
        i.approaching -> FlightPhase.APPROACH
        vs < -300 && gs <= 220 && (i.altFt ?: Double.MAX_VALUE) < APPROACH_BELOW_FT -> FlightPhase.APPROACH
        vs > 500 -> FlightPhase.CLIMB
        vs < -500 -> FlightPhase.DESCENT
        else -> FlightPhase.CRUISE
    }
}

/** 10 s hold debounce: a raw phase must persist [holdMs] before it becomes the shown phase. */
class PhaseDebouncer(private val holdMs: Long = 10_000) {
    var phase: FlightPhase? = null
        private set
    private var candidate: FlightPhase? = null
    private var since = 0L

    /** Feed a raw phase at [nowMs]; returns the (prev, new) edge when the shown phase changes. */
    fun feed(raw: FlightPhase, nowMs: Long): Pair<FlightPhase?, FlightPhase>? {
        if (raw == phase) { candidate = null; return null }
        if (raw != candidate) { candidate = raw; since = nowMs }
        // The very first phase after start-up is taken at once (silently: prev == null).
        // Leaving LANDED for an airborne phase needs only 3 s: after a real landing that cannot happen by
        // jitter, and the DEMO loop's jump back to 2,000 ft kept LANDED on screen ~20 s (Fold test build 240).
        val hold = if (phase == FlightPhase.LANDED && raw.airborne) minOf(holdMs, 3_000L) else holdMs
        if (phase == null || nowMs - since >= hold) {
            val prev = phase
            phase = raw; candidate = null
            return prev to raw
        }
        return null
    }
}
