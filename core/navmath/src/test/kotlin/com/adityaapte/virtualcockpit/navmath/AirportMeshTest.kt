package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AirportMeshTest {
    @Test fun earClipSquareAndL() {
        val sq = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to -10.0, 0.0 to -10.0)
        assertEquals(6, assertNotNull(AirportMesh.earClip(sq)).size)
        val l = listOf(0.0 to 0.0, 20.0 to 0.0, 20.0 to -10.0, 10.0 to -10.0, 10.0 to -20.0, 0.0 to -20.0)
        assertEquals(12, assertNotNull(AirportMesh.earClip(l)).size)
        assertEquals(12, assertNotNull(AirportMesh.earClip(l.reversed())).size)
    }

    @Test fun designators() {
        assertEquals(725f, AirportMesh.designatorCode("07/25", 70.0))
        assertEquals(2507f, AirportMesh.designatorCode("07/25", 250.0))
        assertEquals((7 * 10000 + 927).toFloat(), AirportMesh.designatorCode("09L/27R", 91.0))
        assertEquals(725f, AirportMesh.designatorCode("07", 68.0))
        assertEquals(0f, AirportMesh.designatorCode(null, 0.0))
    }

    @Test fun buildsRunwayTaxiwayApronBuilding() {
        val lat = 13.0; val lon = 80.0
        val parts = listOf(
            AirportPart("runway", listOf(lat to lon, lat + 0.005 to lon + 0.02), false, 45.0, null, "07/25"),
            AirportPart("taxiway", listOf(lat - 0.001 to lon, lat - 0.001 to lon + 0.005, lat - 0.002 to lon + 0.006), false),
            AirportPart("apron", listOf(lat - 0.003 to lon, lat - 0.003 to lon + 0.002, lat - 0.004 to lon + 0.002, lat - 0.004 to lon, lat - 0.003 to lon), true),
            AirportPart("windsock", listOf(lat - 0.001 to lon + 0.01), false),
            AirportPart("terminal", listOf(lat - 0.005 to lon, lat - 0.005 to lon + 0.002, lat - 0.006 to lon + 0.002, lat - 0.006 to lon, lat - 0.005 to lon), true),
        )
        val b = AirportMesh.build(parts, lat, lon) { _, _ -> 16.0 }
        assertEquals(1, b.runways); assertEquals(1, b.buildings)
        assertEquals(1, b.props.count { it.id == "windsock" })
        assertTrue(b.flatVerts in 1 until b.vertexCount)
        assertEquals(0, b.verts.size % AirportMesh.STRIDE)
        assertTrue(b.lights.isNotEmpty())
        // Runway ~2.25 km: four PAPI units at each end, set 3.5 .. 2.5 deg, facing away from the runway end they serve.
        val papi = b.props.filter { it.id == "papi_unit" }
        assertEquals(8, papi.size)
        assertEquals(3.5, papi.maxOf { it.papiDeg }, 1e-9); assertEquals(2.5, papi.minOf { it.papiDeg }, 1e-9)
        // Pavement sits just above the ground; the roof at ground + default terminal height.
        assertTrue((0 until b.flatVerts).all { b.verts[it * AirportMesh.STRIDE + 1] in 16.2f..16.7f })
        val maxY = (0 until b.vertexCount).maxOf { b.verts[it * AirportMesh.STRIDE + 1] }
        assertEquals(34f, maxY, 0.01f)
        // Walls face outward: the south wall (first edge after CCW fix) has a normal pointing away from the centre.
        val s = AirportMesh.STRIDE
        for (i in b.flatVerts until b.vertexCount) if (b.verts[i * s + 10] == AirportMesh.K_WALL) {
            val cx = (0.001 * 111_320.0 * kotlin.math.cos(Math.toRadians(lat))); val cz = 0.0055 * 110_574.0
            val dx = b.verts[i * s] - cx; val dz = b.verts[i * s + 2] - cz
            assertTrue(dx * b.verts[i * s + 3] + dz * b.verts[i * s + 5] > 0, "wall normal points inward at vertex $i")
        }
    }
}
