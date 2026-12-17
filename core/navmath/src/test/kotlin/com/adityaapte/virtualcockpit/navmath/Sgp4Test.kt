package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** SGP4 against the reference implementation (python-sgp4, WGS-72) and passes against Skyfield. */
class Sgp4Test {
    private val str3l1 = "1 88888U          80275.98708465  .00073094  13844-3  66816-4 0    8"
    private val str3l2 = "2 88888  72.8435 115.9689 0086731  52.6988 110.5714 16.05824518  105"
    private val issL1 = "1 25544U 98067A   26350.50000000  .00016717  00000-0  30270-3 0  9998"
    private val issL2 = "2 25544  51.6392 211.4567 0004123  65.4321 294.7000 15.49812345 49990"

    private fun close(exp: DoubleArray, got: DoubleArray?, tolKm: Double, what: String) {
        assertNotNull(what, got)
        for (i in 0..2) assertEquals("$what [$i]", exp[i], got!![i], tolKm)
    }

    @Test fun spacetrackReport3Vector() {
        val s = Sgp4(Tle.parse("TEST", str3l1, str3l2)!!)
        assertTrue(s.ok)
        val exp = mapOf(
            0.0 to doubleArrayOf(2328.969753, -5995.220513, 1719.972972),
            360.0 to doubleArrayOf(2456.107065, -6071.938555, 1222.897686),
            720.0 to doubleArrayOf(2567.562297, -6112.503839, 713.963744),
            1440.0 to doubleArrayOf(2742.553988, -6079.670091, -326.390126),
        )
        for ((t, r) in exp) close(r, s.propagate(t)?.first, 1e-3, "t=$t")
    }

    @Test fun issLikeSetMatchesReference() {
        val tle = Tle.parse("ISS (ZARYA)", issL1, issL2)!!
        assertEquals(25544, tle.noradId)
        assertEquals("98067A", tle.intlDes)
        assertEquals(3.027e-4, tle.bstar, 1e-9)
        // 2026 day 350.5 = 16 Dec 2026 12:00 UTC
        assertEquals(1797422400000L, tle.epochMs)
        val s = Sgp4(tle)
        close(doubleArrayOf(-5796.7312, -3545.3795, -0.9035), s.propagate(0.0)?.first, 1e-3, "t0")
        close(doubleArrayOf(5983.6570, 3185.9349, 488.0961), s.propagate(45.0)?.first, 1e-3, "t45")
        close(doubleArrayOf(5962.8852, 3248.6291, -311.2150), s.propagate(1440.0)?.first, 1e-3, "t1440")
        close(doubleArrayOf(6211.9816, 2605.5212, -913.2575), s.propagate(4320.0)?.first, 1e-2, "t4320")
    }

    @Test fun passesOverParisMatchSkyfield() {
        val s = Sgp4(Tle.parse("ISS", issL1, issL2)!!)
        val obs = SatPasses.Observer { Triple(48.85, 2.35, 0.0) }
        val passes = SatPasses.find(s, obs, 1797422400000L, 1797508800000L, minElDeg = 10.0)
        // Skyfield: peaks (ms, el, az) for the passes above 10 deg in that day.
        val ref = listOf(
            Triple(1797423499383L, 76.50, 156.87), Triple(1797429313728L, 50.71, 356.11),
            Triple(1797435134334L, 71.81, 16.15), Triple(1797440929893L, 30.46, 215.00),
            Triple(1797501240071L, 10.83, 134.00), Triple(1797507008705L, 53.25, 151.62),
        )
        assertEquals(ref.size, passes.size)
        for ((p, r) in passes.zip(ref)) {
            assertTrue("peak time ${p.peakMs} vs ${r.first}", abs(p.peakMs - r.first) < 5_000)
            assertEquals("peak el", r.second, p.peakElDeg, 0.3)
            assertTrue(p.endMs > p.peakMs && p.peakMs > p.startMs)
        }
    }

    @Test fun parseAllHandlesNamesAndJunk() {
        val text = "ISS (ZARYA)\n$issL1\n$issL2\n\n$str3l1\n$str3l2\ngarbage\n"
        val all = Tle.parseAll(text)
        assertEquals(2, all.size)
        assertEquals("ISS (ZARYA)", all[0].name)
        assertEquals("NORAD 88888", all[1].name)
        assertNull(Tle.parse(null, "1 short", "2 short"))
    }

    @Test fun deepSpaceRefused() {
        // A geostationary-like set (1.0027 revs/day) is outside the near-Earth model.
        val l2 = "2 99999   0.0500  90.0000 0002000  10.0000 300.0000  1.00270000    10"
        val l1 = "1 99999U 20001A   26350.50000000  .00000000  00000-0  00000-0 0  9990"
        val s = Sgp4(Tle.parse("GEO", l1, l2)!!)
        assertFalse(s.ok)
        assertNull(s.positionKm(1797422400000L))
    }

    @Test fun shadowAndTrains() {
        // A point 7000 km straight away from the Sun is in the shadow; towards the Sun it is lit.
        val t = 1797530400000L
        val sun = Sky.sun(t)
        val ra = Math.toRadians(sun.raDeg); val dec = Math.toRadians(sun.decDeg)
        val u = doubleArrayOf(kotlin.math.cos(dec) * kotlin.math.cos(ra), kotlin.math.cos(dec) * kotlin.math.sin(ra), kotlin.math.sin(dec))
        assertTrue(SatPasses.sunlit(doubleArrayOf(u[0] * 7000, u[1] * 7000, u[2] * 7000), t))
        assertFalse(SatPasses.sunlit(doubleArrayOf(-u[0] * 7000, -u[1] * 7000, -u[2] * 7000), t))
        val low = Tle.parse("STARLINK-X", issL1, issL2)!!
        assertTrue(SatPasses.starlinkTrain(low))
    }
}
