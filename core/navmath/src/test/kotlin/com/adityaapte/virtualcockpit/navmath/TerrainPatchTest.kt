package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerrainPatchTest {
    private val step = 1.0 / 3600
    /** 101 x 101 posts at 1" round 13 N 80 E: a 1 % slope east, with a 30 m "terminal" next to the runway. */
    private fun grid(): HeightGrid {
        val n = 101; val north = 13.0 + 50 * step; val west = 80.0 - 50 * step
        val h = FloatArray(n * n) { i -> val c = i % n; (10.0 + c * 0.3).toFloat() }
        for (r in 40..44) for (c in 72..76) h[r * n + c] += 30f
        return HeightGrid(north, west, step, n, h)
    }
    private val runway = TerrainPatch.Paved(listOf(listOf(13.0 to 80.0 - 40 * step, 13.0 to 80.0 + 40 * step) to 30.0),
        listOf(listOf(13.0 + 6 * step to 80.0 + 20 * step, 13.0 + 6 * step to 80.0 + 28 * step,
            13.0 + 12 * step to 80.0 + 28 * step, 13.0 + 12 * step to 80.0 + 20 * step)))

    @Test fun planeIgnoresBuildingsAndFlattens() {
        val g = grid()
        val f = TerrainPatch.PavedField(runway, 13.0, 80.0, 400.0)
        val p = TerrainPatch.fitPlane(g, f, 13.0, 80.0)
        assertNotNull(p); p!!
        // 0.3 m per 1" post east (~30 m): about 1 % slope; the terminal does not lift the plane.
        assertEquals(10.0 + 50 * 0.3, p.at(13.0, 80.0), 0.5)
        TerrainPatch.flatten(g, f, p)
        val onRwy = g.meshHeight(13.0, 80.0 + 20 * step)!!
        assertEquals(p.at(13.0, 80.0 + 20 * step), onRwy, 0.01)
        // Far from the pavement the terrain is untouched.
        assertEquals(10.0 + 5 * 0.3, g.meshHeight(13.0 + 45 * step, 80.0 - 45 * step)!!, 0.01)
    }

    @Test fun holeDropsInnerSquaresOnly() {
        val n = 11
        val all = TerrainPatch.indices(n, 10.0, 0.0, 1.0, null)
        assertEquals(10 * 10 * 6, all.size)
        val holed = TerrainPatch.indices(n, 10.0, 0.0, 1.0) { la, lo -> la in 3.0..7.0 && lo in 3.0..7.0 }
        assertEquals((100 - 16) * 6, holed.size)
    }

    @Test fun edgeMeetsOuterSurface() {
        val g = grid()
        TerrainPatch.blendEdge(g, 10) { _, _ -> 100.0 }
        assertEquals(100.0, g.h[0].toDouble(), 1e-3)
        assertTrue(g.h[50 * g.n + 50] < 50f)
    }
}
