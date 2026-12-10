package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NatTracksTest {
    private val sample = """
        <pre>(NAT-1/2 TRACKS FLS 310/390 INCLUSIVE
        DEC 10/1130Z TO DEC 10/1900Z
        PART ONE OF TWO PARTS-
        A ERAKA 60/20 61/30 61/40 60/50 PRAWN DORYY
        EAST LVLS NIL
        WEST LVLS 310 320 330 340 350 360 370 380 390
        EUR RTS WEST NIL
        NAR NIL-
        B GOMUP 5930/20 60/30 60/40 59/50 PELTU LOMSI
        EAST LVLS NIL
        WEST LVLS 320 340 360 380
        EUR RTS WEST NIL
        NAR NIL-
        REMARKS:
        1. TMI IS 344 AND OPERATORS ARE REMINDED TO INCLUDE THE TMI NUMBER
        END OF PART ONE OF TWO PARTS)</pre>
    """.trimIndent()

    @Test fun parsesTracks() {
        val now = java.time.Instant.parse("2026-12-10T10:00:00Z").toEpochMilli()
        val m = NatTracks.parse(sample, now)
        assertEquals(listOf("A", "B"), m.tracks.map { it.letter })
        val a = m.tracks[0]
        assertEquals(4, a.coords.size)
        assertEquals(60.0, a.coords[0].lat!!, 1e-9); assertEquals(-20.0, a.coords[0].lon!!, 1e-9)
        assertEquals("ERAKA", a.points.first().name)
        assertEquals(9, a.westLevels.size); assertTrue(a.eastLevels.isEmpty()); assertEquals("WEST", a.direction)
        assertEquals(59.5, m.tracks[1].coords[0].lat!!, 1e-9)
        assertEquals(java.time.Instant.parse("2026-12-10T11:30:00Z").toEpochMilli(), m.validFromUtcMs)
        assertEquals(java.time.Instant.parse("2026-12-10T19:00:00Z").toEpochMilli(), m.validToUtcMs)
        assertEquals("344", m.tmi)
    }

    @Test fun natCrossing() {
        assertTrue(NatTracks.crossesNat(40.64, -73.78, 51.47, -0.45))
        assertTrue(!NatTracks.crossesNat(12.99, 80.17, 30.67, 76.79))
        // Chennai -> JFK via Europe crosses too.
        assertTrue(NatTracks.crossesNat(12.99, 80.17, 40.64, -73.78))
    }

    @Test fun parsesNmsJson() {
        val json = """[{"icao_id":"EGGX","condition_message":"NAT-1/2 TRACKS FLS 340/400 INCLUSIVE\r\nDEC 09/1130Z TO DEC 09/1900Z\r\nPART ONE OF TWO PARTS-\r\nA GOMUP 59/20 61/30 6130/40 60/50 URTAK\r\nEAST LVLS NIL\r\nWEST LVLS 350 360 370 380 390 400\r\nEUR RTS WEST NIL\r\nNAR N876C N878C N892B-\r\nEND OF PART ONE OF TWO PARTS","part_no":1},
            {"condition_message":"NAT-2/2 TRACKS\r\nDEC 09/1130Z TO DEC 09/1900Z\r\nC PIKIL 57/20 59/30 5930/40 58/50 DORYY\r\nEAST LVLS NIL\r\nWEST LVLS 340 350\r\nREMARKS.\r\n1. TMI IS 343.\r\n"}]"""
        val m = NatTracks.parse(json, java.time.Instant.parse("2026-12-09T10:00:00Z").toEpochMilli())
        assertEquals(listOf("A", "C"), m.tracks.map { it.letter })
        assertEquals(61.5, m.tracks[0].coords[2].lat!!, 1e-9)
        assertEquals("URTAK", m.tracks[0].points.last().name)
        assertEquals(6, m.tracks[0].westLevels.size)
        assertEquals("343", m.tmi)
        assertEquals(java.time.Instant.parse("2026-12-09T19:00:00Z").toEpochMilli(), m.validToUtcMs)
    }
}
