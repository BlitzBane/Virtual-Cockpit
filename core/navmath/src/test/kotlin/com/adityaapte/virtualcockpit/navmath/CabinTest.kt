package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CabinTest {
    @Test fun pressure() {
        assertEquals(0.0, Cabin.pressureAltitudeFt(1013.25), 1.0)
        assertEquals(8000.0, Cabin.pressureAltitudeFt(Cabin.isaPressureHpa(8000.0)), 1.0)
        // Cabin at 8,000 ft, aircraft at FL370: about 7.8 psi differential.
        assertEquals(7.8, Cabin.diffPsi(Cabin.isaPressureHpa(8000.0), 37000.0), 0.2)
    }

    @Test fun turbulenceAndWindow() {
        assertEquals(Cabin.Turb.SMOOTH, Cabin.turbulence(Cabin.rmsG(listOf(1.0, 1.01, 0.99, 1.0))))
        assertEquals(Cabin.Turb.MODERATE, Cabin.turbulence(0.2))
        val sats = listOf(Cabin.Sat(90.0, 20.0, 40.0), Cabin.Sat(100.0, 30.0, 38.0), Cabin.Sat(270.0, 20.0, 22.0), Cabin.Sat(260.0, 25.0, 25.0))
        assertEquals("RIGHT", Cabin.windowSide(sats, 0.0).first)   // flying north, strong satellites east = right
        assertEquals("LEFT", Cabin.windowSide(sats, 180.0).first)
    }

    @Test fun interference() {
        val w = InterferenceWatch()
        for (i in 0 until 20) w.onSats(i * 1000L, listOf(45.0, 44.0, 43.0, 42.0, 30.0), 12)
        assertNull(w.reason)
        w.onSats(21_000, listOf(30.0, 29.0, 28.0, 27.0), 12)
        assertTrue(w.reason!!.contains("below normal"))
        w.onFix(0, 30.0, 75.0); w.onFix(1000, 31.0, 75.0)
        assertTrue(w.reason!!.startsWith("Position jump"))
    }
}
