package com.adityaapte.virtualcockpit.navmath

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.test.Test

/**
 * Replays real recordings (folders of seg_*.csv.gz) through the attitude logic and prints, per flight, the
 * roll the app logged against the roll the new logic would show: GPS track only through [GpsAttitudeEstimator]
 * and the shared [AttitudeFilter], sampled at each NAV row. Recordings are private location tracks and never
 * live in the repo: point VC_FLIGHTS at a folder of flight folders (or one flight folder) to run it; without
 * it the test does nothing.
 */
class AttitudeReplayTest {
    private class Stats(val name: String) {
        val v = ArrayList<Pair<Double, Double>>() // (t s, roll)
        fun add(t: Double, r: Double?) { if (r != null) v.add(t to r) }
        fun line(): String {
            val rates = v.zipWithNext().filter { (a, b) -> b.first > a.first }.map { (a, b) -> abs(b.second - a.second) / (b.first - a.first) }.sorted()
            fun q(p: Double) = if (rates.isEmpty()) Double.NaN else rates[((rates.size - 1) * p).toInt()]
            val lo = v.minOfOrNull { it.second } ?: Double.NaN; val hi = v.maxOfOrNull { it.second } ?: Double.NaN
            return "%-16s roll %6.1f..%5.1f  rate p50 %5.2f p90 %5.2f p99 %5.1f max %5.0f deg/s  rows >10 deg/s %d"
                .format(name, lo, hi, q(0.5), q(0.9), q(0.99), q(1.0), rates.count { it > 10.0 })
        }
    }

    @Test fun replayRecordedFlights() {
        val root = System.getenv("VC_FLIGHTS")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val dirs = if (root.listFiles { f -> f.name.endsWith(".csv.gz") }!!.isNotEmpty()) listOf(root)
            else root.listFiles { f -> f.isDirectory }!!.sortedBy { it.name }
        for (dir in dirs) {
            val est = GpsAttitudeEstimator()
            val filter = AttitudeFilter()
            val logged = Stats("logged"); val raw = Stats("GPS only"); val shown = Stats("GPS + filter")
            var takeoff: Long? = null; var landing: Long? = null
            for (seg in dir.listFiles { f -> f.name.endsWith(".csv.gz") }!!.sortedBy { it.name }) {
                val lines = runCatching { GZIPInputStream(seg.inputStream()).bufferedReader().readLines() }.getOrElse { emptyList() }
                for (line in lines) {
                    val c = line.split(',')
                    when (c[0]) {
                        "EVT" -> when (c.getOrNull(2)) {
                            "takeoff" -> takeoff = c[1].toLongOrNull()
                            "landing" -> landing = c[1].toLongOrNull()
                        }
                        "FIX" -> if (c.getOrNull(3) == "gps") {
                            val t = (c[1].toLongOrNull() ?: continue) / 1000.0
                            val spd = c.getOrNull(10)?.toDoubleOrNull() ?: continue
                            val brg = c.getOrNull(12)?.toDoubleOrNull()
                            val bAcc = c.getOrNull(13)?.toDoubleOrNull()
                            val trk = if (brg != null && spd > 5.0) brg else null
                            est.onFix(t, spd, trk, 0.0, trackOk = bAcc == null || bAcc <= 5.0)
                            filter.setTarget(est.pitchDeg(t) ?: 2.5, est.bankDeg(t) ?: 0.0, t)
                        }
                        "NAV" -> {
                            val tMs = c[1].toLongOrNull() ?: continue
                            val to = takeoff; val ld = landing
                            if (to == null || tMs < to || (ld != null && tMs > ld)) continue
                            val t = tMs / 1000.0
                            logged.add(t, c.getOrNull(4)?.toDoubleOrNull())
                            raw.add(t, est.bankDeg(t))
                            shown.add(t, filter.sample(t)?.rollDeg)
                        }
                    }
                }
            }
            println("== ${dir.name} (airborne rows)")
            println(logged.line()); println(raw.line()); println(shown.line())
        }
    }
}
