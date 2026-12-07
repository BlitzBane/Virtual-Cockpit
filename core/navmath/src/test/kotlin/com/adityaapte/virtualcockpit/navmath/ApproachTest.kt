package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class ApproachTest {
    private val thr = GeoPoint(12.0, 80.0)
    private val end = destinationPoint(thr.lat, thr.lon, 90.0, 3000.0)
    // GP antenna 300 m past the threshold, 120 m left (north) of a 090 runway.
    private val gpPos = destinationPoint(destinationPoint(thr.lat, thr.lon, 90.0, 300.0).lat, destinationPoint(thr.lat, thr.lon, 90.0, 300.0).lon, 0.0, 120.0)
    private val locPos = destinationPoint(thr.lat, thr.lon, 90.0, 3300.0)

    private fun data(gpAngle: Double? = 3.0, gp: GeoPoint? = gpPos, loc: GeoPoint? = locPos) = Ad2Data(
        "VXYZ", thr, 100.0, -2.0, 2010, 0.025,
        listOf(
            Ad2Runway("09", 90.0, 3000, 45, null, thr, end, 90.0, 92.0, 3000, 3000, 3000, 3000, null),
            Ad2Runway("27", 270.0, 3000, 45, null, end, thr, 110.0, null, 3000, 3000, 3000, 3000, null),
        ),
        emptyList(),
        listOf(
            Ad2Navaid("LOC", "09", "IXYZ", 109.9, "MHZ", null, "CAT I", loc, null, null),
            Ad2Navaid("GP", "09", "IXYZ", 333.8, "MHZ", null, null, gp, null, gpAngle),
            Ad2Navaid("DME", "09", "IXYZ", null, null, "36X", null, gp, 100.0, null),
        ),
        emptyList(),
    )

    @Test fun courseAndCrossingHeight() {
        val a = ApproachBuilder.build(data(), "09", 2026.0)!!
        assertEquals(90.0, a.finalTrueDeg, 0.0)
        // Variation 2.0 W in 2010 changing 0.025 E per year -> 1.6 W in 2026 -> 091.6 M.
        assertEquals(91.6, a.finalMagDeg!!, 1e-9)
        assertTrue(a.rdhFromGpPosition)
        assertEquals(300.0 * tan(Math.toRadians(3.0)) * M_TO_FT, a.rdhFt, 0.5)
        assertEquals(a.rdhFt, a.profile.first { it.distThrNm == 0.0 }.hatFt, 0.5)
        assertTrue(a.checks.any { it.contains("Localizer antenna on the extended centreline") })
        assertTrue(a.glideAngleStated)
    }

    @Test fun profileAndDme() {
        val a = ApproachBuilder.build(data(), "09", 2026.0)!!
        val p5 = a.profile.first { it.distThrNm == 5.0 }
        // Flat-earth 3 degrees: 318.4 ft/NM; plus RDH; plus curvature (about 22 ft at 5.2 NM).
        val flat = (5 * 1852.0 + 300.0) * tan(Math.toRadians(3.0)) * M_TO_FT
        assertEquals(flat + 22.0, p5.hatFt, 3.0)
        assertEquals(90.0 + p5.hatFt, p5.altFt, 1e-9)
        // The DME sits 300 m past the threshold, so it reads about 0.16 NM more than the distance to go.
        assertEquals(5.0 + 300.0 / 1852.0, p5.dmeNm!!, 0.02)
        // Glide path crossing 1000 ft above threshold.
        val c1000 = a.crossings.first { it.first == 1000 }.second
        val p = ApproachBuilder.build(data(), "09", 2026.0, listOf(c1000))!!.profile[0]
        assertEquals(1000.0, p.hatFt, 0.5)
        // Profile point positions lie on the extended centreline, behind the threshold.
        val (al, cr) = alongCrossM(thr, 90.0, p5.position)
        assertEquals(-5 * 1852.0, al, 1.0); assertEquals(0.0, cr, 0.5)
    }

    @Test fun fallbacksAreReported() {
        val a = ApproachBuilder.build(data(gpAngle = null, gp = null), "09", 2026.0)!!
        assertEquals(3.0, a.glideAngleDeg, 0.0)
        assertFalse(a.glideAngleStated)
        assertEquals(50.0, a.rdhFt, 0.0)
        assertNull(a.dmeAtThrNm)
        assertTrue(a.notes.any { it.contains("assumed") })
        assertTrue(a.notes.any { it.contains("50 ft") })
    }

    @Test fun offsetLocalizerIsFlagged() {
        val off = destinationPoint(locPos.lat, locPos.lon, 0.0, 200.0)
        val a = ApproachBuilder.build(data(loc = off), "09", 2026.0)!!
        assertTrue(a.notes.any { it.contains("off the centreline") })
    }

    @Test fun noIlsNoApproach() {
        assertNull(ApproachBuilder.build(data(), "27", 2026.0))
    }
}
