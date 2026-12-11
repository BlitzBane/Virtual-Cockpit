package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.DirectToPlan
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.flightdata.NavSource
import com.adityaapte.virtualcockpit.flightdata.Waypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Locks the behaviour moved out of AppRoot into RouteController (zero-regression guard). */
class RouteControllerTest {
    private val maa = Waypoint("VOMM", "Chennai", 12.99, 80.17)
    private val bom = Waypoint("VABB", "Mumbai", 19.09, 72.87)

    @Test fun waypointRoundTripsAndStripsSeparator() {
        val w = Waypoint("VOMM", "Chennai | Intl", 12.99, 80.17)
        val back = decodeWp(encodeWp(w))!!
        assertEquals("VOMM", back.ident); assertEquals("Chennai   Intl", back.name)
        assertEquals(12.99, back.lat, 0.0); assertEquals(80.17, back.lon, 0.0)
        assertNull(encodeWp(null)); assertNull(decodeWp("a|b|c")); assertNull(decodeWp("a|b|x|1"))
    }

    @Test fun directRouteRejoinResetsLeg() {
        val r = rejoin(DirectToPlan(), DirectToPlan(from = maa, to = bom, leg = 3), NavData())
        assertEquals(0, r.leg)
    }

    @Test fun editsDropToHdgAndClearAirways() {
        val rc = RouteController(DirectToPlan(from = maa, to = bom, isActive = true, leg = 2), NavSource.GPS)
        rc.setTo(Waypoint("VOBL", "Bengaluru", 13.2, 77.7))
        assertEquals("VOBL", rc.directTo.to!!.ident); assertFalse(rc.directTo.isActive)
        assertEquals(0, rc.directTo.leg); assertEquals(NavSource.HDG, rc.navSource)
    }

    @Test fun activateNearDepartureKeepsPlannedFromAndClearResets() {
        val rc = RouteController(DirectToPlan(from = maa, to = bom), NavSource.HDG)
        rc.activateGps(NavData(lat = 13.0, lon = 80.2))
        assertTrue(rc.directTo.isActive); assertEquals("VOMM", rc.directTo.from!!.ident)
        assertEquals(NavSource.GPS, rc.navSource)
        rc.useHdg(); assertFalse(rc.directTo.isActive); assertEquals(NavSource.HDG, rc.navSource)
        rc.activateGps(NavData(lat = 16.0, lon = 76.0)); assertEquals("POS", rc.directTo.from!!.ident)
        rc.clearPlan(); assertEquals(DirectToPlan(), rc.directTo)
    }
}
