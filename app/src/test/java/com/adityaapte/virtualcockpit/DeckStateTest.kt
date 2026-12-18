package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.ui.reimagined.state.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckStateTest {
    private fun p(gs: Double?, vs: Double? = 0.0, appr: Boolean = false, air: Boolean = false) = phaseOf(PhaseInputs(gs, vs, appr, air))

    @Test fun phaseThresholdsMatchLegacy() {
        assertEquals(FlightPhase.PREFLIGHT, p(null)); assertEquals(FlightPhase.PREFLIGHT, p(2.0))
        assertEquals(FlightPhase.TAXI, p(15.0)); assertEquals(FlightPhase.TAKEOFF, p(55.0))
        assertEquals(FlightPhase.CLIMB, p(250.0, 1500.0)); assertEquals(FlightPhase.CRUISE, p(450.0, 0.0))
        assertEquals(FlightPhase.DESCENT, p(300.0, -1200.0)); assertEquals(FlightPhase.APPROACH, p(160.0, -800.0, appr = true))
        assertEquals(FlightPhase.LANDED, p(20.0, air = true))
    }

    @Test fun debounceHoldsTenSeconds() {
        val d = PhaseDebouncer()
        assertEquals(null to FlightPhase.TAXI, d.feed(FlightPhase.TAXI, 0))
        assertNull(d.feed(FlightPhase.TAKEOFF, 1_000)); assertNull(d.feed(FlightPhase.TAXI, 2_000))
        assertNull(d.feed(FlightPhase.TAKEOFF, 3_000)); assertNull(d.feed(FlightPhase.TAKEOFF, 12_999))
        assertEquals(FlightPhase.TAXI to FlightPhase.TAKEOFF, d.feed(FlightPhase.TAKEOFF, 13_000))
    }

    @Test fun backUnwindsSheetDrawerLensThenExits() {
        val c = DeckController()
        c.selectLens(Lens.BRIEF); c.toggleDrawer(); c.open(ActiveSheet.Fms)
        assertEquals(BackResult.CONSUMED, c.back()); assertEquals(ActiveSheet.None, c.state.sheet)
        c.toggleDrawer(); assertEquals(BackResult.CONSUMED, c.back()); assertTrue(!c.state.drawerOpen)
        assertEquals(BackResult.CONSUMED, c.back()); assertEquals(Lens.FLY, c.state.lens)
        assertEquals(BackResult.EXIT_GESTURE, c.back())
    }

    @Test fun lockBlocksIntents() {
        val c = DeckController(); c.lock(); c.open(ActiveSheet.Settings); c.selectDeck(DeckMode.SPOT)
        assertEquals(ActiveSheet.None, c.state.sheet); assertEquals(DeckMode.HUD, c.state.deck)
        assertEquals(BackResult.CONSUMED, c.back()); c.unlock(); c.selectDeck(DeckMode.SPOT); assertEquals(DeckMode.SPOT, c.state.deck)
    }

    @Test fun autoDeckOnlyOnEdgesAndFromMap() {
        val c = DeckController(DeckUiState(deck = DeckMode.MAP))
        c.onPhaseEdge(null, FlightPhase.TAXI, true, false, false); assertEquals(DeckMode.MAP, c.state.deck)
        c.onPhaseEdge(FlightPhase.PREFLIGHT, FlightPhase.TAXI, false, false, false); assertEquals(DeckMode.MAP, c.state.deck)
        c.onPhaseEdge(FlightPhase.PREFLIGHT, FlightPhase.TAXI, true, false, false); assertEquals(DeckMode.TAXI, c.state.deck)
        c.onPhaseEdge(FlightPhase.TAKEOFF, FlightPhase.CLIMB, true, false, false); assertEquals(DeckMode.TAXI, c.state.deck)
        c.onPhaseEdge(FlightPhase.TAXI, FlightPhase.TAKEOFF, true, false, false); assertEquals(DeckMode.MAP, c.state.deck)
        c.onPhaseEdge(FlightPhase.DESCENT, FlightPhase.APPROACH, true, true, false)
        assertEquals(ActiveSheet.Charts("ILS"), c.state.sheet)
        val hud = DeckController(DeckUiState(deck = DeckMode.HUD))
        hud.onPhaseEdge(FlightPhase.PREFLIGHT, FlightPhase.TAXI, true, false, false); assertEquals(DeckMode.HUD, hud.state.deck)
    }

    @Test fun pickingTheOtherHalfsPaneSwapsInsteadOfDuplicating() {
        val c = DeckController()  // HUD | MAP
        c.selectDeck(DeckMode.MAP)
        assertEquals(DeckMode.MAP, c.state.deck); assertEquals(DeckMode.HUD, c.state.rightDeck)
        c.selectRightDeck(DeckMode.MAP)
        assertEquals(DeckMode.HUD, c.state.deck); assertEquals(DeckMode.MAP, c.state.rightDeck)
        c.selectRightDeck(DeckMode.TAXI)
        assertEquals(DeckMode.HUD, c.state.deck); assertEquals(DeckMode.TAXI, c.state.rightDeck)
    }

    @Test fun quadPanesNeverShowAViewTwice() {
        val c = DeckController(DeckUiState(deck = DeckMode.HUD, rightDeck = DeckMode.MAP, pane3 = DeckMode.CHARTS, pane4 = DeckMode.PFD))
        c.selectPane(3, DeckMode.MAP) // MAP moves to bottom-right, PFD takes its old place
        assertEquals(listOf(DeckMode.HUD, DeckMode.PFD, DeckMode.CHARTS, DeckMode.MAP), c.panes())
        c.selectPane(2, DeckMode.FMS)
        assertEquals(listOf(DeckMode.HUD, DeckMode.PFD, DeckMode.FMS, DeckMode.MAP), c.panes())
        c.lock(); c.selectPane(0, DeckMode.TAXI)
        assertEquals(DeckMode.HUD, c.state.deck)
    }

    @Test fun newest3dPickWinsAndTheOtherPaneFallsBackTo2d() {
        val is3d = { d: DeckMode -> d == DeckMode.SPOT || d == DeckMode.HUD }
        val c = DeckController(DeckUiState(deck = DeckMode.SPOT, rightDeck = DeckMode.MAP))
        // SPOT left, then HUD picked for the right pane (Fold test build 271 showed MAP under "SPOT | HUD").
        c.selectRightDeck(DeckMode.HUD); c.keepOneGl(1, listOf(0, 1), is3d, DeckMode.MAP)
        assertEquals(DeckMode.HUD, c.state.rightDeck)
        assertEquals(DeckMode.MAP, c.state.deck)
        // A hidden pane is left alone.
        val q = DeckController(DeckUiState(deck = DeckMode.MAP, rightDeck = DeckMode.PFD, pane3 = DeckMode.CHARTS, pane4 = DeckMode.SPOT))
        q.selectDeck(DeckMode.HUD); q.keepOneGl(0, listOf(0, 1), is3d, DeckMode.MAP)
        assertEquals(DeckMode.SPOT, q.state.pane4)
        // In the quad the old 3D pane takes a free 2D view.
        q.keepOneGl(0, listOf(0, 1, 2, 3), is3d, DeckMode.MAP)
        assertEquals(listOf(DeckMode.HUD, DeckMode.PFD, DeckMode.CHARTS, DeckMode.MAP), q.panes())
    }
}
