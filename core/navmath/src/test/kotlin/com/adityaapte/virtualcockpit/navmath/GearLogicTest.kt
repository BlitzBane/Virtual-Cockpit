package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GearLogicTest {
    @Test fun downOnTheGroundUpAfterLiftoffDownOnApproach() {
        val g = GearLogic()
        var t = 0.0
        fun step(n: Int, gnd: Boolean, agl: Double, vs: Double, gs: Double, appr: Boolean = false): Double {
            var p = 0.0; repeat(n) { p = g.update(t, gnd, agl, vs, gs, appr); t += 0.1 }; return p
        }
        assertEquals(1.0, step(50, true, 0.0, 0.0, 120.0), 1e-9)
        // 2 s after lift-off, climbing through 40 ft: still down.
        assertEquals(1.0, step(20, false, 40.0, 1500.0, 160.0), 1e-9)
        // Past 3 s and 50 ft: retracts over 8 s.
        val mid = step(40, false, 300.0, 2000.0, 170.0)
        assertTrue("moving $mid", mid in 0.4..0.7)
        assertEquals(0.0, step(80, false, 1500.0, 2000.0, 200.0), 1e-9)
        // Cruise and a fast descent: stays up.
        assertEquals(0.0, step(100, false, 9000.0, -1500.0, 280.0), 1e-9)
        // Below 2,000 ft, slow and descending: extends.
        step(10, false, 1800.0, -800.0, 170.0)
        assertTrue(g.down)
        assertEquals(1.0, step(90, false, 1200.0, -700.0, 150.0), 1e-9)
        // Touchdown: down and locked.
        assertEquals(1.0, step(5, true, 0.0, 0.0, 130.0), 1e-9)
    }

    @Test fun approachFlagExtendsAndLowDescentNeverStaysUp() {
        val g = GearLogic()
        g.update(0.0, false, 3000.0, 1000.0, 250.0); g.update(4.0, false, 3000.0, 1000.0, 250.0)
        assertTrue(!g.down)
        g.update(5.0, false, 1900.0, -700.0, 200.0, approach = true)
        assertTrue(g.down)
        val h = GearLogic()
        h.update(0.0, false, 3000.0, 1000.0, 250.0); h.update(4.0, false, 3000.0, 1000.0, 250.0)
        h.update(5.0, false, 400.0, -900.0, 220.0)
        assertTrue(h.down)
    }

    @Test fun firstSeenInFlightStartsUp() {
        val g = GearLogic()
        assertEquals(0.0, g.update(0.0, false, 1500.0, 0.0, 200.0), 1e-9)
        assertEquals(0.0, g.update(30.0, false, 1500.0, 0.0, 200.0), 1e-9) // level scenic flight: stays up
    }
}
