package com.adityaapte.virtualcockpit.navmath

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class Arinc424Test {
    // Record layouts as in the FAA CIFP (public domain).
    private val lines = listOf(
        "SUSAEAENRT   AAARG K 0    W   B N32413827W078030466                       W0094     NAR           AAARG                    271802605",
        "SUSAD        ABI   K4011370VTHW N32285279W099514843    N32285279W099514843E0100018092     NARABILENE                       249571810",
        "SUSAP KJFKK6GRW04L   0120790440 N40372318W073470505         -0028300012046057200IIHIQ1                                     313171709",
        "SUSAP KJFKK6FI04L  I      010AROKEK6PC0E  I    IF IHIQK6      22380125        PI  J 020000150018000                 0 NS   310431808",
        "SUSAP KJFKK6FI04L  I      020KRSTLK6PC0E  F    CF IHIQK6      2238006504400060PI  H 0150001500            JFK   K6D 0 NS   310442006",
        "SUSAP KJFKK6FI04L  I      030RW04LK6PG0GY M    CF IHIQK6      2238002004400045PI    00069             -300          0 NS   310452308",
    )

    @Test fun fixesAndProcedures() {
        val f = lines.mapNotNull { Arinc424.parseFix(it) }
        assertEquals(listOf("AAARG", "ABI", "RW04L"), f.map { it.ident })
        assertEquals(32.693964, f[0].lat, 1e-5); assertEquals(-78.051296, f[0].lon, 1e-5)
        assertEquals(40.623106, f[2].lat, 1e-5)
        val p = Arinc424.procedures(lines.asSequence())
        assertEquals(1, p.size)
        val ils = p[0]
        assertEquals("IAP", ils.kindName); assertEquals("I04L", ils.ident); assertEquals(listOf("AROKE", "KRSTL", "RW04L"), ils.legs.map { it.fix })
        assertEquals("CF", ils.legs[1].pathTerm)
        assertEquals("1500", assertNotNull(Arinc424.altText(ils.legs[1])))
        assertEquals("≥2000", Arinc424.altText(ils.legs[0]))
        assertEquals(44.0, ils.legs[1].courseDeg!!, 1e-9)
    }
}
