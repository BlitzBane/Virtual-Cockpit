package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

/**
 * A synthetic airport (no real OSM data in the repo): runway 09/27, 3,000 m, a parallel taxiway 180 m north
 * joined to the runway by end connectors and an angled rapid exit 2,200 m from the 09 threshold, and an
 * apron with a taxilane and six gates further north.
 */
class DemoFlightsTest {
    private val lat0 = 13.0; private val lon0 = 80.0
    private fun ll(x: Double, y: Double) = (lat0 + y / 111_320.0) to (lon0 + x / (111_320.0 * cos(Math.toRadians(lat0))))
    private val field = 15.0

    private val layout = DemoLayout(
        lat0, lon0,
        runways = listOf(listOf(ll(-1500.0, 0.0), ll(-500.0, 0.0), ll(700.0, 0.0), ll(800.0, 0.0), ll(1500.0, 0.0))),
        taxiways = listOf(
            // parallel taxiway with nodes where the connectors and the apron link meet it
            listOf(ll(-1500.0, 180.0), ll(-200.0, 180.0), ll(200.0, 180.0), ll(950.0, 180.0), ll(1500.0, 180.0)),
            listOf(ll(-1500.0, 0.0), ll(-1500.0, 180.0)),        // A1 at the 09 end
            listOf(ll(1500.0, 0.0), ll(1500.0, 180.0)),          // A7 at the 27 end
            listOf(ll(700.0, 0.0), ll(950.0, 180.0)),            // rapid exit, 2,200 m from the 09 end
            listOf(ll(-200.0, 180.0), ll(-200.0, 400.0)),        // links to the apron
            listOf(ll(200.0, 180.0), ll(200.0, 400.0)),
            listOf(ll(-400.0, 400.0), ll(-200.0, 400.0), ll(0.0, 400.0), ll(200.0, 400.0), ll(400.0, 400.0)), // taxilane
        ),
        gates = (0 until 6).map { ll(-350.0 + it * 140.0, 470.0) },
    )
    private val wind = DemoFlights.windFor(layout)

    private fun kt(s: DemoSample) = s.gsMps / DemoFlights.KT
    private fun ft(s: DemoSample) = (s.altM - field) / 0.3048

    private fun phases(tr: DemoTrajectory): List<Phase> {
        val pm = PhaseMachine(); val out = ArrayList<Phase>()
        for (s in tr.samples.filterIndexed { i, _ -> i % 10 == 0 }) {
            pm.update(s.t, kt(s), s.vsFpm, s.altM / 0.3048)
            pm.phase?.let { if (out.lastOrNull() != it) out += it }
        }
        return out
    }

    @Test fun departureTaxisHoldsAndTakesOff() {
        val tr = DemoFlights.departure(layout, field, wind)
        assertNotNull(tr); tr!!
        val first = tr.samples.first()
        assertEquals(0.0, first.gsMps, 1e-9)
        assertTrue("starts at a gate", (ft(first)) < 1 && first.lat > ll(0.0, 440.0).first)
        val liftIdx = tr.samples.indexOfFirst { !it.onGround }
        val lineUpStop = (0 until liftIdx).last { tr.samples[it].gsMps < 0.05 }
        val taxi = tr.samples.subList(0, lineUpStop)
        assertTrue("taxi speed at most 20 kt", taxi.all { kt(it) <= 20.5 })
        assertTrue("taxi moves", taxi.any { kt(it) > 15 })
        // A full stop of 10 s+ short of the runway (hold short), clear of the centreline by 50 m+.
        val stopped = taxi.filter { it.gsMps < 0.05 && abs(it.lat - lat0) * 111_320.0 > 50 && abs(it.lat - lat0) * 111_320.0 < 180 }
        assertTrue("held short ${stopped.size}", stopped.size >= 100)
        // Turns are slowed: sideways acceleration (speed x turn rate) stays near 0.1 g.
        for (i in 10 until taxi.size) {
            val rate = Math.toRadians(abs(DemoFlights.wrap180(taxi[i].trackDeg - taxi[i - 10].trackDeg)))
            assertTrue("fast turn ${kt(taxi[i])} kt", taxi[i].gsMps * rate <= 1.4)
        }
        val lift = tr.samples.first { !it.onGround }
        assertEquals(150.0, kt(lift), 3.0)
        assertEquals(90.0, lift.trackDeg, 1.0)
        assertTrue(abs(tr.samples.last().altM - field - 900.0) < 5)
        assertEquals(listOf(Phase.PREFLIGHT, Phase.TAXI, Phase.TAKEOFF, Phase.CLIMB), phases(tr))
        // Crosswind: crab in the air (wind 15 kt from 50 deg right of the runway).
        val air = tr.samples.last()
        assertTrue("crab ${air.headingDeg - air.trackDeg}", DemoFlights.wrap180(air.headingDeg - air.trackDeg) in 2.0..8.0)
    }

    @Test fun scenicFlightBanksInTurns() {
        val tr = DemoFlights.scenic(layout, field, wind)!!
        assertTrue(tr.samples.none { it.onGround })
        val maxBank = tr.samples.maxOf { it.bankDeg }
        assertEquals(25.0, maxBank, 3.0) // right-hand circuit: right bank (+)
        assertTrue(tr.samples.minOf { it.bankDeg } > -3.0)
        assertTrue(tr.samples.all { ft(it) in 1400.0..1900.0 })
        assertTrue(tr.samples.all { kt(it) in 195.0..205.0 })
        assertTrue(tr.durationS in 200.0..600.0)
    }

    @Test fun arrivalLandsExitsAndParks() {
        val tr = DemoFlights.arrival(layout, field, wind, aimM = 400.0, eyeM = 0.0)!!
        val first = tr.samples.first()
        assertEquals(140.0, kt(first), 0.5)
        assertEquals(6 * 1852.0 * Math.tan(Math.toRadians(3.0)), first.altM - field, 25.0)
        assertTrue(first.glide)
        val touch = tr.samples.first { it.onGround }
        assertTrue("touch at ${kt(touch)} kt", kt(touch) > 130)
        // Leaves the runway on the rapid exit (x 700 m), not at the far end.
        val off = tr.samples.first { it.onGround && abs(it.lat - lat0) * 111_320.0 > 40 }
        val x = (off.lon - lon0) * 111_320.0 * cos(Math.toRadians(lat0))
        assertTrue("exit at x=$x", x in 650.0..1000.0)
        assertTrue("exit speed ${kt(off)}", kt(off) <= 31)
        val last = tr.samples.last()
        assertEquals(0.0, last.gsMps, 1e-9)
        assertTrue("parked at a gate", last.lat > ll(0.0, 440.0).first)
        val ph = phases(tr)
        assertTrue("landed then parked: $ph", ph.takeLast(3) == listOf(Phase.LANDED, Phase.TAXI, Phase.PARKED))
        assertTrue(ph.first() == Phase.APPROACH || ph.first() == Phase.DESCENT)
    }

    /** The drawn terrain sat 21 m above the field elevation: the altitude stepped about 70 ft at lift-off. */
    @Test fun liftOffDoesNotStepWhenTheDrawnGroundDiffersFromTheField() {
        val tr = DemoFlights.departure(layout, field, wind)!!
        for (offset in listOf(21.0, -21.0)) {
            var prev: Double? = null; var prevPath = 0.0
            for (s in tr.samples) {
                val alt = if (s.onGround) field + offset else DemoFlights.airborneAltM(s.altM, field, offset)
                prev?.let { p ->
                    val step = alt - p; val pathStep = s.altM - prevPath
                    assertTrue("step $step m (path $pathStep) at ${s.t}", abs(step - pathStep) < 2.0)
                    if (!s.onGround) assertTrue("climb must not reverse at ${s.t}", step > -0.05)
                }
                prev = alt; prevPath = s.altM
            }
            // Well above the field the demo is back on its own path.
            assertEquals(tr.samples.last().altM, DemoFlights.airborneAltM(tr.samples.last().altM, field, offset), 1e-6)
        }
    }
}
