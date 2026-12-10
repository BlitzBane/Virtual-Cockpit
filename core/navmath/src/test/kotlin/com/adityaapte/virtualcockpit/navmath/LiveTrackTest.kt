package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LiveTrackTest {
    // Shape of an adsb.lol /v2/hex response (readsb v2 JSON), Mode S EHS fields included.
    private val body = """
        {"ac":[{"hex":"800c1b","type":"adsb_icao","flight":"IGO2098 ","r":"VT-IJK","t":"A20N","desc":"AIRBUS A-320neo",
        "alt_baro":35000,"alt_geom":35825,"gs":452.3,"ias":268,"tas":462,"mach":0.788,"wd":265,"ws":38,"oat":-48,"tat":-21,
        "track":25.4,"track_rate":0.0,"roll":-0.4,"mag_heading":28.1,"true_heading":27.2,"baro_rate":0,"geom_rate":-32,
        "squawk":"4127","emergency":"none","category":"A3","nav_qnh":1013.6,"nav_altitude_mcp":35008,"nav_heading":28.1,
        "nav_modes":["autopilot","althold","lnav","tcas"],"lat":19.512345,"lon":78.123456,"nic":8,"rc":186,"seen_pos":0.6,
        "version":2,"messages":12345,"seen":0.1,"rssi":-20.1},
        {"hex":"~2a1b3c","alt_baro":"ground","gs":3,"lat":12.99,"lon":80.17,"seen_pos":2}],
        "msg":"No error","now":1765350000123,"total":2,"ctime":1765350000123,"ptime":2}
    """.trimIndent()

    @Test fun parsesReadsbV2() {
        val l = AdsbJson.parse(body, receivedS = 100.0)
        assertEquals(2, l.size)
        val a = l[0]
        assertEquals("800c1b", a.hex); assertEquals("IGO2098", a.callsign); assertEquals("VT-IJK", a.reg); assertEquals("A20N", a.type)
        assertEquals(268.0, a.iasKt); assertEquals(0.788, a.mach); assertEquals(35008.0, a.selectedAltFt)
        assertEquals(setOf("autopilot", "althold", "lnav", "tcas"), a.navModes)
        assertEquals(-0.4, a.rollDeg); assertEquals(null, a.emergency); assertEquals(99.4, a.positionS, 1e-9)
        // STD set above the transition: altimeter = pressure altitude (+ 0.35 hPa * 27 ft).
        assertEquals(35009.0, a.indicatedAltFt!!, 1.0)
        assertTrue(l[1].onGround)
        assertTrue("nav_modes" in a.raw)
    }

    @Test fun badJsonIsEmpty() {
        assertTrue(AdsbJson.parse("<html>429</html>", 0.0).isEmpty())
        assertTrue(AdsbJson.parse("{\"ac\":[]}", 0.0).isEmpty())
    }

    @Test fun deadReckonsAlongTrack() {
        val t = LiveTracker()
        val f = LiveFix(hex = "abc", lat = 0.0, lon = 0.0, receivedS = 0.0, gsKt = 360.0, trackDeg = 90.0, altBaroFt = 10_000.0, baroRateFpm = 1200.0)
        t.onFix(f, 0.0)
        val s = assertNotNull(t.state(10.0))
        // 360 kt = 1 NM per 10 s, due east along the equator.
        assertEquals(1.0 / 60.0, s.lon, 1e-4)
        assertEquals(10_200.0, s.altFt!!, 1.0)
        assertEquals(10.0, s.ageS, 1e-9)
        assertFalse(s.rollMeasured)
        assertTrue(s.pitchDeg > 2.5) // climbing: flight-path angle above the body angle
    }

    @Test fun derivedBankForRateOneTurn() {
        val t = LiveTracker()
        t.onFix(LiveFix(hex = "abc", lat = 0.0, lon = 0.0, receivedS = 0.0, gsKt = 250.0, trackDeg = 0.0, trackRateDps = 3.0, altBaroFt = 5000.0), 0.0)
        val s = assertNotNull(t.state(0.0))
        // Rate one at 250 kt: about 33 deg of bank.
        assertEquals(33.0, s.rollDeg, 2.0)
        assertEquals(6.0, t.state(2.0)!!.trackDeg!!, 0.1)
    }

    @Test fun measuredRollWins() {
        val t = LiveTracker()
        t.onFix(LiveFix(hex = "abc", lat = 0.0, lon = 0.0, receivedS = 0.0, gsKt = 250.0, trackDeg = 0.0, trackRateDps = 3.0, rollDeg = 20.0), 0.0)
        val s = t.state(0.0)!!
        assertTrue(s.rollMeasured); assertEquals(20.0, s.rollDeg, 1e-9)
    }

    @Test fun newReportBlendsInsteadOfJumping() {
        val t = LiveTracker(blendS = 1.5)
        t.onFix(LiveFix(hex = "abc", lat = 0.0, lon = 0.0, receivedS = 0.0, gsKt = 360.0, trackDeg = 90.0), 0.0)
        val before = t.state(10.0)!!.lon
        // The real aircraft was slower: the new report is 0.1 NM behind the prediction.
        t.onFix(LiveFix(hex = "abc", lat = 0.0, lon = before - 0.1 / 60, receivedS = 10.0, gsKt = 360.0, trackDeg = 90.0), 10.0)
        assertEquals(before, t.state(10.0)!!.lon, 1e-6)          // no jump at the moment it arrives
        val later = t.state(16.0)!!.lon
        assertEquals(before - 0.1 / 60 + 0.6 / 60, later, 0.003) // converged after ~4 time constants
    }

    @Test fun staleAndLost() {
        val t = LiveTracker()
        t.onFix(LiveFix(hex = "abc", lat = 0.0, lon = 0.0, receivedS = 0.0, gsKt = 300.0, trackDeg = 0.0), 0.0)
        assertFalse(t.state(10.0)!!.stale)
        assertFalse(t.state(75.0)!!.stale)
        assertTrue(t.state(100.0)!!.stale)
        assertTrue(t.state(700.0)!!.lost)
    }

    @Test fun pollingFitsTheFreeTier() {
        assertEquals(10.0, LivePolicy.intervalS(5000.0, 1500.0, false, 1.0, hasKey = false))
        assertEquals(30.0, LivePolicy.intervalS(37000.0, 0.0, false, 1.0, hasKey = false))
        assertEquals(15.0, LivePolicy.intervalS(37000.0, 0.0, false, 1.0, hasKey = true))
        assertEquals(60.0, LivePolicy.intervalS(37000.0, 0.0, false, 120.0, hasKey = false))
        // A 2 h 15 min flight stays inside 500 requests a day.
        assertTrue(LivePolicy.budget(135.0) < 500)
    }

    @Test fun descentDeadReckoningStopsAtTheGround() {
        val t = LiveTracker()
        t.floorFt = 52.0   // VOMM area terrain
        // Last airborne report: 50 ft... no: 300 ft, -700 fpm, 116 kt (IGO1CR on short final).
        t.onFix(LiveFix(hex = "a", lat = 12.99, lon = 80.15, receivedS = 0.0, gsKt = 116.0, trackDeg = 70.0,
            altBaroFt = 300.0, baroRateFpm = -700.0), 0.0)
        assertEquals(300.0 - 700.0 * 10 / 60, t.state(10.0)!!.altFt!!, 1e-6)
        assertEquals(52.0, t.state(40.0)!!.altFt!!, 1e-6)      // would be -167 ft without the floor
        assertEquals(52.0, t.state(60.0)!!.altFt!!, 1e-6)
        // A report already below the floor (baro at 1013 hPa, QNH > 1013) is shown as reported, not raised.
        t.onFix(LiveFix(hex = "a", lat = 12.99, lon = 80.16, receivedS = 61.0, gsKt = 110.0, trackDeg = 70.0,
            altBaroFt = -30.0, baroRateFpm = -300.0), 61.0)
        assertEquals(-30.0, t.state(80.0)!!.altFt!!, 1e-6)
        // First ground report: on the ground at once, altitude = floor when no altitude is sent.
        t.onFix(LiveFix(hex = "a", lat = 12.99, lon = 80.17, receivedS = 82.0, gsKt = 16.5, trackDeg = 250.0,
            onGround = true), 82.0)
        val g = t.state(82.1)!!
        assertTrue(g.onGround)
        assertEquals(52.0, g.altFt!!, 1e-6)
        assertEquals(12.99, g.lat, 1e-4)
    }
}
