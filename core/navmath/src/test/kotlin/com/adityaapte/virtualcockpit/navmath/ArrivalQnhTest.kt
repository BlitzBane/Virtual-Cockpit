package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArrivalQnhTest {
    @Test fun fieldQnhMakesTheAltimeterReadFieldElevation() {
        // BOM (about 39 ft), cabin pressure on the ground 1015.3 hPa (MAA-BOM recording, 19 Dec).
        val elevM = 39.0 / 3.28084
        val q = ArrivalQnh.fieldQnhHpa(1015.3, elevM)
        assertEquals(elevM + ArrivalQnh.PHONE_ABOVE_FIELD_M, baroAltitudeM(1015.3, q), 0.05)
        assertTrue(q in 1016.5..1018.0, "QNH $q")
    }

    @Test fun bigJumpsOnlyFromAMetar() {
        assertTrue(ArrivalQnh.acceptable(1017.2, 1014.6, fromMetar = false))
        assertFalse(ArrivalQnh.acceptable(995.0, 1014.6, fromMetar = false))
        assertTrue(ArrivalQnh.acceptable(995.0, 1014.6, fromMetar = true))
        assertFalse(ArrivalQnh.acceptable(1200.0, 1014.6, fromMetar = true))
    }

    @Test fun qnhFromElsewhere() {
        // Set at the MAA gate, before take-off: stale at BOM.
        assertTrue(ArrivalQnh.fromElsewhere(1_000L, 2_000L, null, null, null, null))
        // Set after take-off but 520 NM away (MAA -> BOM).
        assertTrue(ArrivalQnh.fromElsewhere(3_000L, 2_000L, 12.99, 80.16, 19.09, 72.86))
        // Set here after landing.
        assertFalse(ArrivalQnh.fromElsewhere(3_000L, 2_000L, 19.09, 72.86, 19.091, 72.861))
        // Nothing known: not stale.
        assertFalse(ArrivalQnh.fromElsewhere(null, null, null, null, 19.0, 72.0))
    }

    @Test fun pressureMustBeSteadyForTheWholeWindow() {
        val s = PressureSteadiness(windowS = 30.0, maxRangeHpa = 0.3)
        for (i in 0..20) s.add(i.toDouble(), 1015.3)
        assertNull(s.steadyHpa(20.0)) // window not full yet
        for (i in 21..40) s.add(i.toDouble(), 1015.3 + (i % 3) * 0.05)
        assertNotNull(s.steadyHpa(40.0))
        s.add(41.0, 1016.0) // cabin still pressurised / moving
        assertNull(s.steadyHpa(41.0))
    }
}
