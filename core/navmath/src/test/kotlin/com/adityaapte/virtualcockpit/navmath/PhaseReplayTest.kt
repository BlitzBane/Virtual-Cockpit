package com.adityaapte.virtualcockpit.navmath

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.test.Test

/**
 * Replays real recordings (folders of seg_*.csv.gz) through [LandingRollTracker] + [PhaseMachine] and
 * prints the phase timeline. Recordings are private location tracks and never live in the repo: point
 * VC_FLIGHTS at a folder of flight folders to run it; without it the test does nothing.
 */
class PhaseReplayTest {
    @Test fun replayRecordedFlights() {
        val root = System.getenv("VC_FLIGHTS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        for (dir in root.listFiles { f -> f.isDirectory }!!.sortedBy { it.name }) {
            val m = PhaseMachine()
            val lr = LandingRollTracker()
            var t0: Long? = null
            println("== ${dir.name}")
            val segs = dir.listFiles { f -> f.name.endsWith(".csv.gz") }!!.sortedBy { it.name }
            for (seg in segs) {
                val lines = runCatching { GZIPInputStream(seg.inputStream()).bufferedReader().readLines() }.getOrElse { emptyList() }
                for (line in lines) {
                    if (!line.startsWith("NAV,")) continue
                    val c = line.split(',')
                    if (c.size < 18) continue
                    val tMs = c[1].toLongOrNull() ?: continue
                    val start = t0 ?: tMs.also { t0 = it }
                    val t = (tMs - start) / 1000.0
                    val alt = c[14].toDoubleOrNull(); val vs = c[16].toDoubleOrNull(); val gs = c[17].toDoubleOrNull()
                    val roll = lr.update(t, gs, vs, alt)
                    m.update(t, gs, vs, alt, false, roll)?.let { (p, n) ->
                        println("%6.0f s  %-9s -> %-9s  alt %6.0f  gs %5.0f  vs %6.0f".format(t, p, n, alt ?: -1.0, gs ?: -1.0, vs ?: 0.0))
                    }
                }
            }
        }
    }
}
