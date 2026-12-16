package com.adityaapte.virtualcockpit.navmath

import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.math.PI
import kotlin.math.sin

class CabinExtrasTest {
    private fun tone(hz: Double, rate: Int = 16000, n: Int = 4096, amp: Double = 8000.0, noise: Double = 300.0): ShortArray {
        val r = java.util.Random(1)
        return ShortArray(n) { i -> (amp * sin(2 * PI * hz * i / rate) + noise * r.nextGaussian()).toInt().toShort() }
    }

    @Test fun fftFindsTone() {
        val spec = Fft.spectrumDb(tone(1234.0))
        val p = Spectrum.tonalPeak(spec, 16000, 100.0, 4000.0)
        assertNotNull(p)
        assertEquals(1234.0, p!!.hz, 3.0)
        assertTrue(p.prominenceDb > 20)
    }

    @Test fun noiseHasNoTone() {
        val r = java.util.Random(2)
        val s = ShortArray(4096) { (3000 * r.nextGaussian()).toInt().toShort() }
        assertNull(Spectrum.tonalPeak(Fft.spectrumDb(s), 16000, 100.0, 4000.0, minProminenceDb = 20.0))
    }

    @Test fun engineToneRelativeN1() {
        val e = EngineTone(takeoffN1Pct = 92.0)
        repeat(5) { e.onPeak(2000.0) }
        e.captureTakeoff()
        assertEquals(2000.0, e.referenceHz!!, 1e-9)
        assertEquals(78.2, e.n1Pct(1700.0)!!, 0.1)
    }

    @Test fun chimeDetectedOnce() {
        val c = ChimeDetector()
        var t = 0L
        repeat(10) { assertNull(c.onBlock(t, null)); t += 250 }
        assertNotNull(c.onBlock(t, Spectrum.Peak(880.0, -10.0, 30.0)))
        t += 250
        assertNull(c.onBlock(t, Spectrum.Peak(880.0, -10.0, 30.0)))
    }

    @Test fun deadReckoningMovesEast() {
        val p = DeadReckoning.project(0.0, 0.0, 90.0, 480.0, 60.0)
        assertEquals(0.0, p.lat, 1e-6)
        assertEquals(8.0 / 60.0, p.lon, 0.002)
        assertTrue(DeadReckoning.uncertaintyNm(480.0, 600.0) > 5.0)
    }

    @Test fun ionosphereRoundTrip() {
        // 20 TECU: L5 is delayed more than L1.
        val tec = 20.0
        val d1 = Ionosphere.l1DelayM(tec)
        val d5 = d1 * (Ionosphere.F_L1 * Ionosphere.F_L1) / (Ionosphere.F_L5 * Ionosphere.F_L5)
        assertEquals(3.25, d1, 0.05)
        assertEquals(tec, Ionosphere.stecTecu(2.0e7 + d1, 2.0e7 + d5), 1e-6)
    }

    @Test fun pseudorangeFromRawFields() {
        val weekNs = 604_800L * 1_000_000_000L
        val fullBias = -(1000L * weekNs + 345_600_000_000_000L) // receiver at TOW 345600 s with timeNanos 0
        val pr = Ionosphere.pseudorangeM(0L, fullBias, 0.0, 0.0, 345_600_000_000_000L - 70_000_000L)
        assertEquals(0.07 * Ionosphere.C, pr!!, 1.0)
    }

    @Test fun portalGogo() {
        val t = """{"Response":{"flightInfo":{"airlineCodeIata":"HP","airlineName":"America West","altitude":35000,"latitude":39.5,"longitude":-104.2,
            "HSpeed":470,"VSpeed":0,"tailNumber":"N550UW","flightNumberInfo":"HP 123","departureAirportCodeIata":"PHX","destinationAirportCodeIata":"JFK"}}}"""
        val d = PortalJson.parse(t)
        assertEquals(39.5, d.lat!!, 1e-9); assertEquals(-104.2, d.lon!!, 1e-9)
        assertEquals(35000.0, d.altFt!!, 1e-9); assertEquals(470.0, d.gsKt!!, 1e-9)
        assertEquals("N550UW", d.tail); assertEquals("PHX", d.origin); assertEquals("JFK", d.destination)
        assertTrue(d.hasPosition)
    }

    @Test fun portalSouthwestMiles() {
        val d = PortalJson.parse("""{"altVal":"37000","lat":"35.1","lon":"-97.3","gspdVal":"500","dist_remain":"300"}""", speedUnit = "mph", distUnit = "mi")
        assertEquals(434.5, d.gsKt!!, 0.1)
        assertEquals(260.7, d.distToGoNm!!, 0.1)
        assertEquals(37000.0, d.altFt!!, 1e-9)
    }

    @Test fun portalJunkIsNotUseful() {
        assertTrue(!PortalJson.parse("<html>login</html>").useful)
        assertTrue(!PortalJson.parse("""{"lat":0,"lon":0}""").hasPosition)
        assertEquals("American Airlines", PortalJson.airlineFromSsid("\"AA-Inflight\""))
        assertNull(PortalJson.airlineFromSsid("HomeNet"))
    }

    @Test fun vibrationStep() {
        val v = VibrationEvents()
        var hits = 0
        repeat(40) { if (v.onSecond(0.03)) hits++ }
        repeat(10) { if (v.onSecond(0.09)) hits++ }
        assertEquals(1, hits)
    }

    @Test fun sunAzimuthAndClock() {
        // 2026-06-21 12:00 local solar noon at Greenwich-ish: sun due south from 51.5N.
        val t = java.time.Instant.parse("2026-06-21T12:02:00Z").toEpochMilli()
        assertEquals(180.0, Fms.sunAzimuthDeg(t, 51.5, 0.0), 3.0)
        val (clock, side) = Fms.sunClock(180.0, 90.0)
        assertEquals(3, clock); assertEquals("RIGHT", side)
        assertEquals("LEFT", Fms.sunClock(0.0, 90.0).second)
    }
}
