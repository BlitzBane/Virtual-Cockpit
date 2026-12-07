package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests on a SYNTHETIC aerodrome ("VXYZ", invented values) laid out the way PDFBox extracts
 * real AAI eAIP AD 2 PDFs: split table halves, page furniture between rows, "AIP" glued to
 * headers, wrapped cells, blank TDZ cells and a mistyped antenna coordinate. No AIP text is kept
 * in the repository; real documents are checked by Ad2LiveValidationTest in CI.
 */
class Ad2ParserTest {
    private val text = """
VXYZ  AD 2.1 AERODROME LOCATION INDICATOR AND NAME
VXYZ  AD 2.2 AERODROME GEOGRAPHICAL AND ADMINISTRATIVE DATA
1 Aerodrome reference point coordinates and its
site
120000N  0800000E
090 DEG/500M from intersection of RWY 09/27 and 14/32.
3 Aerodrome elevation and reference temperature 100 FT / 35.0 DEG C
4 Magnetic variation, date of information and
annual change
2.00 DEG W (2010) /0.025 DEG E
AIPVXYZ AD 2.12 RUNWAY PHYSICAL CHARACTERISTICS
Designations TRUE Bearings Dimensions of RWY 
1 2 3 4 5
09 90.00 DEG 3000 x 45 M 80/F/C/W/T
Asphalt   
THR:
120000.00N
0795900.00E
RWY END:
120000.00N
0800139.37E
27 270.00 DEG 3000 x 45 M 80/F/C/W/T THR:
120000.00N
0800139.37E
RWY END:
120000.00N
0795900.00E
10 MAR 2026
AD 2 VXYZ -9Airports Authority of IndiaAMDT 02-26
AIP
India
THR elevation
and highest
6 7 8 9 10
THR: 90.0FT
TDZ: 92.0FT
THR: 110.0FT
TDZ: 
VXYZ AD 2.13  DECLARED DISTANCES
1 2 3 4 5 6
09 3000 3000 3000 2700 Threshold displaced by  300M
27 3000 3060 3000 3000
VXYZ AD 2.18 AIR TRAFFIC SERVICES COMMUNICATION FACILITIES
1 2 3 4
OTHER XYZ CLEARANCE 
DELIVERY
121.650 MHZ
OTHER XYZ RADIO 5670.000 KHZ
TWR XYZ TOWER 118.300 MHZ
APP XYZ APPROACH 124.100 MHZ
ATIS XYZ INFORMATION 126.250 MHZ
SMC XYZ GROUND 121.900 MHZ
SMC and ACC H24 Standby Frequency H24 .Emergency frequency 121.500 MHZ
VXYZ AD 2.19 RADIO NAVIGATION AND LANDING AIDS
Type of aids, magnetic 
variation and type of 
supported operation for ILS/
MLS, basic GNSS, SBAS and
GBAS, and for
1 2 3 4
LOC 09  
 CAT III
IXYZ 109.900 MHz H24
LOC 27  
 CAT I
IZYX 110.700 MHz H24
GP 09 333.800 MHz H24
10 MAR 2026
AD 2 VXYZ -12Airports Authority of IndiaAMDT 02-26
GP 27 ATS 330.200 MHz H24
DME ILS 09 IXYZ CH36X H24
DVOR/DME XYZ 113.700 MHz
CH84X
H24
AIPGeographical
coordinates of the
5 6 7 8
120000.0N  
0800152.0E
1. LOC restricted to 26 DEG on 150 Hz side.
120000.0N  
0795847.0E
120005.0N  
0795911.0E
GLIDE ANGLE 3.2 DEG
115955.0N  
0080128.0E
120005.0N  
0795911.0E
120 FT Collocated with GP 09
120010.0N  
0800010.0E
115 FT 1. Vertical datum: EGM08
VXYZ AD 2.20 LOCAL AERODROME REGULATIONS
""".trimIndent()

    private val ad = Ad2Parser.parse("VXYZ", text)

    @Test fun aerodromeData() {
        assertEquals(12.0, ad.arp!!.lat, 1e-9)
        assertEquals(80.0, ad.arp!!.lon, 1e-9)
        assertEquals(100.0, ad.elevationFt!!, 0.0)
        assertEquals(-2.0, ad.magVarDeg!!, 1e-9)
        assertEquals(2010, ad.magVarYear)
        assertEquals(0.025, ad.magVarAnnualDeg!!, 1e-9)
        assertEquals(-1.6, ad.magVarAt(2026.0)!!, 1e-9)
    }

    @Test fun runways() {
        assertEquals(listOf("09", "27"), ad.runways.map { it.designator })
        val r09 = ad.runway("09")!!
        assertEquals(90.0, r09.trueBearingDeg, 0.0)
        assertEquals(3000, r09.lengthM); assertEquals(45, r09.widthM)
        assertEquals("Asphalt", r09.surface)
        assertEquals(12.0, r09.threshold!!.lat, 1e-9)
        assertEquals(79.0 + 59.0 / 60, r09.threshold!!.lon, 1e-9)
        assertEquals(90.0, r09.thrElevFt!!, 0.0); assertEquals(92.0, r09.tdzElevFt!!, 0.0)
        assertEquals(2700, r09.lda); assertEquals(300, r09.displacedM)
        val r27 = ad.runway("27")!!
        assertEquals(110.0, r27.thrElevFt!!, 0.0)
        assertNull("blank TDZ cell", r27.tdzElevFt)
        assertEquals(3060, r27.toda)
        assertNull(r27.displacedM)
    }

    @Test fun frequencies() {
        val f = ad.frequencies.map { "${it.service}|${it.callsign}|${it.mhz}" }
        assertEquals(
            listOf("OTHER|XYZ CLEARANCE DELIVERY|121.65", "TWR|XYZ TOWER|118.3", "APP|XYZ APPROACH|124.1", "ATIS|XYZ INFORMATION|126.25", "SMC|XYZ GROUND|121.9"),
            f,
        )
    }

    @Test fun ilsAndNavaids() {
        assertEquals(listOf("09", "27"), ad.ilsRunways)
        val (loc, gp, dme) = ad.ils("09")!!
        assertEquals("IXYZ", loc.ident); assertEquals(109.9, loc.freq!!, 0.0); assertEquals("CAT III", loc.category)
        assertEquals("IXYZ", gp!!.ident); assertEquals(333.8, gp.freq!!, 0.0)
        assertEquals(3.2, gp.glideAngleDeg!!, 0.0)
        assertNotNull(gp.position)
        assertEquals("36X", dme!!.channel); assertEquals(120.0, dme.elevationFt!!, 0.0)
        // The localizer remark "26 DEG" is not a glide angle.
        assertNull(loc.glideAngleDeg)
        // GP 27's ident comes from its localizer, not from stray text.
        assertEquals("IZYX", ad.ils("27")!!.second!!.ident)
        val vor = ad.navaids.first { it.type == "DVOR/DME" }
        assertEquals("XYZ", vor.ident); assertEquals(113.7, vor.freq!!, 0.0); assertEquals("84X", vor.channel)
        assertEquals(115.0, vor.elevationFt!!, 0.0)
    }

    @Test fun remarks() {
        assertEquals(listOf("LOC restricted to 26 DEG on 150 Hz side."), ad.ils("09")!!.first.remarks)
        assertEquals(emptyList<String>(), ad.ils("09")!!.third!!.remarks)          // "Collocated with GP 09"
        assertEquals(emptyList<String>(), ad.navaids.first { it.type == "DVOR/DME" }.remarks) // vertical datum
        assertEquals(
            listOf("LOC RWY 11 USAGE RESTRICTED TO 200FT HAT (HEIGHT ABOVE THRESHOLD)"),
            Ad2Parser.cleanRemarks("1. Controlling Authority: AAI 2. : LOC RWY 11 USAGE RESTRICTED TO 200FT HAT (HEIGHT ABOVE THRESHOLD)"),
        )
        assertEquals(
            listOf("Localiser restricted to 26 DEG on 150 Hz side.", "Off-course clearance on 90 Hz side is within limit."),
            Ad2Parser.cleanRemarks("i. Localiser restricted to 26 DEG on 150 Hz side. ii.Off-course clearance on 90 Hz side is within limit."),
        )
        assertEquals(emptyList<String>(), Ad2Parser.cleanRemarks("Glide angle 3 DEG Elevation in EGM-08 3 DEG"))
    }

    @Test fun mistypedCoordinateIsRejectedAndReported() {
        val gp27 = ad.ils("27")!!.second!!
        assertNull(gp27.position)
        assertTrue(ad.warnings.any { it.contains("GP RWY 27") && it.contains("typo") })
    }

    @Test fun coordinateParsing() {
        assertEquals(12 + 59 / 60.0 + 42 / 3600.0, Ad2Parser.parseLat("125942N")!!, 1e-12)
        assertEquals(-(33 + 56 / 60.0 + 47.25 / 3600.0), Ad2Parser.parseLat("335647.25S")!!, 1e-12)
        assertEquals(80 + 10 / 60.0 + 25 / 3600.0, Ad2Parser.parseLon("0801025E")!!, 1e-12)
        assertEquals(-(73 + 46 / 60.0 + 44.3 / 3600.0), Ad2Parser.parseLon("0734644.3W")!!, 1e-12)
        assertNull(Ad2Parser.parseLat("126142N")) // 61 minutes
    }

    @Test fun designators() {
        assertEquals("07", Ad2Parser.designatorFor(70.5))
        assertEquals("36", Ad2Parser.designatorFor(2.0))
        assertEquals("25", Ad2Parser.designatorFor(250.5))
        assertTrue(Ad2Parser.runwayMatchesBearing("07", 69.05))
        assertTrue(!Ad2Parser.runwayMatchesBearing("25", 69.05))
        assertEquals("27R", reciprocalDesignator("09L"))
        assertEquals("36", reciprocalDesignator("18"))
        assertEquals("01C", reciprocalDesignator("19C"))
    }
}
