package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.Waypoint
import com.adityaapte.virtualcockpit.ui.reimagined.lens.BriefMath
import com.adityaapte.virtualcockpit.ui.reimagined.lens.monthHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassDeckPass2Test {
    @Test fun orbitDecaysWithTau325AndStops() {
        val v = 400.0
        assertEquals(v / Math.E, SpotInertia.decay(v, 0.325, SpotInertia.ORBIT_TAU_S), 1e-9)
        assertEquals(130.0, SpotInertia.remaining(v, SpotInertia.ORBIT_TAU_S), 1e-9)
        // Simulate 60 fps: stops below 2 deg/s within ~2 s, total travel close to v·τ.
        var w = v; var travel = 0.0; var frames = 0
        while (!SpotInertia.orbitStopped(w, 0.0)) { travel += w / 60; w = SpotInertia.decay(w, 1.0 / 60, SpotInertia.ORBIT_TAU_S); frames++ }
        assertTrue(frames in 90..130); assertEquals(130.0, travel, 5.0)
    }

    @Test fun zoomSnapsToOneWithinFourPercent() {
        assertEquals(1.03, SpotInertia.snapToOne(1.03)!!, 0.0); assertNull(SpotInertia.snapToOne(1.06)); assertNull(SpotInertia.snapToOne(1.0))
    }

    @Test fun briefMath() {
        val maa = Waypoint("VOMM", "Chennai", 12.9941, 80.1709); val del = Waypoint("VIDP", "Delhi", 28.5562, 77.1000)
        val nm = BriefMath.routeNm(listOf(maa, del))
        assertTrue("MAA-DEL is ~950 NM, got $nm", nm in 930.0..970.0)
        assertEquals("2h 07m", BriefMath.ete(nm.coerceIn(951.0, 951.0)))
        assertTrue(BriefMath.courseDeg(maa, del) in 345..355)
        assertEquals(0.0, BriefMath.routeNm(listOf(maa)), 0.0)
    }

    @Test fun monthHeaders() {
        assertEquals("DECEMBER 2026", monthHeader("2026-12-11T10:00:00Z")); assertEquals("EARLIER", monthHeader("x"))
    }
}
