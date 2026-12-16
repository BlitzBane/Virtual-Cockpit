package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteGeoTest {
    // VOMM (Chennai) -> VICG (Chandigarh)
    private val fLat = 12.99; private val fLon = 80.17
    private val tLat = 30.67; private val tLon = 76.79

    @Test
    fun intermediatePointEndsAndMiddle() {
        val (a, b) = intermediatePoint(fLat, fLon, tLat, tLon, 0.0)
        assertEquals(fLat, a, 1e-6); assertEquals(fLon, b, 1e-6)
        val (c, d) = intermediatePoint(fLat, fLon, tLat, tLon, 1.0)
        assertEquals(tLat, c, 1e-6); assertEquals(tLon, d, 1e-6)
        val (mLa, mLo) = intermediatePoint(fLat, fLon, tLat, tLon, 0.5)
        val total = distanceNm(fLat, fLon, tLat, tLon)
        assertEquals(total / 2, distanceNm(fLat, fLon, mLa, mLo), 0.5)
    }

    @Test
    fun alongTrackOnTheLine() {
        val (mLa, mLo) = intermediatePoint(fLat, fLon, tLat, tLon, 0.3)
        val total = distanceNm(fLat, fLon, tLat, tLon)
        assertEquals(total * 0.3, alongTrackNm(mLa, mLo, fLat, fLon, tLat, tLon), 0.5)
        assertEquals(0.0, crossTrackNm(mLa, mLo, fLat, fLon, tLat, tLon), 0.05)
    }

    @Test
    fun desiredTrackFollowsGreatCircle() {
        // At departure DTK equals the initial course.
        assertEquals(
            initialBearingDeg(fLat, fLon, tLat, tLon),
            desiredTrackDeg(fLat, fLon, fLat, fLon, tLat, tLon),
            0.2
        )
        val (mLa, mLo) = intermediatePoint(fLat, fLon, tLat, tLon, 0.5)
        val expected = initialBearingDeg(mLa, mLo, tLat, tLon)
        // 20 NM east of the midpoint: DTK is still the course of the line, not the bearing to the destination.
        val offLon = mLo + 20.0 / (60.0 * kotlin.math.cos(Math.toRadians(mLa)))
        val dtk = desiredTrackDeg(mLa, offLon, fLat, fLon, tLat, tLon)
        assertEquals(expected, dtk, 0.5)
        // East of a northbound line is right of course.
        assertTrue(crossTrackNm(mLa, offLon, fLat, fLon, tLat, tLon) > 15.0)
    }
}
