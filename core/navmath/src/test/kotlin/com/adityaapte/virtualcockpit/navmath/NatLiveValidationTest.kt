package com.adityaapte.virtualcockpit.navmath

import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** NAT parser against the CURRENT FAA NAT message (NAT_HTML, fetched by the NAT workflow). */
class NatLiveValidationTest {
    @Test fun liveNat() {
        val path = System.getenv("NAT_HTML")
        assumeTrue("NAT_HTML not set", path != null && File(path).isFile)
        val m = NatTracks.parse(File(path!!).readText())
        val r = StringBuilder()
        r.appendLine("tracks=${m.tracks.size} tmi=${m.tmi} from=${m.validFromUtcMs?.let { java.time.Instant.ofEpochMilli(it) }} to=${m.validToUtcMs?.let { java.time.Instant.ofEpochMilli(it) }}")
        m.tracks.forEach { t -> r.appendLine("${t.letter} ${t.direction} ${t.route}  E${t.eastLevels} W${t.westLevels}") }
        File("build").mkdirs(); File("build/nat-report.txt").writeText(r.toString())
        assertTrue(m.tracks.size >= 2, "too few tracks: ${m.tracks.size}")
        assertTrue(m.tracks.all { it.coords.size >= 3 }, "track without enough coordinates")
        assertTrue(m.validFromUtcMs != null && m.validToUtcMs != null, "no validity")
    }
}
