package com.adityaapte.virtualcockpit.navmath

import kotlin.math.pow
import kotlin.math.sqrt

/** Cabin and GNSS diagnostics from phone sensors (experimental, for interest only). */
object Cabin {
    fun pressureAltitudeFt(hPa: Double): Double = (1 - (hPa / 1013.25).pow(0.190284)) * 145366.45
    fun isaPressureHpa(altFt: Double): Double = 1013.25 * (1 - altFt / 145366.45).coerceAtLeast(0.0).pow(1 / 0.190284)
    /** Cabin-to-outside pressure difference (psi) from the cabin reading and the aircraft's altitude. */
    fun diffPsi(cabinHpa: Double, aircraftAltFt: Double): Double = (cabinHpa - isaPressureHpa(aircraftAltFt)) * 0.0145038

    enum class Turb { SMOOTH, LIGHT, MODERATE, SEVERE }
    /** RMS of vertical-ish acceleration about 1 g (in g) over a window. */
    fun rmsG(samplesG: List<Double>): Double {
        if (samplesG.size < 2) return 0.0
        val m = samplesG.average()
        return sqrt(samplesG.sumOf { (it - m) * (it - m) } / samplesG.size)
    }
    fun turbulence(rmsG: Double): Turb = when { rmsG < 0.05 -> Turb.SMOOTH; rmsG < 0.15 -> Turb.LIGHT; rmsG < 0.30 -> Turb.MODERATE; else -> Turb.SEVERE }

    data class Sat(val azDeg: Double, val elDeg: Double, val cn0: Double)
    /**
     * Which side of the cabin the phone is on: satellites on the far side are blocked by the
     * fuselage, so the window side sees them stronger. Uses satellites below 45 deg elevation.
     * Returns (side "LEFT"/"RIGHT"/null, mean C/N0 left, mean C/N0 right).
     */
    fun windowSide(sats: List<Sat>, trackDeg: Double): Triple<String?, Double?, Double?> {
        val low = sats.filter { it.elDeg in 5.0..45.0 && it.cn0 > 0 }
        fun rel(a: Double) = ((a - trackDeg + 540) % 360) - 180
        val l = low.filter { rel(it.azDeg) in -160.0..-20.0 }.map { it.cn0 }
        val r = low.filter { rel(it.azDeg) in 20.0..160.0 }.map { it.cn0 }
        val ml = l.takeIf { it.size >= 2 }?.average(); val mr = r.takeIf { it.size >= 2 }?.average()
        val side = if (ml != null && mr != null && kotlin.math.abs(ml - mr) >= 4.0) (if (mr > ml) "RIGHT" else "LEFT") else null
        return Triple(side, ml, mr)
    }
}

/**
 * GNSS interference watch: a sudden drop of the strongest signals against their recent baseline,
 * a collapse of satellites in use, or an impossible position jump. Advisory only.
 */
class InterferenceWatch(private val baselineMs: Long = 120_000) {
    private val hist = ArrayDeque<Pair<Long, Double>>()
    private var maxUsed = 0
    private var last: Triple<Long, Double, Double>? = null
    var reason: String? = null; private set

    fun onSats(tMs: Long, cn0s: List<Double>, used: Int) {
        val top = cn0s.sortedDescending().take(4).takeIf { it.size >= 4 }?.average() ?: return
        while (hist.isNotEmpty() && hist.first().first < tMs - baselineMs) hist.removeFirst()
        val base = hist.map { it.second }.takeIf { it.size >= 10 }?.sorted()?.let { it[it.size / 2] }
        hist.addLast(tMs to top)
        maxUsed = maxOf(maxUsed, used)
        reason = when {
            base != null && top < base - 10 -> "GNSS signals ${"%.0f".format(base - top)} dB below normal"
            maxUsed >= 8 && used in 0..3 -> "Satellites in use fell to $used"
            else -> reason?.takeIf { it.startsWith("Position jump") }
        }
    }

    fun onFix(tMs: Long, lat: Double, lon: Double) {
        last?.let { (t0, la0, lo0) ->
            val dt = (tMs - t0) / 3_600_000.0
            if (dt > 0 && distanceNm(la0, lo0, lat, lon) / dt > 1500) reason = "Position jump (${"%.0f".format(distanceNm(la0, lo0, lat, lon))} NM)"
            else if (reason?.startsWith("Position jump") == true) reason = null
        }
        last = Triple(tMs, lat, lon)
    }
}
