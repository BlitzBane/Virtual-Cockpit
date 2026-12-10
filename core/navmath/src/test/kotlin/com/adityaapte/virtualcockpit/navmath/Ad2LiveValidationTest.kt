package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Checks the parser against the CURRENT official AAI AD 2 text of VOMM and VICG. Runs only when
 * AD2_TEXT_DIR points at a folder of <ICAO>.txt files extracted from the eAIP PDFs (the
 * "AAI AD 2 live validation" workflow does this); the AIP text itself is never committed.
 * Expected values are transcribed from AD 2.2, 2.12, 2.13, 2.18 and 2.19 of AMDT 10-26.
 */
class Ad2LiveValidationTest {
    private fun load(icao: String): Ad2Data {
        val dir = System.getenv("AD2_TEXT_DIR")
        assumeTrue("AD2_TEXT_DIR not set", dir != null)
        val f = File(dir, "$icao.txt")
        assumeTrue("$f missing", f.isFile)
        return Ad2Parser.parse(icao, f.readText()).also { d ->
            println("== $icao: ${d.runways.size} runways, ${d.frequencies.size} frequencies, ${d.navaids.size} aids")
            d.warnings.forEach { println("   warning: $it") }
        }
    }

    @Test fun chennai() {
        val d = load("VOMM")
        assertEquals(54.0, d.elevationFt!!, 0.0)
        assertEquals(-1.75, d.magVarDeg!!, 1e-9); assertEquals(2010, d.magVarYear)
        assertEquals(listOf("12", "30", "07", "25"), d.runways.map { it.designator })
        val r07 = d.runway("07")!!
        assertEquals(69.05, r07.trueBearingDeg, 0.0); assertEquals(3661, r07.lengthM); assertEquals(45, r07.widthM)
        assertEquals(43.0, r07.thrElevFt!!, 0.0); assertEquals(54.0, d.runway("25")!!.thrElevFt!!, 0.0)
        assertEquals(12 + 59 / 60.0 + 2.93 / 3600, r07.threshold!!.lat, 1e-9)
        assertEquals(780, d.runway("12")!!.displacedM); assertEquals(2110, d.runway("12")!!.lda)
        assertEquals(3814, r07.toda)
        val f = d.frequencies.map { "${it.service} ${it.callsign} ${it.mhz}" }
        assertTrue(f.containsAll(listOf("TWR CHENNAI TOWER 118.1", "APP CHENNAI APPROACH 125.5", "ATIS CHENNAI INFORMATION 127.45", "SMC CHENNAI GROUND 121.9")))
        val (l07, g07, d07) = d.ils("07")!!
        assertEquals("IMAS", l07.ident); assertEquals(110.3, l07.freq!!, 0.0); assertEquals(335.0, g07!!.freq!!, 0.0); assertEquals("40X", d07!!.channel)
        val (l25, g25, d25) = d.ils("25")!!
        assertEquals("ICHN", l25.ident); assertEquals(109.7, l25.freq!!, 0.0); assertEquals(333.2, g25!!.freq!!, 0.0); assertEquals("34X", d25!!.channel)
        assertEquals(3.0, g25.glideAngleDeg!!, 0.0)
        // AMDT 10-26 prints the GP 25 longitude as 0080151.2E: it must be rejected, not used.
        assertTrue(g25.position == null && d.warnings.any { it.contains("GP RWY 25") })
        assertEquals(112.5, d.navaids.first { it.ident == "MMV" }.freq!!, 0.0)
        assertEquals(114.9, d.navaids.first { it.ident == "CNI" }.freq!!, 0.0)
        for (rw in listOf("07", "25")) {
            val a = ApproachBuilder.build(d, rw, 2026.9)
            assertNotNull(a)
            assertTrue("LOC $rw aligned", a!!.checks.any { it.startsWith("Localizer antenna on the extended centreline") })
        }
    }

    @Test fun chandigarh() {
        val d = load("VICG")
        assertEquals(1032.0, d.elevationFt!!, 0.0)
        assertEquals(1.71, d.magVarDeg!!, 1e-9); assertEquals(2022, d.magVarYear)
        assertEquals(listOf("11", "29"), d.runways.map { it.designator })
        val r11 = d.runway("11")!!
        assertEquals(114.09, r11.trueBearingDeg, 0.0); assertEquals(3170, r11.lengthM)
        assertEquals(1028.0, r11.thrElevFt!!, 0.0); assertEquals(1029.0, d.runway("29")!!.thrElevFt!!, 0.0)
        assertEquals(274, r11.displacedM); assertEquals(2896, r11.lda); assertEquals(3018, d.runway("29")!!.lda)
        val f = d.frequencies.map { it.mhz }
        assertTrue(f.containsAll(listOf(120.7, 122.65, 118.3, 118.925, 116.5)))
        val (l11, g11, d11) = d.ils("11")!!
        assertEquals("ICHD", l11.ident); assertEquals(110.3, l11.freq!!, 0.0); assertEquals(3.3, g11!!.glideAngleDeg!!, 0.0); assertEquals("40X", d11!!.channel)
        assertEquals(1079.0, d11.elevationFt!!, 0.0)
        assertTrue("LOC 11 restriction", l11.remarks.any { it.contains("200FT HAT") })
        val (l29, g29, d29) = d.ils("29")!!
        assertEquals("ICDH", l29.ident); assertEquals(111.9, l29.freq!!, 0.0); assertEquals(331.1, g29!!.freq!!, 0.0); assertEquals("56X", d29!!.channel)
        val chg = d.navaids.first { it.ident == "CHG" }
        assertEquals(116.5, chg.freq!!, 0.0); assertEquals("112X", chg.channel)
        for (rw in listOf("11", "29")) {
            val a = ApproachBuilder.build(d, rw, 2026.9)!!
            assertTrue(a.rdhFromGpPosition)
            assertTrue("LOC $rw aligned", a.checks.any { it.startsWith("Localizer antenna on the extended centreline") })
        }
    }

    /** Every other airport in the folder must parse with runways and, where it has a localizer, a buildable ILS. */
    @Test fun others() {
        val dir = System.getenv("AD2_TEXT_DIR")
        assumeTrue(dir != null)
        File(dir!!).listFiles { f -> f.extension == "txt" && f.nameWithoutExtension.matches(Regex("[A-Z]{4}")) }!!.sorted().forEach { f ->
            val d = load(f.nameWithoutExtension)
            assertTrue("${d.icao} runways", d.runways.size >= 2)
            assertTrue("${d.icao} frequencies", d.frequencies.isNotEmpty())
            d.ilsRunways.forEach { rw -> assertNotNull("${d.icao} ILS $rw", ApproachBuilder.build(d, rw, 2026.9)) }
        }
    }
}
