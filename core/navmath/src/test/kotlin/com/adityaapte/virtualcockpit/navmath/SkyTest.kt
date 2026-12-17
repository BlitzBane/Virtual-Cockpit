package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

/**
 * Window Planetarium maths against references computed with Skyfield + JPL DE421 (apparent places,
 * no refraction) for an observer at 13.0 N 80.2 E, 10 km up. Tolerance 0.3 deg: a cabin window
 * watcher cannot tell better than a degree.
 */
class SkyTest {
    private val lat = 13.0
    private val lon = 80.2

    private data class Ref(val ms: Long, val name: String, val alt: Double, val az: Double)

    private val refs = listOf(
        Ref(1797530400000L, "Moon", 13.359, 270.580), Ref(1797530400000L, "Mars", 8.881, 80.192),
        Ref(1797530400000L, "Jupiter", 19.282, 80.212), Ref(1797530400000L, "Saturn", 21.354, 265.761),
        Ref(1797530400000L, "Venus", -53.049, 92.809), Ref(1797530400000L, "Mercury", -79.721, 178.840),
        Ref(1797530400000L, "Sun", -76.657, 217.748), Ref(1797530400000L, "Sirius", 51.326, 139.605),
        Ref(1740787200000L, "Moon", -26.150, 86.832), Ref(1740787200000L, "Mercury", -26.807, 84.766),
        Ref(1740787200000L, "Venus", -33.334, 68.007), Ref(1740787200000L, "Mars", -27.862, 308.919),
        Ref(1740787200000L, "Jupiter", -53.320, 341.805), Ref(1740787200000L, "Saturn", -23.549, 90.323),
        Ref(1740787200000L, "Sun", -14.187, 94.656), Ref(1740787200000L, "Sirius", -49.002, 259.332),
        Ref(1815220800000L, "Moon", 66.342, 172.010), Ref(1815220800000L, "Mercury", -4.470, 291.397),
        Ref(1815220800000L, "Venus", 6.478, 292.542), Ref(1815220800000L, "Mars", 74.401, 223.436),
        Ref(1815220800000L, "Jupiter", 52.103, 275.208), Ref(1815220800000L, "Saturn", -62.529, 319.408),
        Ref(1815220800000L, "Sun", 15.035, 289.870), Ref(1815220800000L, "Sirius", -0.729, 252.976),
    )

    private fun ours(r: Ref): Sky.Horizontal = when (r.name) {
        "Sun" -> Sky.toHorizontal(Sky.sun(r.ms), lat, lon, r.ms)
        "Moon" -> {
            val (eq, _, _) = Sky.moon(r.ms)
            val h = Sky.toHorizontal(eq, lat, lon, r.ms)
            Sky.Horizontal(Sky.moonTopocentricAlt(h.altDeg, eq.distance), h.azDeg)
        }
        "Sirius" -> Sky.toHorizontal(Sky.precess(101.28715, -16.71612, r.ms), lat, lon, r.ms)
        else -> Sky.toHorizontal(Sky.planet(Sky.Planet.valueOf(r.name.uppercase()), r.ms).first, lat, lon, r.ms)
    }

    @Test fun positionsMatchEphemeris() {
        for (r in refs) {
            val h = ours(r)
            val tol = if (r.name == "Moon") 0.35 else 0.3
            assertEquals("${r.name} alt @${r.ms}", r.alt, h.altDeg, tol)
            // Azimuth error grows near the zenith; compare on the sky (scaled by cos alt).
            val dAz = ((h.azDeg - r.az + 540) % 360) - 180
            assertTrue("${r.name} az @${r.ms}: ${h.azDeg} vs ${r.az}", abs(dAz) * cos(Math.toRadians(r.alt)) < tol)
        }
    }

    @Test fun planetMagnitudesArePlausible() {
        val t = 1797530400000L
        val venus = Sky.planet(Sky.Planet.VENUS, t).second
        val jupiter = Sky.planet(Sky.Planet.JUPITER, t).second
        val saturn = Sky.planet(Sky.Planet.SATURN, t).second
        assertTrue("venus $venus", venus in -5.0..-3.5)
        assertTrue("jupiter $jupiter", jupiter in -3.0..-1.5)
        assertTrue("saturn $saturn", saturn in -0.8..1.8)
    }

    @Test fun moonPhase() {
        // 2026-12-17 18:00 UTC: five days after new moon (9 Dec), a waxing crescent near first quarter.
        val (_, illum, waxing) = Sky.moon(1797530400000L)
        assertTrue(waxing)
        assertTrue("illum $illum", illum in 0.25..0.75)
    }

    @Test fun bodiesListSortedAndFiltered() {
        val stars = listOf(Sky.Star("Sirius", 101.28715, -16.71612, -1.44), Sky.Star("Faint", 10.0, 10.0, 5.5))
        val b = Sky.bodies(1797530400000L, lat, lon, stars, maxMag = 3.5, minAltDeg = -3.0)
        assertTrue(b.any { it.name == "Sirius" })
        assertFalse(b.any { it.name == "Faint" })
        assertTrue(b.any { it.kind == Sky.Kind.MOON })
        assertEquals(b.sortedBy { it.mag }, b)
        assertTrue(b.all { it.altDeg >= -3.0 })
    }

    @Test fun windowSideAndClock() {
        assertEquals("LEFT", Sky.windowSide(270.0, 0.0).second)
        assertEquals("RIGHT", Sky.windowSide(100.0, 10.0).second)
        assertEquals("AHEAD", Sky.windowSide(5.0, 350.0).second)
        assertEquals("BEHIND", Sky.windowSide(180.0, 0.0).second)
        assertEquals(9, Sky.clock(270.0)); assertEquals(3, Sky.clock(90.0)); assertEquals(12, Sky.clock(355.0))
    }

    @Test fun horizonDip() {
        assertEquals(3.36, Sky.horizonDipDeg(11_000.0), 0.05)
        assertEquals(0.0, Sky.horizonDipDeg(0.0), 1e-9)
    }

    @Test fun parsesBundledStarFormat() {
        val s = Sky.parseStars(sequenceOf("name,ra_deg,dec_deg,mag", "Sirius,101.28715,-16.71612,-1.44", "bad"))
        assertEquals(1, s.size); assertEquals("Sirius", s[0].name); assertNotNull(s[0].mag)
    }
}
