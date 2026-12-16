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

    @Test fun papiOnThreeDegreesShowsTwoRedTwoWhite() {
        val lat = 13.0; val lon = 80.0
        // 3 km runway due east (first end west), flat 16 m field: PAPI abeam 400 m for the landing towards east.
        val rw = AirportPart("runway", listOf(lat to lon, lat to lon + 3000.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))), false, 45.0, null, "09/27")
        val b = AirportMesh.build(listOf(rw), lat, lon) { _, _ -> 16.0 }
        val west = b.props.filter { it.papiDeg > 0 && it.fx < 0 }   // units facing the approach from the west
        assertEquals(4, west.size)
        assertTrue(west.all { kotlin.math.abs(it.x - 400.0) < 1.0 && it.z < 0 }, "left of an eastbound landing = north = -z")
        fun lamps(dist: Double, deg: Double): List<Boolean?> {
            val ex = 400.0 - dist
            val ey = 16.5 + dist * kotlin.math.tan(Math.toRadians(deg))
            return west.sortedByDescending { it.papiDeg }.map { AirportMesh.papiWhite(it, ex, ey, 0.0) }
        }
        assertEquals(listOf(false, false, true, true), lamps(3704.0, 3.0))   // on path at 2 NM
        assertEquals(listOf(false, false, true, true), lamps(800.0, 3.0))    // short final
        assertEquals(listOf(true, true, true, true), lamps(3000.0, 4.0))     // high
        assertEquals(listOf(false, false, false, false), lamps(3000.0, 2.0)) // low
        assertEquals(null, AirportMesh.papiWhite(west[0], 1000.0, 100.0, 0.0)) // behind the units
    }
    @Test fun glideRefFliesTwoRedTwoWhiteToThePapi() {
        val lat = 13.0; val lon = 80.0
        val rw = AirportPart("runway", listOf(lat to lon, lat to lon + 3000.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))), false, 45.0, null, "09/27")
        // Sloping field: the PAPI ground differs from the threshold, as on the Fold (build 253 read 3.39 deg).
        val b = AirportMesh.build(listOf(rw), lat, lon) { _, lo -> 16.0 + (lo - lon) * 2000.0 }
        val west = b.props.filter { it.papiDeg > 0 && it.fx < 0 }.sortedByDescending { it.papiDeg }
        for (dist in listOf(11_000.0, 3704.0, 1294.0, 960.0, 300.0, 100.0)) {
            val ex = 400.0 - dist
            val ref = AirportMesh.glideRefAltM(b.props, ex, 0.0)
            assertTrue(ref != null, "lined up at $dist m")
            val lamps = west.map { AirportMesh.papiWhite(it, ex, ref!! + 4.0, 0.0) }
            assertEquals(listOf(false, false, true, true), lamps, "2R/2W at $dist m")
        }
        assertEquals(null, AirportMesh.glideRefAltM(b.props, -3000.0, 2000.0), "2 km abeam: not lined up")
    }
}
