package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TakeoffRollTest {
    @Test fun rollAt150KtIsTakeoffUntilTheClimb() {
        val t = TakeoffRollTracker()
        assertFalse(t.update(0.0, 0.0, 0.0, 50.0))
        assertFalse(t.update(10.0, 12.0, 0.0, 50.0))
        assertTrue(t.update(60.0, 80.0, 0.0, 50.0))
        assertTrue(t.update(90.0, 150.0, 100.0, 50.0))
        assertFalse(t.update(96.0, 160.0, 2000.0, 300.0))
        // Level-off after the climb is not a roll again.
        assertFalse(t.update(200.0, 250.0, 0.0, 3000.0))
    }

    @Test fun startedMidFlightIsNeverARoll() {
        val t = TakeoffRollTracker()
        assertFalse(t.update(0.0, 450.0, 0.0, 35_000.0))
        // Low and level at speed without having been slow first (DEMO, app opened in a climb-out) either.
        val u = TakeoffRollTracker()
        assertFalse(u.update(0.0, 250.0, 0.0, 9_840.0))
        assertFalse(u.update(60.0, 250.0, 0.0, 9_840.0))
    }

    @Test fun longFastRunWithoutClimbStopsBeingARoll() {
        val t = TakeoffRollTracker()
        t.update(-1.0, 5.0, 0.0, 3000.0)
        assertTrue(t.update(0.0, 100.0, 0.0, 3000.0))
        assertFalse(t.update(121.0, 100.0, 0.0, 3000.0))
    }

    @Test fun landingThenSlowResets() {
        val t = TakeoffRollTracker()
        t.update(-1.0, 0.0, 0.0, 50.0)
        t.update(0.0, 150.0, 2000.0, 1000.0)
        assertFalse(t.update(10.0, 140.0, -700.0, 100.0))
        assertFalse(t.update(60.0, 10.0, 0.0, 50.0))
        assertTrue(t.update(600.0, 100.0, 0.0, 50.0))
    }

    @Test fun approachAfterASlowStartIsNotARoll() {
        val t = TakeoffRollTracker()
        t.update(0.0, 0.0, 0.0, 2000.0)
        assertFalse(t.update(5.0, 140.0, -700.0, 1700.0))
        assertFalse(t.update(30.0, 135.0, 0.0, 1500.0))
    }
}

class LandingRollTest {
    @Test fun touchdownThenBrakingIsALandingRoll() {
        val t = LandingRollTracker()
        var s = 0.0
        repeat(30) { assertFalse(t.update(s, 140.0, -700.0, 1500.0 - s * 40)); s += 1 }
        // Touchdown: level, braking 4 kt/s.
        var gs = 135.0
        var on = false
        repeat(20) { on = t.update(s, gs, 0.0, 50.0) || on; gs -= 4; s += 1 }
        assertTrue(on)
        assertFalse(t.update(s, 20.0, 0.0, 50.0))
    }

    @Test fun levelOffOnApproachIsNotALanding() {
        val t = LandingRollTracker()
        var s = 0.0
        repeat(20) { t.update(s, 180.0, -1000.0, 3500.0 - s * 50); s += 1 }
        repeat(30) { assertFalse(t.update(s, 175.0, 0.0, 2500.0)); s += 1 }
    }

    @Test fun goAroundResets() {
        val t = LandingRollTracker()
        t.update(0.0, 140.0, -700.0, 500.0)
        assertFalse(t.update(1.0, 140.0, 1500.0, 520.0))
    }

    @Test fun demoJumpBackToAltitudeEndsTheRollAtOnce() {
        val t = LandingRollTracker()
        var s = 0.0
        repeat(30) { t.update(s, 140.0, -700.0, 1500.0 - s * 40); s += 1 }
        var gs = 135.0
        var on = false
        repeat(10) { on = t.update(s, gs, 0.0, 50.0) || on; gs -= 4; s += 1 }
        assertTrue(on)
        // The loop jumps back to 2,000 ft at approach speed, VS still smoothed near 0.
        assertFalse(t.update(s, 140.0, 0.0, 2000.0))
        assertFalse(t.update(s + 1, 140.0, -700.0, 1960.0))
    }

    @Test fun resetClearsTheRoll() {
        val t = LandingRollTracker()
        var s = 0.0
        repeat(30) { t.update(s, 140.0, -700.0, 1500.0 - s * 40); s += 1 }
        var gs = 135.0
        repeat(10) { t.update(s, gs, 0.0, 50.0); gs -= 4; s += 1 }
        t.reset()
        assertFalse(t.update(s, gs, 0.0, 50.0))
    }
}
