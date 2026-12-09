package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FmsTest {
    @Test fun descentAndClimb() {
        assertEquals(120.0, Fms.todDistNm(35000.0, 1000.0, levelOffNm = 13.1), 1.0)  // ~107 NM + 13
        assertEquals(0.0, Fms.vdevFt(1000.0 + 40 * 318.0 + 1500.0, 50.0, 1000.0), 1.0)
        assertTrue(Fms.vdevFt(35000.0, 50.0, 0.0) > 15000)
        assertEquals(30.0, Fms.tocDistNm(25000.0, 35000.0, 2000.0, 360.0)!!, 0.01)
        assertNull(Fms.tocDistNm(35000.0, 35000.0, 0.0, 450.0))
    }

    @Test fun isaTasMach() {
        assertEquals(-54.3, Fms.isaTempC(35000.0), 0.1)
        assertEquals(661.5, Fms.speedOfSoundKt(15.0), 0.5)
        assertEquals(0.78, Fms.mach(450.0, -54.0), 0.01)
        // 450 kt GS east with 50 kt headwind from the east -> TAS 500, heading 090.
        val (tas, hdg) = Fms.airVector(450.0, 90.0, 90.0, 50.0)
        assertEquals(500.0, tas, 1e-6); assertEquals(90.0, hdg, 1e-6)
        val w = assertNotNull(Fms.interpolate(listOf(Triple(300, 270.0 to 40.0, -40.0), Triple(340, 270.0 to 80.0, -50.0)), 320))
        assertEquals(270.0, w.first, 1e-6); assertEquals(60.0, w.second, 1e-6); assertEquals(-45.0, w.third, 1e-6)
        assertEquals(600.0, Fms.etpFromANm(1000.0, 500.0, 750.0), 1e-9)
    }

    @Test fun sun() {
        // Chennai, 21 Jun 2026 06:30 UTC = noon local: high sun. 18:30 UTC: night.
        val noon = java.time.Instant.parse("2026-06-21T06:30:00Z").toEpochMilli()
        assertTrue(Fms.sunElevationDeg(noon, 13.0, 80.2) > 75)
        assertTrue(Fms.sunElevationDeg(noon + 12 * 3_600_000L, 13.0, 80.2) < -45)
        // Sunrise at FL350 comes earlier than on the ground.
        val night = java.time.Instant.parse("2026-12-12T22:00:00Z").toEpochMilli()
        val ground = Fms.nextSunEvent(night, 13.0, 80.2, 0.0)!!
        val high = Fms.nextSunEvent(night, 13.0, 80.2, 35000.0)!!
        assertTrue(ground.second && high.second)
        assertTrue(ground.first - high.first in 8 * 60_000L..25 * 60_000L, "dip advance ${(ground.first - high.first) / 60000} min")
        assertEquals(3.03, Fms.horizonDipDeg(35000.0), 0.05)
    }

    @Test fun terminator() {
        val t = java.time.Instant.parse("2026-12-21T12:00:00Z").toEpochMilli()
        val (dec, lon) = Fms.subsolar(t)
        assertEquals(-23.4, dec, 0.1); assertEquals(0.0, lon, 1.5)   // noon UTC near Greenwich
        val poly = Fms.nightPolygon(t)
        assertEquals(85.0, poly[poly.size - 2].second, 0.0)          // northern winter: north pole dark
    }
}
