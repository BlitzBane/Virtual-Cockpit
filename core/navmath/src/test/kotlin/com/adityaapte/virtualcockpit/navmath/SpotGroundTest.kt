package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotGroundTest {
    // 3 x 3 grid, 1' posts, north-west corner at 13.0 N 80.0 E (VOMM area), heights in metres.
    private val step = 1.0 / 60
    private val h = floatArrayOf(
        10f, 12f, 14f,
        16f, 16f, 16f,
        -5f, 20f, 22f,
    )

    @Test fun sampleIsBilinearAndSeaIsZero() {
        assertEquals(10.0, SpotGround.sample(h, 3, 13.0, 80.0, step, 13.0, 80.0)!!, 1e-9)
        assertEquals(11.0, SpotGround.sample(h, 3, 13.0, 80.0, step, 13.0, 80.0 + step / 2)!!, 1e-9)
        assertEquals(0.0, SpotGround.sample(h, 3, 13.0, 80.0, step, 13.0 - 2 * step, 80.0)!!, 1e-9)   // -5 -> sea level
        assertEquals(22.0, SpotGround.sample(h, 3, 13.0, 80.0, step, 13.0 - 2 * step, 80.0 + 2 * step)!!, 1e-9)
        assertNull(SpotGround.sample(h, 3, 13.0, 80.0, step, 13.1, 80.0))
    }

    @Test fun landingWithNegativeBaroStaysOnTheRunway() {
        // IGO6011 at VOMM: alt_baro 27 ft, 8 ft, -30 ft at 120 kt (not yet flagged on the ground).
        val ground = 16.0
        for (ft in listOf(27.0, 8.0, -30.0, -230.0)) {
            val a = SpotGround.aircraftAltM(ft * 0.3048, ground, 2.6, onGround = false)
            assertTrue("$ft ft drawn at $a m", a >= ground + 2.6 - 1e-9)
        }
        // Flagged on the ground (alt_baro "ground"): sits exactly on the terrain.
        assertEquals(18.6, SpotGround.aircraftAltM(null, ground, 2.6, onGround = true), 1e-9)
        assertEquals(18.6, SpotGround.aircraftAltM(500.0, ground, 2.6, onGround = true), 1e-9)
        // Airborne well above: untouched.
        assertEquals(3000.0, SpotGround.aircraftAltM(3000.0, ground, 2.6, onGround = false), 1e-9)
        // No terrain yet: the reported value.
        assertEquals(-10.0, SpotGround.aircraftAltM(-10.0, null, 2.6, onGround = false), 1e-9)
    }

    @Test fun cameraNeverUnderGround() {
        assertEquals(18.0, SpotGround.cameraAltM(-40.0, 16.0), 1e-9)
        assertEquals(100.0, SpotGround.cameraAltM(100.0, 16.0), 1e-9)
    }

    @Test fun nearPlaneFollowsHeightAboveGround() {
        assertEquals(0.5, SpotGround.terrainNearM(18.0, 16.0), 1e-9)
        assertEquals(400.0, SpotGround.terrainNearM(11_000.0, 0.0), 1e-9)
        assertEquals(25.0, SpotGround.terrainNearM(116.0, 16.0), 1e-9)
    }
}
