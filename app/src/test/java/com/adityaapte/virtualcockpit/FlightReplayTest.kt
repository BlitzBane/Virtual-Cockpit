package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.navmath.FlightTrack
import com.adityaapte.virtualcockpit.navmath.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightReplayTest {
    /** A synthetic climb-cruise-descent at 1 Hz: 20 min climb to ~10,700 m, 30 min cruise, 20 min descent. */
    private fun flight(): List<TrackPoint> {
        val pts = ArrayList<TrackPoint>()
        val t0 = 1_700_000_000_000L
        for (s in 0 until 70 * 60) {
            val alt = when { s < 1200 -> s * 8.9; s < 3000 -> 10_680.0; else -> 10_680.0 - (s - 3000) * 8.9 }
            pts += TrackPoint(t0 + s * 1000L, 13.0 + s * 0.0005, 80.2 + s * 0.0004, alt, 230.0, 20.0, 5.0)
        }
        return pts
    }

    @Test fun decimateKeepsEndsAndBounds() {
        assertEquals(0, FlightReplay.decimate(0, 10).size)
        assertEquals(listOf(0), FlightReplay.decimate(1, 10).toList())
        val d = FlightReplay.decimate(10_000, 500)
        assertEquals(500, d.size); assertEquals(0, d.first()); assertEquals(9_999, d.last())
        assertTrue(d.toList().zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun indexAtFindsLastPointNotAfter() {
        val p = flight()
        assertEquals(0, FlightReplay.indexAt(p, 0))
        assertEquals(p.size - 1, FlightReplay.indexAt(p, Long.MAX_VALUE))
        assertEquals(60, FlightReplay.indexAt(p, p[60].utcMs + 400))
        assertEquals(0, FlightReplay.indexAt(emptyList(), 5))
    }

    @Test fun sustainedRatesMatchTheProfile() {
        val (up, down) = FlightReplay.sustainedRatesFpm(flight())!!
        // 8.9 m/s = 1,752 ft/min
        assertEquals(1752.0, up, 15.0); assertEquals(1752.0, down, 15.0)
        assertNull(FlightReplay.sustainedRatesFpm(flight().take(1)))
        assertNull(FlightReplay.sustainedRatesFpm(flight().map { it.copy(altM = null) }))
    }

    @Test fun cardStatsNeverInventValues() {
        val p = flight()
        val stats = FlightTrack.stats(p)
        val full = FlightReplay.cardStats(stats, FlightTrack.phases(p), p, touchdownG = "1.4", turbulenceMin = 2)
        val labels = full.map { it.label }
        assertTrue(labels.containsAll(listOf("DISTANCE", "MAX ALT", "MAX GS", "BEST CLIMB", "BEST DESCENT", "TOUCHDOWN", "TURBULENCE")))
        assertTrue(full.none { it.value.contains("—") || it.value.contains("null") })
        // No altitude, no speed, no stats: no tiles that would need them.
        val bare = p.take(30).map { it.copy(altM = null, speedMps = null) }
        val few = FlightReplay.cardStats(null, emptyList(), bare)
        assertTrue(few.isEmpty())
        assertTrue(FlightReplay.cardStats(null, emptyList(), emptyList()).isEmpty())
    }

    @Test fun sparklineAndProjectionStayInBounds() {
        val s = FlightReplay.sparkline(flight())
        assertTrue(s.size in 2..160)
        assertTrue(s.all { (x, y) -> x in 0f..1f && y in 0f..1f })
        assertTrue(FlightReplay.sparkline(flight().take(1)).isEmpty())
        val xy = FlightReplay.project(flight().map { it.lat to it.lon }, 960f, 560f, 40f)
        assertTrue(xy.all { (x, y) -> x in 39f..921f && y in 39f..521f })
        // One point (or all identical) must not divide by zero.
        val one = FlightReplay.project(listOf(13.0 to 80.0), 100f, 100f, 10f).single()
        assertTrue(one.first.isFinite() && one.second.isFinite())
    }

    @Test fun unwrapCrossesTheAntimeridian() {
        assertEquals(listOf(179.0, 181.0, 182.0), FlightReplay.unwrap(listOf(179.0, -179.0, -178.0)))
    }
}
