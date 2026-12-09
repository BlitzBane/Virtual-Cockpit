package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FlightNumbersTest {
    @Test fun parsesAndNormalises() {
        assertEquals(FlightNumbers.Parsed("6E", "2098"), FlightNumbers.parse("6e 2098"))
        assertEquals(FlightNumbers.Parsed("IGO", "98"), FlightNumbers.parse("IGO0098"))
        assertEquals(FlightNumbers.Parsed("EZY", "0"), FlightNumbers.parse("EZY0000"))
        assertEquals(FlightNumbers.Parsed("EZY", "0AB"), FlightNumbers.parse("EZY00AB"))
        assertEquals(FlightNumbers.Parsed("AI", "439"), FlightNumbers.parse("AI-439"))
        assertNull(FlightNumbers.parse("6E12345"))
        assertNull(FlightNumbers.parse("VOMM"))
        assertNull(FlightNumbers.parse(""))
    }

    @Test fun iataMapsToIcaoCallsigns() {
        val p = FlightNumbers.parse("6E2098")!!
        assertEquals(listOf("IGO2098"), FlightNumbers.callsigns(p) { if (it == "6E") listOf("IGO") else emptyList() })
        assertEquals(listOf("6E2098"), FlightNumbers.callsigns(p) { emptyList() })
        assertEquals(listOf("AIC439"), FlightNumbers.callsigns(FlightNumbers.parse("AIC439")!!) { emptyList() })
    }

    @Test fun lookupScansSortedLines() {
        val lines = sequenceOf("AIC439,VIDP-VOMM", "AIC440,VOMM-VIDP", "IGO2098,VOMM-VIDP", "IGO2099,VABB-VOMM-VIDP", "ZZZ1,EGLL-KJFK")
        val r = FlightNumbers.lookup(lines, listOf("IGO2099", "AIC440", "XYZ1"))
        assertEquals(listOf("VOMM", "VIDP"), r["AIC440"])
        assertEquals(listOf("VABB", "VOMM", "VIDP"), r["IGO2099"])
        assertEquals(2, r.size)
        assertEquals(listOf("VABB" to "VOMM", "VOMM" to "VIDP"), FlightNumbers.legs(r["IGO2099"]!!))
    }
}
