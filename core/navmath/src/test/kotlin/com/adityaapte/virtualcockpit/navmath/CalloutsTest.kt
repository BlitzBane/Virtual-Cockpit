package com.adityaapte.virtualcockpit.navmath

import com.adityaapte.virtualcockpit.navmath.Callouts.Callout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalloutsTest {
    /** Runs a 1 Hz profile and returns every call in order. */
    private fun run(c: Callouts, samples: List<Callouts.Sample>) = samples.flatMap { c.update(it) }

    private fun takeoff(): List<Callouts.Sample> {
        val out = ArrayList<Callouts.Sample>()
        var t = 0L
        // Taxi, then accelerate 3 kt/s from 20 kt, lift off at 150 kt, climb 2000 fpm.
        repeat(5) { out += Callouts.Sample(t, 12.0, 50.0, 0.0, 0.0, true); t += 1000 }
        var gs = 20.0
        while (gs < 150) { out += Callouts.Sample(t, gs, 50.0, 0.0, 0.0, true); gs += 3; t += 1000 }
        var alt = 50.0
        repeat(30) { alt += 33; out += Callouts.Sample(t, 160.0, alt, alt - 50, 2000.0, false); t += 1000 }
        return out
    }

    @Test fun takeoffSequence() {
        val calls = run(Callouts(Callouts.VSpeeds.NARROW), takeoff())
        assertEquals(listOf(Callout.EIGHTY, Callout.V1, Callout.ROTATE, Callout.POSITIVE_RATE), calls)
    }

    @Test fun gaHasNoEightyKnots() {
        val calls = run(Callouts(Callouts.VSpeeds.GA_SINGLE), takeoff())
        assertEquals(listOf(Callout.V1, Callout.ROTATE, Callout.POSITIVE_RATE), calls)
    }

    private fun approach(fromFt: Double, vsFpm: Double, startT: Long = 100_000): List<Callouts.Sample> {
        val out = ArrayList<Callouts.Sample>()
        var h = fromFt; var t = startT
        while (h > 0) { out += Callouts.Sample(t, 140.0, h + 50, h, vsFpm, false); h += vsFpm / 60; t += 1000 }
        out += Callouts.Sample(t, 130.0, 50.0, 0.0, 0.0, true)
        return out
    }

    @Test fun approachSequence() {
        val c = Callouts()
        run(c, takeoff())
        // Cruise then a 700 fpm final from 3000 ft.
        val calls = run(c, listOf(Callouts.Sample(60_000, 450.0, 35_000.0, 34_950.0, 0.0, false)) + approach(3000.0, -700.0))
        assertEquals(
            listOf(Callout.H2500, Callout.H1000, Callout.H500, Callout.MINIMUMS, Callout.H100, Callout.H50,
                Callout.H40, Callout.H30, Callout.H20, Callout.RETARD),
            calls,
        )
    }

    @Test fun approachWithoutTakeoffStillCalls() {
        // The landing demo starts on a 3 deg final at about 1,900 ft, below the 3,000 ft "airborne" mark.
        val calls = run(Callouts(), approach(1900.0, -700.0))
        assertEquals(
            listOf(Callout.H1000, Callout.H500, Callout.MINIMUMS, Callout.H100, Callout.H50,
                Callout.H40, Callout.H30, Callout.H20, Callout.RETARD),
            calls,
        )
    }

    @Test fun eachCallOnceAndGoAroundRearms() {
        val c = Callouts()
        run(c, takeoff())
        val first = run(c, approach(1200.0, -800.0).take(40))   // down to ~670 ft
        assertEquals(listOf(Callout.H1000), first)
        // Go-around: climb back to 1500 ft, then a second approach calls 1000 again.
        var h = 670.0; var t = 300_000L
        val ga = ArrayList<Callouts.Sample>()
        while (h < 1500) { ga += Callouts.Sample(t, 160.0, h + 50, h, 1500.0, false); h += 25; t += 1000 }
        assertTrue(run(c, ga).isEmpty())
        val second = run(c, approach(1500.0, -800.0, t))
        assertTrue(second.first() == Callout.H1000)
        assertEquals(second.size, second.toSet().size)
    }

    @Test fun gapSpeaksOnlyTheLowestCall() {
        val c = Callouts()
        run(c, takeoff())
        val s = listOf(
            Callouts.Sample(500_000, 140.0, 650.0, 600.0, -700.0, false),
            // GPS dropout, next fix 10 s later at 480 ft: only "five hundred".
            Callouts.Sample(510_000, 140.0, 530.0, 480.0, -700.0, false),
        )
        assertEquals(listOf(Callout.H500), run(c, s))
    }

    @Test fun noApproachCallsWithoutAField() {
        val c = Callouts()
        run(c, takeoff())
        val s = approach(3000.0, -700.0).map { it.copy(heightAboveFieldFt = null) }
        assertTrue(run(c, s).isEmpty())
    }
}
