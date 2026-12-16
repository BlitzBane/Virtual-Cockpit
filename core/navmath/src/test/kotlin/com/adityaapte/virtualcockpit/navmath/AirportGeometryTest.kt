package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.tan

class AirportGeometryTest {
    private val o = GeoPoint(12.995, 80.17361)

    @Test fun projectionRoundTripAndScale() {
        val p = LocalProjection(o)
        val q = destinationPoint(o.lat, o.lon, 69.05, 3000.0)
        val (x, y) = p.toXY(q)
        assertEquals(3000.0, hypot(x, y), 0.01)
        assertEquals(69.05, Math.toDegrees(kotlin.math.atan2(x, y)), 1e-6)
        val back = p.toGeo(x, y)
        assertEquals(q.lat, back.lat, 1e-7); assertEquals(q.lon, back.lon, 1e-7)
        // Fast projection agrees within 0.1 % at 4 km.
        val f = p.toXYFast(q.lat, q.lon)
        assertEquals(x, f.first, 3.0); assertEquals(y, f.second, 3.0)
    }

    @Test fun alongCross() {
        val ahead = destinationPoint(o.lat, o.lon, 90.0, 1000.0)
        val right = destinationPoint(ahead.lat, ahead.lon, 180.0, 50.0)
        val (a, c) = alongCrossM(o, 90.0, right)
        assertEquals(1000.0, a, 0.5); assertEquals(50.0, c, 0.5)
        val (a2, c2) = alongCrossM(o, 90.0, destinationPoint(o.lat, o.lon, 0.0, 30.0))
        assertEquals(0.0, a2, 0.1); assertEquals(-30.0, c2, 0.1)
    }

    @Test fun runwayStripWithDisplacedThreshold() {
        // 3000 m runway on 090 true; RWY 09 threshold displaced 300 m.
        val west = o
        val east = destinationPoint(o.lat, o.lon, 90.0, 3000.0)
        val thr09 = destinationPoint(o.lat, o.lon, 90.0, 300.0)
        fun rw(d: String, b: Double, t: GeoPoint, e: GeoPoint) = Ad2Runway(d, b, 3000, 45, null, t, e, null, null, null, null, null, null, null)
        val strips = runwayStrips(listOf(rw("09", 90.0, thr09, east), rw("27", 270.0, east, west)))
        assertEquals(1, strips.size)
        val s = strips[0]
        assertEquals("09", s.desA); assertEquals("27", s.desB)
        assertEquals(3000.0, s.lengthM, 0.5)
        assertEquals(300.0, s.displacedA, 0.5)
        assertEquals(0.0, s.displacedB, 0.5)
        assertEquals(45.0, s.widthM, 0.0)
    }

    @Test fun uprightLabels() {
        assertEquals(0.0, uprightAngleDeg(1.0, 0.0), 1e-9)
        assertEquals(0.0, uprightAngleDeg(-1.0, 0.0), 1e-9)   // right-to-left flips to left-to-right
        assertEquals(45.0, uprightAngleDeg(-1.0, -1.0), 1e-9)
        assertEquals(90.0, uprightAngleDeg(0.0, 1.0), 1e-9)
        assertEquals(90.0, uprightAngleDeg(0.0, -1.0), 1e-9)
    }

    @Test fun polylineAndPolygon() {
        val l = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 10.0)
        assertEquals(20.0, polylineLength(l), 1e-9)
        val m = pointAlong(l, 0.75)
        assertEquals(10.0, m[0], 1e-9); assertEquals(5.0, m[1], 1e-9); assertEquals(0.0, m[2], 1e-9)
        val sq = listOf(0.0 to 0.0, 4.0 to 0.0, 4.0 to 2.0, 0.0 to 2.0)
        assertEquals(8.0, polygonArea(sq), 1e-9)
        val (cx, cy) = polygonCentroid(sq)
        assertEquals(2.0, cx, 1e-9); assertEquals(1.0, cy, 1e-9)
    }

    @Test fun holdBarDirection() {
        val twy = listOf(listOf(0.0 to 0.0, 0.0 to 100.0), listOf(50.0 to 50.0, 150.0 to 50.0))
        val (brg, d) = nearestSegmentBearing(2.0, 30.0, twy)!!
        assertEquals(0.0, brg, 1e-9); assertEquals(2.0, d, 1e-9)
        assertEquals(90.0, nearestSegmentBearing(100.0, 52.0, twy)!!.first, 1e-9)
    }

    @Test fun scaleAndCollision() {
        assertEquals(500.0, niceStep(730.0), 0.0)
        assertEquals(1000.0, niceStep(1900.0), 0.0)
        assertEquals(200.0, niceStep(200.0), 0.0)
        assertEquals(0.2, niceStep(0.3), 1e-12)
        assertTrue(rectsOverlap(doubleArrayOf(0.0, 0.0, 10.0, 10.0), doubleArrayOf(5.0, 5.0, 15.0, 15.0)))
        assertFalse(rectsOverlap(doubleArrayOf(0.0, 0.0, 10.0, 10.0), doubleArrayOf(10.0, 0.0, 20.0, 10.0)))
    }

    @Test fun slantRange() {
        val b = destinationPoint(o.lat, o.lon, 0.0, 1852.0)
        assertEquals(1852.0, slantRangeM(o, 0.0, b, 0.0), 0.5)
        // 3000 ft straight up over the antenna reads 0.49 NM.
        assertEquals(914.4, slantRangeM(o, 914.4, o, 0.0), 1e-6)
    }

    @Test fun glideHeightFlatLimitAndCurvature() {
        // Near the threshold the glide path is a straight 3 degree line.
        assertEquals(300.0 * tan(Math.toRadians(3.0)), ApproachBuilder.glideHeightM(300.0, 3.0), 0.01)
        // At 10 NM the sphere drops away by about d^2/2R = 26.9 m below the flat-earth line.
        val d = 18520.0
        val flat = d * tan(Math.toRadians(3.0))
        assertEquals(flat + d * d / (2 * EARTH_RADIUS_M), ApproachBuilder.glideHeightM(d, 3.0), 1.0)
    }
}
