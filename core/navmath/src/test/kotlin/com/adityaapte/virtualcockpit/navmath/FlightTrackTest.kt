package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FlightTrackTest {
    private fun fix(t: Long, prov: String, lat: Double, lon: Double, msl: String, spd: String) =
        "FIX,$t,${1_700_000_000_000 + t},$prov,$lat,$lon,10.0,$msl,5.0,3.0,$spd,0.5,10.0,1.0"

    @Test
    fun prefersGnssAndThins() {
        val lines = sequenceOf(
            "EVT,0,start,manual",
            fix(0, "fused", 13.0, 80.0, "", ""),
            fix(0, "gps", 13.0, 80.0, "50.0", "0.0"),
            fix(500, "gps", 13.0, 80.0, "50.0", "0.0"),   // thinned (under 1 s)
            fix(1000, "gps", 13.01, 80.0, "", "30.0"),    // no MSL: falls back to ellipsoid 10 m
            "NAV,1000,GPS,1,2"
        )
        val pts = FlightTrack.parse(lines)
        assertEquals(2, pts.size)
        assertEquals(50.0, pts[0].altM)
        assertEquals(10.0, pts[1].altM)
    }

    @Test
    fun statsTakeoffLandingAndGaps() {
        val lines = sequenceOf(
            fix(0, "gps", 13.00, 80.0, "50", "5"),
            fix(1000, "gps", 13.01, 80.0, "60", "40"),      // 78 kt: takeoff
            fix(2000, "gps", 13.10, 80.0, "3000", "230"),
            fix(60000, "gps", 13.20, 80.0, "10000", "230"),  // 58 s gap
            fix(61000, "gps", 13.21, 80.0, "100", "30"),     // 58 kt: last airborne
            fix(62000, "gps", 13.215, 80.0, "50", "5")
        )
        val s = assertNotNull(FlightTrack.stats(FlightTrack.parse(lines)))
        assertEquals(1, s.gapCount)
        assertEquals(58, s.longestGapS)
        assertEquals(1_700_000_001_000, s.takeoffUtcMs)
        assertEquals(1_700_000_061_000, s.landingUtcMs)
        assertEquals(10000 * M_TO_FT, s.maxAltFt!!, 0.1)
        assertEquals(0.215 * 60, s.distanceNm, 0.2)
    }

    @Test
    fun exportsAreWellFormed() {
        val pts = FlightTrack.parse(sequenceOf(fix(0, "gps", 13.0, 80.0, "50", "0"), fix(1000, "gps", 13.1, 80.1, "60", "10")))
        val gpx = FlightTrack.toGpx(pts, "MAA <-> IXC")
        assertTrue(gpx.contains("<trkpt lat=\"13.0000000\" lon=\"80.0000000\"><ele>50.0</ele>"))
        assertTrue(gpx.contains("MAA &lt;-&gt; IXC"))
        val kml = FlightTrack.toKml(pts, "x")
        assertTrue(kml.contains("80.1000000,13.1000000,60.0"))
    }

    @Test
    fun phasesOfASimpleFlight() {
        val pts = ArrayList<TrackPoint>()
        var t = 0L
        fun add(n: Int, kt: Double, ftPerMin: Double, startFt: Double): Double {
            var a = startFt
            repeat(n) { pts += TrackPoint(t, 13.0 + t / 1e8, 80.0, a * 0.3048, kt / MPS_TO_KT, 0.0, 5.0); t += 10_000; a += ftPerMin / 6 }
            return a
        }
        var a = add(60, 10.0, 0.0, 50.0)          // 10 min taxi
        a = add(120, 300.0, 1800.0, a)             // 20 min climb
        a = add(360, 450.0, 0.0, a)                // 60 min cruise
        a = add(120, 300.0, -1800.0, a)            // 20 min descent
        add(30, 10.0, 0.0, 50.0)                   // taxi in
        val ph = FlightTrack.phases(pts).map { it.phase }
        kotlin.test.assertEquals(listOf(FlightTrack.Phase.TAXI, FlightTrack.Phase.TAKEOFF, FlightTrack.Phase.CLIMB, FlightTrack.Phase.CRUISE,
            FlightTrack.Phase.DESCENT, FlightTrack.Phase.LANDING, FlightTrack.Phase.TAXI), ph)
        val cruise = FlightTrack.phases(pts).first { it.phase == FlightTrack.Phase.CRUISE }
        kotlin.test.assertTrue(cruise.durationS in 3300..3700, "cruise ${cruise.durationS}")
        kotlin.test.assertTrue((cruise.altFt ?: 0.0) > 35000)
    }
}
