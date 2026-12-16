package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegionsTest {
    private fun box(id: String, w: Double, s: Double, e: Double, n: Double) =
        Region(id, id, listOf(listOf(doubleArrayOf(w, s, e, s, e, n, w, n, w, s))))

    @Test fun containsAndCrossings() {
        val a = box("AAAA", 70.0, 10.0, 80.0, 20.0); val b = box("BBBB", 80.0, 10.0, 90.0, 20.0)
        val inner = box("CCCC", 72.0, 12.0, 74.0, 14.0)
        assertEquals("AAAA", Regions.at(listOf(a, b), 15.0, 75.0)?.id)
        assertEquals("CCCC", Regions.at(listOf(a, b, inner), 13.0, 73.0)?.id)
        assertNull(Regions.at(listOf(a, b), 25.0, 75.0))
        val c = Regions.crossings(listOf(a, b), listOf(15.0 to 75.0, 15.0 to 85.0))
        assertEquals(1, c.size)
        assertEquals("BBBB", c[0].to?.id)
        assertEquals(80.0, c[0].lon, 0.02)
        assertTrue(kotlin.math.abs(c[0].alongNm - distanceNm(15.0, 75.0, 15.0, 80.0)) < 2.0)
    }

    @Test fun holeBetweenFirsIsNotARow() {
        // AAAA, then 4 degrees with no polygon (VAT-Spy hole), then BBBB: one crossing A -> B.
        val a = box("AAAA", 70.0, 10.0, 80.0, 20.0); val b = box("BBBB", 84.0, 10.0, 94.0, 20.0)
        val c = Regions.crossings(listOf(a, b), listOf(15.0 to 75.0, 15.0 to 90.0))
        assertEquals(listOf("BBBB"), c.map { it.to?.id })
        assertEquals(80.0, c[0].lon, 0.05)
        // A long gap (> 600 NM) stays "no FIR".
        val far = box("DDDD", 100.0, 10.0, 110.0, 20.0)
        assertEquals(listOf(null, "DDDD"), Regions.crossings(listOf(a, far), listOf(15.0 to 75.0, 15.0 to 105.0)).map { it.to?.id })
    }
}
