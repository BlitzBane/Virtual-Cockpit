package com.adityaapte.virtualcockpit.navmath

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * ENR 4.4 parser and airway routing against the CURRENT AAI eAIP text (AD2_TEXT_DIR/ENR44.txt,
 * fetched by the "AAI AD 2 live validation" workflow; never committed). Writes only parsed facts
 * (counts, computed routes) to build/enr44-report.txt.
 */
class Enr44LiveValidationTest {
    private val airports = mapOf(
        "VOMM" to (12.9900 to 80.1693), "VICG" to (30.6735 to 76.7885), "VABB" to (19.0887 to 72.8679),
        "VIDP" to (28.5665 to 77.1031), "VOBL" to (13.1979 to 77.7063), "VECC" to (22.6547 to 88.4467),
        "VOHS" to (17.2313 to 78.4298), "VAAH" to (23.0772 to 72.6347), "VOCI" to (10.1520 to 76.4019), "VEGT" to (26.1061 to 91.5859),
    )

    @Test fun liveEnr44() {
        val dir = System.getenv("AD2_TEXT_DIR")
        assumeTrue("AD2_TEXT_DIR not set", dir != null)
        val f = File(dir, "ENR44.txt")
        assumeTrue("$f missing", f.isFile)
        val pts = Enr44Parser.parse(f.readText())
        val net = AirwayNetwork(pts)
        val report = StringBuilder()
        report.appendLine("points=${pts.size} airways=${net.airways.size} withoutAirway=${pts.count { it.airways.isEmpty() }}")
        report.appendLine("largest airways: " + net.airways.entries.sortedByDescending { it.value.size }.take(8).joinToString { "${it.key}(${it.value.size})" })
        assertTrue("too few points: ${pts.size}", pts.size > 400)
        assertTrue("too few airways: ${net.airways.size}", net.airways.size > 40)
        val pairs = listOf("VOMM" to "VICG", "VABB" to "VIDP", "VOBL" to "VECC", "VOHS" to "VAAH", "VOCI" to "VIDP", "VIDP" to "VEGT", "VICG" to "VOMM")
        var found = 0
        for ((a, b) in pairs) {
            val (la, lo) = airports.getValue(a); val (lb, ob) = airports.getValue(b)
            val r = net.route(la, lo, lb, ob)
            if (r == null) { report.appendLine("$a-$b: no route"); continue }
            found++
            var len = distanceNm(la, lo, r.first().lat, r.first().lon) + distanceNm(r.last().lat, r.last().lon, lb, ob)
            for (i in 0 until r.size - 1) len += distanceNm(r[i].lat, r[i].lon, r[i + 1].lat, r[i + 1].lon)
            report.appendLine("$a-$b: ${"%.0f".format(len)} NM vs direct ${"%.0f".format(distanceNm(la, lo, lb, ob))}: $a ${AirwayNetwork.routeString(r)} $b")
        }
        File("build").mkdirs()
        File("build/enr44-report.txt").writeText(report.toString())
        assertTrue("routes found for only $found of ${pairs.size} pairs", found >= pairs.size - 1)
        assertNotNull(net.route(12.99, 80.17, 30.67, 76.79))
    }
}
