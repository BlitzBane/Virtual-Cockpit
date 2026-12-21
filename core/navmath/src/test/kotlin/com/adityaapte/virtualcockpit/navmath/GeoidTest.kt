package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoidTest {
    @Test fun gridLoadsAndMatchesKnownEgm96Values() {
        assertTrue(Geoid.available)
        // EGM96 reference values (GeographicLib egm96-15), within the 1 degree grid's error.
        assertEquals(17.16, Geoid.undulationM(0.0, 0.0)!!, 0.5)
        assertEquals(13.61, Geoid.undulationM(90.0, 0.0)!!, 0.5)
        assertEquals(-91.8, Geoid.undulationM(13.0, 80.0)!!, 1.0) // Chennai area: about -92 m
        assertEquals(-17.2, Geoid.undulationM(40.0, -105.0)!!, 1.0) // west longitude wraps
    }

    @Test fun interpolatesBetweenGridPointsAndWrapsAtTheDateLine() {
        val a = Geoid.undulationM(13.0, 80.0)!!; val b = Geoid.undulationM(13.0, 81.0)!!
        assertEquals((a + b) / 2, Geoid.undulationM(13.0, 80.5)!!, 1e-9)
        assertEquals(Geoid.undulationM(10.0, 359.5)!!, Geoid.undulationM(10.0, -0.5)!!, 1e-9)
        assertEquals(1000.0 - a, Geoid.mslFromEllipsoidM(1000.0, 13.0, 80.0)!!, 1e-9)
    }
}
