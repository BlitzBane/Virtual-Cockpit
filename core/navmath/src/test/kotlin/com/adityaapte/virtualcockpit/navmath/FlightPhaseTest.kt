package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlightPhaseTest {
    private fun run(d: FlightPhaseDetector, speeds: List<Double?>, t0: Long = 0): List<FlightPhaseDetector.Mark> =
        speeds.mapIndexedNotNull { i, s -> d.onFix(t0 + i * 1000L, 13.0, 80.0, s) }

    @Test fun takeoffAndLandingMarkedOnceAtStartOfRun() {
        val d = FlightPhaseDetector()
        val speeds = List(30) { 15.0 } + List(5) { 40.0 } + List(600) { 250.0 } + List(60) { 120.0 } + List(60) { 20.0 }
        val marks = run(d, speeds)
        assertEquals(2, marks.size)
        assertEquals(FlightPhaseDetector.Event.TAKEOFF, marks[0].event)
        assertEquals(35_000L, marks[0].utcMs)
        assertEquals(FlightPhaseDetector.Event.LANDING, marks[1].event)
        assertEquals((35 + 600 + 60) * 1000L, marks[1].utcMs)
    }

    @Test fun jitterAroundThresholdDoesNotTrigger() {
        val d = FlightPhaseDetector()
        val speeds = List(120) { i -> if (i % 7 == 0) 55.0 else 45.0 }
        assertTrue(run(d, speeds).isEmpty())
    }

    @Test fun dropoutRestartsRun() {
        val d = FlightPhaseDetector()
        assertNull(d.onFix(0, 0.0, 0.0, 80.0))
        assertNull(d.onFix(8_000, 0.0, 0.0, 80.0)) // 8 s gap: run restarts here
        assertNull(d.onFix(12_000, 0.0, 0.0, 80.0))
        assertNull(d.onFix(16_000, 0.0, 0.0, 80.0))
        assertEquals(8_000L, d.onFix(18_000, 0.0, 0.0, 80.0)?.utcMs)
    }
}
