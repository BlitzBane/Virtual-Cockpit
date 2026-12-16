package com.adityaapte.virtualcockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetarQnhTest {
    @Test fun readsHpaAndInHg() {
        assertEquals(1009.0, MetarQnh.parse("VOMM 160630Z 09008KT 6000 FEW020 29/22 Q1009 NOSIG")!!, 1e-9)
        assertEquals(1013.2, MetarQnh.parse("KJFK 160651Z 31012KT 10SM FEW250 M02/M14 A2992 RMK AO2")!!, 0.1)
        assertNull(MetarQnh.parse("VOMM 160630Z 09008KT 6000 FEW020 29/22 NOSIG"))
        assertNull(MetarQnh.parse("EGLL 160650Z AUTO 25010KT 9999 NCD 08/04 Q0000"))
    }
}
