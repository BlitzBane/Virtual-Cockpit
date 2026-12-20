package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttitudeFilterTest {
    @Test fun nothingShownWithoutATarget() {
        val f = AttitudeFilter()
        assertNull(f.sample(1.0))
        f.setTarget(null, null, 2.0)
        assertNull(f.sample(3.0))
    }

    @Test fun startsLevelAndEasesInWithoutOvershoot() {
        val f = AttitudeFilter()
        f.setTarget(2.5, 20.0, 0.0)
        var t = 0.0
        var last = 0.0
        while (t < 10.0) {
            t += 1.0 / 60
            val a = assertNotNull(f.sample(t))
            assertTrue(a.rollDeg <= 20.0 + 1e-9, "overshoot ${a.rollDeg}")
            assertTrue(a.rollDeg - last <= 6.0 / 60 + 1e-9, "roll rate above 6 deg/s")
            last = a.rollDeg
        }
        assertEquals(20.0, last, 0.05)
    }

    @Test fun rollRateIsLimitedForASpike() {
        // A 52 deg step in one row (MAA-BOM recording) takes several seconds and never moves faster than 6 deg/s.
        val f = AttitudeFilter()
        f.setTarget(2.5, 0.0, 0.0)
        repeat(60) { f.sample(it / 60.0) }
        f.setTarget(2.5, 52.0, 1.0)
        assertEquals(0.0, f.sample(1.0)!!.rollDeg, 1e-6)
        assertTrue(f.sample(1.2)!!.rollDeg <= 1.2 + 1e-9)
        f.setTarget(2.5, 0.0, 1.2) // the spike is gone at the next fix
        var peak = 0.0
        var t = 1.2
        while (t < 6.0) { t += 1.0 / 60; peak = maxOf(peak, f.sample(t)!!.rollDeg) }
        assertTrue(peak <= 1.2 + 1e-9, "spike reached $peak deg")
    }

    @Test fun sampleRateDoesNotChangeTheResult() {
        val a = AttitudeFilter(); val b = AttitudeFilter()
        a.setTarget(3.0, 15.0, 0.0); b.setTarget(3.0, 15.0, 0.0)
        var t = 0.0
        while (t < 2.0) { t += 1.0 / 60; a.sample(t) }
        t = 0.0
        while (t < 2.0) { t += 1.0 / 30; b.sample(t) }
        assertTrue(abs(a.sample(2.0)!!.rollDeg - b.sample(2.0)!!.rollDeg) < 0.3)
    }

    @Test fun longGapJumpsToTheTarget() {
        val f = AttitudeFilter()
        f.setTarget(2.0, 0.0, 0.0)
        f.sample(0.1)
        f.setTarget(4.0, 25.0, 0.2)
        val a = f.sample(30.0)!!
        assertEquals(25.0, a.rollDeg, 1e-9); assertEquals(4.0, a.pitchDeg, 1e-9)
    }

    @Test fun pitchRateIsLimited() {
        val f = AttitudeFilter()
        f.setTarget(0.0, 0.0, 0.0)
        f.sample(0.5)
        f.setTarget(12.0, 0.0, 1.0) // lift-off: 0 -> 12 deg
        assertTrue(f.sample(2.0)!!.pitchDeg <= 3.0 + 1e-9)
    }
}
