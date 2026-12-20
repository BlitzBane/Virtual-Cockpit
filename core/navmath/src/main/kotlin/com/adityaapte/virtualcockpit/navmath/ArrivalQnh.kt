package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs

/**
 * QNH after landing (Aditya, MAA-BOM 19 Dec: the altimeter kept Chennai's 1014.6 hPa and read -18 ft at BOM).
 *
 * On landing the QNH set at the departure becomes stale. A new one comes, in this order, from:
 *  1. the arrival airport's METAR (fresh, within [MetarQnh] range),
 *  2. the field elevation: the barometer while stopped on the ground at the arrival airport, set so the
 *     altimeter reads the field elevation plus the phone's height above the ground,
 *  3. the GPS auto-QNH (stationary, good vertical accuracy) as before.
 * GPS heights can be well off on the ground (MSL read 0-3 m at BOM, about 10 m below the field), so the field
 * elevation comes ahead of GPS. A QNH set by hand is never replaced by itself: it is flagged and the pilot
 * gets a one-tap reset.
 */
object ArrivalQnh {
    /** Height of the phone above the ground in an airliner cabin (cabin floor plus a seat), metres. */
    const val PHONE_ABOVE_FIELD_M = 4.0
    /** Largest change taken from the field elevation or GPS; a bigger one only from a METAR. */
    const val MAX_NON_METAR_CHANGE_HPA = 15.0
    /** A QNH set further than this from where the aircraft is now belongs to another airport. */
    const val FAR_NM = 15.0

    /** QNH that makes the altimeter read [fieldElevM] + [aboveFieldM] at station pressure [pressureHpa]. */
    fun fieldQnhHpa(pressureHpa: Double, fieldElevM: Double, aboveFieldM: Double = PHONE_ABOVE_FIELD_M): Double =
        qnhFor(pressureHpa, fieldElevM + aboveFieldM)

    /** True when a new automatic QNH may replace [oldHpa]: in range, and a big jump only from a METAR. */
    fun acceptable(newHpa: Double, oldHpa: Double, fromMetar: Boolean): Boolean {
        if (newHpa !in 900.0..1100.0) return false
        return fromMetar || abs(newHpa - oldHpa) <= MAX_NON_METAR_CHANGE_HPA
    }

    /**
     * True when the QNH was set for another place: before the last take-off, or more than [FAR_NM] from here.
     * Times in the same clock (ms), positions in degrees; missing values do not count as evidence.
     */
    fun fromElsewhere(
        setAtMs: Long?, takeoffAtMs: Long?,
        setLat: Double?, setLon: Double?, lat: Double?, lon: Double?,
    ): Boolean {
        if (setAtMs != null && takeoffAtMs != null && setAtMs < takeoffAtMs) return true
        if (setLat != null && setLon != null && lat != null && lon != null && distanceNm(setLat, setLon, lat, lon) > FAR_NM) return true
        return false
    }
}

/**
 * True once the barometer has been steady for [windowS] seconds: every sample in the window within
 * [maxRangeHpa] (cabin depressurised, doors or outflow valve open, not moving vertically).
 */
class PressureSteadiness(private val windowS: Double = 30.0, private val maxRangeHpa: Double = 0.3) {
    private val samples = ArrayDeque<Pair<Double, Double>>()

    fun reset() = samples.clear()

    fun add(tS: Double, hpa: Double) {
        if (samples.isNotEmpty() && tS < samples.last().first) samples.clear()
        samples.addLast(tS to hpa)
        while (samples.size > 2 && tS - samples.first().first > windowS * 1.5) samples.removeFirst()
    }

    /** Median pressure over the last [windowS] when steady and the window is full, else null. */
    fun steadyHpa(nowS: Double): Double? {
        val w = samples.filter { nowS - it.first <= windowS }
        if (w.size < 5) return null
        if (samples.first().first > nowS - windowS * 0.95) return null
        val ps = w.map { it.second }
        if (ps.max() - ps.min() > maxRangeHpa) return null
        return ps.sorted()[ps.size / 2]
    }
}
