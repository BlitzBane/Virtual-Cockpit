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

class CloudWxTest {
    @org.junit.Test fun layersFromMetar() {
        val l = CloudWx.parse("VOMM 161200Z 09010KT 6000 FEW015 SCT025TCU BKN080 Q1012 NOSIG")!!
        org.junit.Assert.assertEquals(listOf("cumulus", "towering_cumulus", "altostratus"), l.map { it.type })
        org.junit.Assert.assertEquals(2500, l[1].baseFt)
        org.junit.Assert.assertTrue(CloudWx.parse("EGLL 161150Z 27008KT CAVOK 08/02 Q1020")!!.isEmpty())
        org.junit.Assert.assertEquals(null, CloudWx.parse("XXXX 161150Z 27008KT 9999 08/02 Q1020"))
        org.junit.Assert.assertEquals("fog_bank", CloudWx.parse("VIDP 160030Z 00000KT 0050 FG VV001 07/07 Q1018")!!.last().type)
    }
}
