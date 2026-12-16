package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhaseMachineTest {
    private class Sim {
        val m = PhaseMachine()
        val roll = LandingRollTracker()
        var t = 0.0
        val seen = ArrayList<Phase>()
        /** Runs [s] seconds at 1 Hz with the given profile (gs, vs, alt). */
        fun run(s: Int, gs: (Int) -> Double, vs: (Int) -> Double, alt: (Int) -> Double, appr: Boolean = false) {
            repeat(s) { i ->
                val g = gs(i); val v = vs(i); val a = alt(i)
                val lr = roll.update(t, g, v, a)
                m.update(t, g, v, a, appr, lr)?.let { seen += it.second }
                t += 1.0
            }
        }
        fun runConst(s: Int, gs: Double, vs: Double, alt: Double, appr: Boolean = false) = run(s, { gs }, { vs }, { alt }, appr)
    }

    @Test fun wholeFlightGoesThroughEveryPhaseOnce() {
        val s = Sim()
        s.runConst(30, 0.0, 0.0, 50.0)                              // parked
        s.runConst(60, 15.0, 0.0, 50.0)                             // taxi out
        s.runConst(40, 0.0, 0.0, 50.0)                              // hold short: still TAXI
        s.runConst(20, 15.0, 0.0, 50.0)                             // line up
        s.run(30, { 20.0 + it * 5.0 }, { 0.0 }, { 50.0 })           // roll to 165 kt
        s.run(600, { 250.0 }, { 2000.0 }, { 50.0 + it * 33.0 })     // climb
        s.runConst(1200, 450.0, 0.0, 35000.0)                       // cruise
        s.run(900, { 300.0 }, { -1800.0 }, { 35000.0 - it * 30.0 }) // descent to 8,000
        s.run(300, { 180.0 }, { -800.0 }, { 3900.0 - it * 12.0 })   // approach
        s.run(20, { 135.0 - it * 5.0 }, { 0.0 }, { 50.0 })          // rollout
        s.runConst(120, 15.0, 0.0, 50.0)                            // taxi in
        s.runConst(70, 0.0, 0.0, 50.0)                              // parked at the stand
        assertEquals(
            listOf(Phase.PREFLIGHT, Phase.TAXI, Phase.TAKEOFF, Phase.CLIMB, Phase.CRUISE, Phase.DESCENT,
                Phase.APPROACH, Phase.LANDED, Phase.TAXI, Phase.PARKED),
            s.seen
        )
    }

    @Test fun cruiseTurbulenceNeverFlipsToClimbOrDescent() {
        val s = Sim()
        s.runConst(5, 450.0, 0.0, 35000.0)
        // +-800 fpm bumps for 20 s at a time, every minute, for 20 minutes.
        s.run(1200, { 450.0 }, { i -> if (i % 60 < 20) (if (i % 120 < 60) 800.0 else -800.0) else 0.0 }, { 35000.0 })
        assertEquals(listOf(Phase.CRUISE), s.seen)
    }

    @Test fun groundDemoLoopReturnsToParkedThenTakesOffAgain() {
        val s = Sim()
        repeat(2) {
            s.runConst(10, 0.0, 0.0, 50.0)
            s.run(30, { 5.0 * it }, { 0.0 }, { 50.0 })              // roll to 150 kt
            s.run(60, { 150.0 }, { 2000.0 }, { 50.0 + it * 33.0 })  // climb 60 s
            // teleport back to the runway start, parked
        }
        s.runConst(90, 0.0, 0.0, 50.0)
        // Climb -> stopped at once: LANDED, TAXI after 15 s slow, PARKED after 60 s more.
        // 10 s parked is shorter than the 15 s LANDED hold, so the second roll starts from LANDED.
        assertEquals(listOf(Phase.PREFLIGHT, Phase.TAXI, Phase.TAKEOFF, Phase.CLIMB, Phase.LANDED,
            Phase.TAKEOFF, Phase.CLIMB, Phase.LANDED, Phase.TAXI, Phase.PARKED), s.seen)
        assertEquals(Phase.PARKED, s.m.phase)
        assertTrue(s.seen.count { it == Phase.TAKEOFF } == 2)
    }

    @Test fun demoJumpFromRolloutBackToAltitudeLeavesLandedFast() {
        val s = Sim()
        s.run(300, { 180.0 }, { -800.0 }, { 3900.0 - it * 12.0 })
        s.run(15, { 135.0 - it * 5.0 }, { 0.0 }, { 50.0 })
        assertEquals(Phase.LANDED, s.m.phase)
        val t0 = s.t
        s.runConst(10, 250.0, 0.0, 2000.0)
        assertTrue(s.m.phase!!.airborne, "phase ${s.m.phase}")
        assertTrue(s.t - t0 <= 10.0)
    }

    @Test fun resetGivesASilentFreshClassification() {
        val m = PhaseMachine()
        m.update(0.0, 250.0, 2000.0, 9000.0)
        assertEquals(Phase.CLIMB, m.phase)
        m.reset()
        assertEquals(null to Phase.PREFLIGHT, m.update(1.0, null, null, null))
        assertNull(m.update(2.0, null, null, null))
    }

    @Test fun rejectedTakeoffGoesBackToTaxi() {
        val s = Sim()
        s.runConst(10, 15.0, 0.0, 50.0)
        s.run(20, { 20.0 + it * 4.0 }, { 0.0 }, { 50.0 })
        s.run(20, { 100.0 - it * 5.0 }, { 0.0 }, { 50.0 })
        s.runConst(10, 15.0, 0.0, 50.0)
        assertEquals(listOf(Phase.TAXI, Phase.TAKEOFF, Phase.TAXI), s.seen)
    }

    @Test fun goAroundFromApproachClimbs() {
        val s = Sim()
        s.run(120, { 160.0 }, { -800.0 }, { 3000.0 - it * 12.0 })
        s.run(30, { 170.0 }, { 2000.0 }, { 1600.0 + it * 33.0 })
        assertEquals(listOf(Phase.APPROACH, Phase.CLIMB), s.seen)
    }
}
