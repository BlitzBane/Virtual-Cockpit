package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WeatherTest {
    @Test fun splitsMetarsAndTafs() {
        val metars = """
            METAR VOMM 090530Z 27006KT 4000 HZ SCT020 29/24 Q1010 NOSIG
            METAR VOMM 090500Z 27005KT 4000 HZ SCT020 28/24 Q1010 NOSIG
            VICG 090530Z 00000KT 1500 BR NSC 12/09 Q1018 NOSIG
        """.trimIndent()
        val m = Weather.latestByStation(metars, listOf("VOMM", "VICG"))
        assertTrue(m["VOMM"]!!.contains("090530Z"))
        assertTrue(m["VICG"]!!.startsWith("VICG 090530Z"))
        val tafs = "TAF VOMM 090500Z 0906/1012 27008KT 5000 HZ SCT020\n  BECMG 0912/0914 VRB03KT\n\nTAF VICG 090500Z 0906/1006 00000KT 0800 FG"
        val t = Weather.latestByStation(tafs, listOf("VOMM", "VICG"))
        assertEquals("TAF VOMM 090500Z 0906/1012 27008KT 5000 HZ SCT020 BECMG 0912/0914 VRB03KT", t["VOMM"])
        assertTrue(t["VICG"]!!.endsWith("0800 FG"))
    }

    @Test fun windHelpers() {
        assertEquals(80.0, Weather.tailwindKt(270.0, 80.0, 90.0), 1e-6)   // wind from west, flying east
        assertEquals(-50.0, Weather.tailwindKt(360.0, 50.0, 360.0), 1e-6) // headwind
        assertEquals("270/85", Weather.formatWind(268.0, 85.4))
        assertEquals("360/5", Weather.formatWind(2.0, 5.0))
        assertEquals(1, Weather.nearestHour(listOf(0L, 3_600_000L, 7_200_000L), 4_000_000L))
        assertEquals(340, Weather.flightLevel(250))
    }
}
