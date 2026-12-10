package com.adityaapte.virtualcockpit.navmath

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BoardingPassTest {
    // Synthetic example in the IATA layout (not a real booking).
    private val one = "M1TEST/PASSENGER      EABC123 MAAIXC6E 0512 346Y012A0045 100"

    @Test fun parsesSingleLeg() {
        val bp = BoardingPassParser.parse(one, LocalDate.of(2026, 12, 9))!!
        assertEquals("TEST PASSENGER", bp.passenger)
        val l = bp.legs.single()
        assertEquals("ABC123", l.pnr)
        assertEquals("MAA", l.fromIata); assertEquals("IXC", l.toIata)
        assertEquals("6E 512", l.flight)
        assertEquals(LocalDate.of(2026, 12, 12), l.date)
        assertEquals("12A", l.seat); assertEquals('A', l.seatLetter)
        assertEquals("Y", l.cabin)
    }

    @Test fun yearRollsOverForEarlyJanuary() {
        assertEquals(LocalDate.of(2027, 1, 3), BoardingPassParser.resolveDate(3, LocalDate.of(2026, 12, 9)))
        assertEquals(LocalDate.of(2026, 11, 20), BoardingPassParser.resolveDate(324, LocalDate.of(2026, 12, 9)))
    }

    @Test fun twoLegsWithConditionalSection() {
        val cond = ">518"             // 4 chars of conditional data -> size "04"
        val leg1 = "XYZ789 JFKDELAA 0100 120F001C0001 104$cond"
        val leg2 = "XYZ789 DELMAAAI 0302 121Y034K0002 100"
        val bp = BoardingPassParser.parse("M2" + "DOE/JOHN".padEnd(20) + "E$leg1$leg2", LocalDate.of(2026, 4, 1))!!
        assertEquals(2, bp.legs.size)
        assertEquals("JFK", bp.legs[0].fromIata); assertEquals("1C", bp.legs[0].seat)
        assertEquals("DEL", bp.legs[1].fromIata); assertEquals("MAA", bp.legs[1].toIata); assertEquals("34K", bp.legs[1].seat)
    }

    @Test fun rejectsOtherCodes() {
        assertNull(BoardingPassParser.parse("https://example.com/qr"))
        assertNull(BoardingPassParser.parse("M1SHORT"))
    }
}
