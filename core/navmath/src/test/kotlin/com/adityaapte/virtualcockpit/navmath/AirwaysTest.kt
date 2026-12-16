package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AirwaysTest {
    // Synthetic ENR 4.4 text (made-up names): a north-south airway Z1 and an east-west Z2.
    private val text = """
        AIP INDIA ENR 4.4 - 1
        Name-code designator Coordinates ATS route
        AAAAA 100000N 0800000E Z1
        CCCCC 140000N 0800000E Z1, Z2,
        Z9
        BBBBB 120000N 0800000E Z1
        DDDDD 160000N 0800000E Z1
        EEEEE 140000N 0820000E Z2
        FFFFF 140000N 0780000E Z2
        01 DEC 2026 AIRAC AMDT 10-26
    """.trimIndent()

    @Test fun parsesRowsAndWrappedRoutes() {
        val pts = Enr44Parser.parse(text)
        assertEquals(6, pts.size)
        val c = pts.first { it.ident == "CCCCC" }
        assertEquals(setOf("Z1", "Z2", "Z9"), c.airways)
        assertEquals(14.0, c.lat, 1e-9); assertEquals(80.0, c.lon, 1e-9)
    }

    @Test fun ordersAirwaysAndRoutes() {
        val net = AirwayNetwork(Enr44Parser.parse(text), navaids = listOf(RoutePoint("NAV", 13.0, 80.01, emptySet())))
        assertEquals(listOf("AAAAA", "BBBBB", "NAV", "CCCCC", "DDDDD"), net.airways["Z1"]!!.let { if (it.first() == "AAAAA") it else it.reversed() })
        // From near AAAAA (south) to east of EEEEE: Z1 north then Z2 east.
        val r = assertNotNull(net.route(9.5, 80.0, 14.2, 82.8))
        assertEquals(listOf("AAAAA", "BBBBB", "NAV", "CCCCC", "EEEEE"), r.map { it.ident })
        assertEquals("DCT AAAAA Z1 CCCCC Z2 EEEEE DCT", AirwayNetwork.routeString(r))
        // Too short for an airway route.
        assertNull(net.route(10.0, 80.0, 10.5, 80.0))
    }

    @Test fun legSequencing() {
        val pts = listOf(10.0 to 80.0, 11.0 to 80.0, 12.0 to 80.0)
        assertEquals(0, RouteLegs.advance(pts, 0, 10.5, 80.0))
        assertEquals(1, RouteLegs.advance(pts, 0, 10.99, 80.0))
        assertEquals(1, RouteLegs.advance(pts, 0, 11.2, 80.05))
        assertEquals(1, RouteLegs.advance(pts, 1, 11.99, 80.0))   // never past the last leg
        assertEquals(1, RouteLegs.nearest(pts, 11.5, 80.1).first)
        assertTrue(RouteLegs.nearest(pts, 11.5, 80.1).second < 7.0)
    }
}
