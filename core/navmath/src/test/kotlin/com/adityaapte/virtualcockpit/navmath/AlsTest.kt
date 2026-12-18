package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlsTest {
    // A 3,300 m north-south runway at the origin (first point south, landing north from end 0).
    private val rwy = AirportPart("runway", listOf(0.0 to 0.0, 0.03 to 0.0), false, 45.0, null, "36/18")
    private val als = mapOf("icao_cat_2_3" to listOf(AirportMesh.AlsLight(-300.0, 0.0, 0.0, 0, false), AirportMesh.AlsLight(-300.0, 10.0, 0.0, 1, false)))

    @Test fun pickedBySizeAndRegion() {
        assertEquals("icao_cat_2_3", AirportMesh.alsFor(3000.0, false))
        assertEquals("malsr", AirportMesh.alsFor(2000.0, true))
        assertEquals(null, AirportMesh.alsFor(900.0, false))
    }

    @Test fun lightsSitBeforeEachThresholdOnTheRightSide() {
        val base = AirportMesh.build(listOf(rwy), 0.0, 0.0) { _, _ -> 0.0 }.lights.size
        val b = AirportMesh.build(listOf(rwy), 0.0, 0.0, als) { _, _ -> 0.0 }
        val extra = b.lights.copyOfRange(base, b.lights.size)
        assertEquals(4 * 8, extra.size)
        // End 0 (threshold at z = 0, landing north = -z): 300 m before it is +z; the red light is right of final = east (+x).
        assertEquals(300.0, extra[2].toDouble(), 1.0); assertEquals(0.0, extra[0].toDouble(), 0.1)
        assertEquals(10.0, extra[8].toDouble(), 0.1); assertTrue(extra[12] < 0.5f)   // red: g low
        // End 1: south of nothing, i.e. 300 m north of the far threshold, and its right is west.
        assertTrue(extra[16 + 2] < -2900f); assertEquals(-10.0, extra[24].toDouble(), 0.1)
    }

    @Test fun standsGetPropsFacingTheTerminal() {
        // A terminal ~100 m north of a parking position: the stop board sits ahead (north, -z), the cart aft (+z).
        val term = AirportPart("terminal", listOf(0.0009 to -0.0002, 0.0009 to 0.0002, 0.0011 to 0.0002, 0.0011 to -0.0002, 0.0009 to -0.0002), true, null, null, null)
        val stand = AirportPart("parking_position", listOf(0.0 to 0.0), false, null, null, "12")
        val props = AirportMesh.build(listOf(term, stand), 0.0, 0.0) { _, _ -> 0.0 }.props
        val board = props.first { it.id == "stand_stop_board" }; val cart = props.first { it.id == "baggage_cart" }
        assertTrue(board.z < -9 && cart.z > 19)
        assertEquals(3, props.count { it.id == "cone" }); assertEquals(6, props.count { it.id.startsWith("jb2_") })
    }

    @Test fun hangarsTanksRadarAndTrees() {
        // 60 x 90 m hangar, long side north-south (rectangle, lat/lon at the equator: 1e-5 deg ~ 1.1 m), a radar node, a tank node and a 200 m wood.
        fun rect(cLat: Double, cLon: Double, hLat: Double, hLon: Double) =
            listOf(cLat - hLat to cLon - hLon, cLat - hLat to cLon + hLon, cLat + hLat to cLon + hLon, cLat + hLat to cLon - hLon, cLat - hLat to cLon - hLon)
        val hangar = AirportPart("hangar", rect(0.005, 0.005, 0.0004, 0.00027), true, null, null, null)
        val radar = AirportPart("radar", listOf(0.006 to 0.0), false, null, null, null)
        val tank = AirportPart("storage_tank", listOf(0.007 to 0.0), false, null, null, null)
        val wood = AirportPart("wood", rect(-0.01, 0.01, 0.0009, 0.0009), true, null, null, null)
        val b = AirportMesh.build(listOf(rwy, hangar, radar, tank, wood), 0.0, 0.0) { _, _ -> 0.0 }
        val h = b.props.first { it.id == "hangar_large" }
        assertEquals(1.0, h.scale, 0.15); assertEquals(0, b.buildings)
        // Door faces the runway (west, -x): +Z after the yaw points to -x.
        assertTrue(kotlin.math.sin(Math.toRadians(h.yawDeg)) < -0.9)
        assertEquals(1, b.props.count { it.id == "atc_radar_dome" }); assertEquals(1, b.props.count { it.id == "fuel_farm_tank" })
        assertTrue(b.trees.size in 150..260)
        assertTrue(b.trees.all { it.id == "tree_palm" || it.id == "tree_broadleaf" || it.id == "tree_shrub" })
    }
}
