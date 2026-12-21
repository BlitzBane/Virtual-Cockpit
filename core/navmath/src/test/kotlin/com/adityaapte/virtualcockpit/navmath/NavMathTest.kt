package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeoTest {
    // VOMM Chennai and VABB Mumbai (approximate ARP)
    private val maaLat = 12.9941; private val maaLon = 80.1709
    private val bomLat = 19.0887; private val bomLon = 72.8679

    @Test fun chennaiToMumbaiDistance() {
        val d = distanceNm(maaLat, maaLon, bomLat, bomLon)
        assertTrue(abs(d - 556.0) < 6.0, "distance was $d")
    }

    @Test fun chennaiToMumbaiBearingIsNorthWest() {
        val b = initialBearingDeg(maaLat, maaLon, bomLat, bomLon)
        assertTrue(b in 295.0..315.0, "bearing was $b")
    }

    @Test fun crossTrackSign() {
        // Leg due north along lon 80; aircraft east of it is RIGHT of track.
        val xte = crossTrackNm(13.5, 80.1, 13.0, 80.0, 14.0, 80.0)
        assertTrue(xte > 5.5 && xte < 6.2, "xte was $xte")
        assertTrue(cdiDotsFromXteNm(xte) < 0, "needle should point left, toward the course")
    }

    @Test fun eta() {
        assertEquals("01:00", formatEta(120.0, 120.0))
        assertEquals("—", formatEta(10.0, 2.0))
        assertEquals("—", formatEta(700.0, 5.0))
        assertEquals("—", formatEta(700.0, 29.0))
    }

    @Test fun angles() {
        assertEquals(10.0, wrap360(370.0), 1e-9)
        assertEquals(350.0, wrap360(-10.0), 1e-9)
        assertEquals(-170.0, wrap180(190.0), 1e-9)
        assertEquals(20.0, angleDiff(10.0, 350.0), 1e-9)
        assertEquals(1.0, trueToMagnetic(0.0, -1.0), 1e-9)
    }
}

class AtmosphereTest {
    @Test fun standardDayZeroAtQnh() {
        assertEquals(0.0, baroAltitudeM(1013.25, 1013.25), 1e-6)
    }

    @Test fun roughlyEightMetresPerHpaNearSeaLevel() {
        val a = baroAltitudeM(1012.25, 1013.25)
        assertTrue(a in 7.9..8.7, "alt was $a")
    }

    @Test fun qnhRoundTrip() {
        val q = qnhFor(1012.874, 28.0)
        assertEquals(28.0, baroAltitudeM(1012.874, q), 0.01)
    }

    @Test fun fl350Pressure() {
        // ISA: 238.4 hPa at 35,000 ft
        val ft = baroAltitudeM(238.4, 1013.25) * M_TO_FT
        assertTrue(abs(ft - 35000) < 150, "ft was $ft")
    }
}

class VerticalFilterTest {
    private fun noisy(sigma: Double, r: Random) = r.nextDouble(-1.0, 1.0) * sigma * 1.7

    @Test fun parkedBaroReadsZero() {
        val f = VerticalFilter(timeConstantS = 1.5)
        val r = Random(1)
        var worst = 0.0
        for (i in 0 until 25 * 60) {             // 60 s at 25 Hz, ~0.2 m noise
            f.update(10.0 + noisy(0.2, r), i / 25.0)
            if (i > 25 * 10) worst = maxOf(worst, abs(f.vsiFpm()!!))
        }
        assertTrue(worst < 120.0, "worst parked VSI $worst fpm")
    }

    @Test fun tracksSteadyClimb() {
        val f = VerticalFilter(timeConstantS = 1.5)
        val climbMps = 1000.0 / MPS_TO_FPM        // 1000 fpm
        val r = Random(2)
        for (i in 0 until 25 * 20) {
            val t = i / 25.0
            f.update(100.0 + climbMps * t + noisy(0.2, r), t)
        }
        val v = f.vsiFpm()!!
        assertTrue(abs(v - 1000.0) < 150.0, "VSI was $v")
    }

    @Test fun gpsRateClimb() {
        val f = VerticalFilter(timeConstantS = 2.5)
        val climbMps = -1500.0 / MPS_TO_FPM
        val r = Random(3)
        for (i in 0 until 5 * 30) {
            val t = i / 5.0
            f.update(3000.0 + climbMps * t + noisy(2.0, r), t)
        }
        val v = f.vsiFpm()!!
        assertTrue(abs(v + 1500.0) < 300.0, "VSI was $v")
    }

    @Test fun gapResets() {
        val f = VerticalFilter(timeConstantS = 1.0)
        f.update(0.0, 0.0); f.update(10.0, 1.0)
        f.update(500.0, 10.0)
        assertEquals(500.0, f.altitudeM!!, 1e-9)
        assertEquals(0.0, f.rateMps, 1e-9)
    }
}

class OrientationTest {
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    /** Device rotated about world up by [deg] clockwise (as seen from above). */
    private fun yawed(deg: Double): FloatArray {
        val a = Math.toRadians(deg)
        val c = kotlin.math.cos(a).toFloat(); val s = kotlin.math.sin(a).toFloat()
        // device Y (forward) ends up pointing at bearing deg: (east, north) = (sin, cos)
        return floatArrayOf(c, s, 0f, -s, c, 0f, 0f, 0f, 1f)
    }

    @Test fun flatHeading() {
        assertEquals(0.0, Orientation.headingDeg(identity, Orientation.FORWARD_FLAT)!!, 1e-6)
        assertEquals(90.0, Orientation.headingDeg(yawed(90.0), Orientation.FORWARD_FLAT)!!, 1e-4)
        assertEquals(225.0, Orientation.headingDeg(yawed(225.0), Orientation.FORWARD_FLAT)!!, 1e-4)
    }

    @Test fun uprightHeading() {
        // Upright portrait facing north: device Y = up, device -Z = north, X = east.
        val r = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        assertEquals(0.0, Orientation.headingDeg(r, Orientation.FORWARD_UPRIGHT)!!, 1e-6)
        assertNull(Orientation.headingDeg(r, Orientation.FORWARD_FLAT)) // device Y points up
    }

    @Test fun rightTurnIsPositiveFlatAndUpright() {
        // Clockwise from above = negative rotation about world up.
        val flat = Orientation.turnRateDps(identity, floatArrayOf(0f, 0f, Math.toRadians(-3.0).toFloat()))
        assertEquals(3.0, flat, 1e-4)
        val upright = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        // world up = device Y for an upright phone
        val up = Orientation.turnRateDps(upright, floatArrayOf(0f, Math.toRadians(-3.0).toFloat(), 0f))
        assertEquals(3.0, up, 1e-4)
    }

    @Test fun angleSmootherWraps() {
        val s = AngleSmoother(1.0)
        s.update(359.0, 0.0)
        val v = s.update(1.0, 0.5)
        assertNotNull(v)
        assertTrue(v > 359.0 || v < 1.0, "smoothed $v")
    }
}

class SelectorTest {
    @Test fun autoAltitudeSwitchesToGpsInPressurisedCabin() {
        val s = AltitudeSelector()
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 30.0, 40.0))
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 300.0, 40.0))
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 6000.0, 35000.0))
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 300.0, 40.0)) // hysteresis
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 100.0, 40.0))
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, null, 40.0))
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.BARO, null, 40.0)) // fallback
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.GPS, 120.0, null)) // fallback
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.GPS, 120.0, 40.0))
        assertEquals(AltitudeSource.NONE, s.select(AltitudeMode.GPS, null, null))
    }

    @Test fun autoAltitudeTakesGpsFrom60KtOnTheTakeoffRoll() {
        val s = AltitudeSelector()
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 30.0, 40.0, 20.0))
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 30.0, 40.0, 59.0))
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 30.0, 40.0, 60.0)) // barometers agree, speed rules
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 30.0, 40.0, 55.0)) // hysteresis band
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 30.0, 40.0, 45.0)) // landing rollout
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.BARO, 30.0, 40.0, 200.0)) // forced BARO stays
    }

    @Test fun altitudeBlendEasesOntoTheNewSource() {
        val b = AltitudeBlend(blendS = 4.0)
        assertEquals(100.0, b.update(0.0, AltitudeSource.BARO, 100.0, 0.0).first!!, 1e-9)
        // Switch to GPS reading 300 ft: starts at the shown 100 ft, half way after 2 s, on GPS after 4 s.
        assertEquals(100.0, b.update(1.0, AltitudeSource.GPS, 300.0, 2000.0).first!!, 1e-9)
        assertEquals(200.0, b.update(3.0, AltitudeSource.GPS, 300.0, 2000.0).first!!, 1e-9)
        assertEquals(300.0, b.update(5.0, AltitudeSource.GPS, 300.0, 2000.0).first!!, 1e-9)
        assertEquals(350.0, b.update(6.0, AltitudeSource.GPS, 350.0, 2000.0).first!!, 1e-9)
        assertEquals(null, b.update(7.0, AltitudeSource.NONE, null, null).first)
    }

    @Test fun headingUsesOnlyTheChosenReference() {
        val s = HeadingSelector()
        assertEquals(HeadingSource.TRACK, s.select(HeadingMode.TRACK, true, true))
        assertEquals(HeadingSource.NONE, s.select(HeadingMode.TRACK, true, false)) // never falls back to the compass
        assertEquals(HeadingSource.MAG, s.select(HeadingMode.MAG, true, true))
        assertEquals(HeadingSource.NONE, s.select(HeadingMode.MAG, false, true))
    }

    @Test fun trackHoldKeepsTheLastTaxiTrackWhenStopped() {
        val h = TrackHold()
        assertEquals(null, h.update(null, 0.0, null)) // nothing yet at a cold start
        assertEquals(null, h.update(120.0, 1.5, 2.0)) // too slow
        assertEquals(287.0, h.update(287.0, 12.0, 1.0))
        assertEquals(287.0, h.update(40.0, 0.5, 30.0)) // stopped: the noisy track is ignored
        assertEquals(287.0, h.update(95.0, 8.0, 45.0)) // poor bearing accuracy
        assertEquals(300.0, h.update(300.0, 8.0, null))
        h.reset(); assertEquals(null, h.held)
    }

    @Test
    fun altitudeHoldsGpsWhenLostInPressurisedCabin() {
        val s = AltitudeSelector()
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 6470.0, 35000.0))
        assertTrue(s.pressurised)
        // GPS lost at FL350: hold the last GPS altitude, never the cabin barometer.
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 6470.0, null))
        assertTrue(s.holding)
        assertEquals(35000.0, s.lastGpsFt!!, 0.1)
        // GPS back: live again.
        assertEquals(AltitudeSource.GPS, s.select(AltitudeMode.AUTO, 6470.0, 34990.0))
        assertFalse(s.holding)
        // Forced BARO is the user's choice and is honoured.
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.BARO, 6470.0, null))
        // On the ground the two agree again: no more hold, baro fallback as before.
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 50.0, 40.0))
        assertFalse(s.pressurised)
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 50.0, null))
    }

    @Test
    fun resetAfterDemoHoldsNothing() {
        val s = AltitudeSelector()
        // DEMO at 2,000 ft against a real bench barometer latches the cabin rule.
        s.select(AltitudeMode.AUTO, 30.0, 2000.0)
        assertTrue(s.pressurised)
        s.reset()
        // Demo stopped, no fix indoors: nothing to show (the HUD showed ALT 500 GPS here, build 240).
        assertEquals(AltitudeSource.BARO, s.select(AltitudeMode.AUTO, 30.0, null))
        assertFalse(s.holding)
        s.reset()
        assertEquals(AltitudeSource.NONE, s.select(AltitudeMode.AUTO, null, null))
    }
}
