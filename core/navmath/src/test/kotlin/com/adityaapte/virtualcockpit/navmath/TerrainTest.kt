package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals

class TerrainTest {
    @Test fun samplesProfileMora() {
        val s = Terrain.samples(listOf(10.0 to 80.0, 11.0 to 80.0), stepNm = 10.0, offsetsNm = listOf(-5.0, 0.0, 5.0))
        assertEquals(8 * 3, s.size)                        // 60.04 NM -> 7 steps + start, 3 offsets each
        assertEquals(60.0, s.last().alongNm, 0.5)
        val right = s.first { it.offsetNm == 5.0 }
        assertEquals(80.0 + 5.0 / 60.0 / kotlin.math.cos(Math.toRadians(10.0)), right.lon, 0.01)
        val elev = s.map { if (it.offsetNm == 5.0) 3000.0 else 100.0 }
        val prof = Terrain.profile(s, elev)
        assertEquals(8, prof.size); assertEquals(3000.0, prof[0].second, 0.0)
        assertEquals(4000, Terrain.mora(3000.0)); assertEquals(8100, Terrain.mora(6050.0)); assertEquals(1000, Terrain.mora(-20.0))
        assertEquals(4000, Terrain.gridMora(s, elev)[10 to 80])
        assertEquals(Terrain.Taws.WARNING, Terrain.taws(9600.0, 10000.0))
        assertEquals(Terrain.Taws.CAUTION, Terrain.taws(8500.0, 10000.0))
        assertEquals(Terrain.Taws.NONE, Terrain.taws(5000.0, 10000.0))
    }
}
