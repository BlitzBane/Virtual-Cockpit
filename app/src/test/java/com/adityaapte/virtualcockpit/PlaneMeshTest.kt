package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PlaneMeshTest {
    private fun check(m: FloatArray, label: String) {
        assertTrue("$label empty", m.isNotEmpty())
        assertEquals("$label stride", 0, m.size % 27)
        assertTrue("$label finite", m.all { it.isFinite() })
        var vol = 0.0; var agree = 0; var faces = 0
        var i = 0
        while (i < m.size) {
            val a = DoubleArray(3) { m[i + it].toDouble() }
            val b = DoubleArray(3) { m[i + 9 + it].toDouble() }
            val c = DoubleArray(3) { m[i + 18 + it].toDouble() }
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val fx = uy * vz - uz * vy; val fy = uz * vx - ux * vz; val fz = ux * vy - uy * vx
            vol += a[0] * (b[1] * c[2] - b[2] * c[1]) - a[1] * (b[0] * c[2] - b[2] * c[0]) + a[2] * (b[0] * c[1] - b[1] * c[0])
            val area = sqrt(fx * fx + fy * fy + fz * fz)
            if (area > 1e-6) {
                faces++
                val n = DoubleArray(3) { k -> (m[i + 6 + k] + m[i + 15 + k] + m[i + 24 + k]).toDouble() }
                if (fx * n[0] + fy * n[1] + fz * n[2] > 0) agree++
            }
            for (k in 0..2) {
                val o = i + k * 9 + 6
                val len = sqrt((m[o] * m[o] + m[o + 1] * m[o + 1] + m[o + 2] * m[o + 2]).toDouble())
                assertTrue("$label normal length $len", abs(len - 1.0) < 1e-3)
            }
            i += 27
        }
        // Outward CCW winding overall (closed parts): positive enclosed volume.
        assertTrue("$label volume $vol", vol > 0)
        // Winding agrees with the shading normals, so back-face culling keeps the visible side.
        assertTrue("$label winding/normal agreement ${agree.toDouble() / faces}", agree.toDouble() / faces > 0.97)
    }

    @Test fun everyClassBuildsAWatertightOutwardMesh() {
        for (s in SpotView.Shape.entries) for (gear in listOf(false, true)) check(PlaneMesh.build(s, gear), "$s gear=$gear")
    }

    @Test fun gearAddsGeometryAndLightsSitOnTheWingtips() {
        for (s in SpotView.Shape.entries) {
            assertTrue(PlaneMesh.build(s, true).size > PlaneMesh.build(s, false).size)
            val l = PlaneMesh.lights(s)
            assertTrue(l.navLeft[0] < 0 && l.navRight[0] > 0)
            assertEquals(l.span / 2, l.navRight[0], 0.01f)
            assertTrue(l.exhausts.isNotEmpty())
        }
    }

    @Test fun objParserReadsFacesNormalsAndPaint() {
        val obj = """
            v 0 0 0
            v 1 0 0
            v 0 1 0
            v 1 1 0
            vn 0 0 1
            usemtl tail
            f 1//1 2//1 4//1 3//1
        """.trimIndent()
        val m = AircraftModels.parseObj(obj)
        assertEquals(2 * 3 * 9, m.size)                    // quad -> 2 triangles
        assertEquals(0.14f, m[3], 1e-6f)                  // tail paint
        assertEquals(1f, m[8], 1e-6f)                     // normal z from vn
    }
}
