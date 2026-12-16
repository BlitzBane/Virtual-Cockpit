package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PfdGeometryTest {
    @Test fun rightBankSkyPointerMovesLeftWithTheHorizon() {
        // 737/A320: right bank, horizon turns anticlockwise on screen, sky pointer goes with it.
        assertEquals(-30.0, PfdGeometry.horizonRotationDeg(30.0), 1e-9)
        assertEquals(PfdGeometry.horizonRotationDeg(30.0), PfdGeometry.bankPointerRotationDeg(30.0), 1e-9)
        assertTrue(PfdGeometry.bankPointerTipX(30.0) < 0)
        assertEquals(-0.5, PfdGeometry.bankPointerTipX(30.0), 1e-9)
    }

    @Test fun leftBankSkyPointerMovesRight() {
        assertEquals(20.0, PfdGeometry.horizonRotationDeg(-20.0), 1e-9)
        assertTrue(PfdGeometry.bankPointerTipX(-20.0) > 0)
        assertEquals(0.0, PfdGeometry.bankPointerTipX(0.0), 1e-9)
    }

    @Test fun vsiScaleMatchesBoeingMarks() {
        assertEquals(0.0, PfdGeometry.vsiFraction(0.0), 1e-9)
        assertEquals(0.42, PfdGeometry.vsiFraction(1000.0), 1e-9)
        assertEquals(0.70, PfdGeometry.vsiFraction(2000.0), 1e-9)
        assertEquals(1.0, PfdGeometry.vsiFraction(6000.0), 1e-9)
        assertEquals(1.0, PfdGeometry.vsiFraction(9000.0), 1e-9) // pegged
        assertEquals(-0.85, PfdGeometry.vsiFraction(-4000.0), 1e-9) // descent below centre
        assertTrue(PfdGeometry.vsiFraction(2500.0) < 1.0) // a normal airliner climb is not pegged
    }

    @Test fun flightPathMarker() {
        // 3 deg glide path at 140 kt is about -743 fpm.
        assertEquals(-3.0, PfdGeometry.flightPathAngleDeg(-743.0, 140.0)!!, 0.05)
        assertNull(PfdGeometry.flightPathAngleDeg(-700.0, 10.0))
        // Nose 2.5 deg up on a 3 deg descent: marker 5.5 deg below the nose.
        val (dx, dy) = PfdGeometry.fpmOffsetDeg(2.5, -743.0, 140.0, 4.0)
        assertEquals(5.5, dy, 0.05)
        assertEquals(4.0, dx, 1e-9)
        // GPS pitch (= flight path angle): on the boresight.
        assertEquals(0.0, PfdGeometry.fpmOffsetDeg(-3.0, -743.0, 140.0, null).second, 0.05)
    }

    @Test fun drift() {
        assertEquals(5.0, PfdGeometry.driftDeg(95.0, 90.0)!!, 1e-9)
        assertEquals(-10.0, PfdGeometry.driftDeg(355.0, 5.0)!!, 1e-9)
        assertNull(PfdGeometry.driftDeg(null, 5.0))
    }
}
