package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.exp

/**
 * Alpha-beta (Benedict-Bordner) filter for altitude and vertical speed.
 * Feed raw altitude samples (metres) with a monotonic timestamp (seconds).
 * The gain comes from [timeConstantS] and the sample interval, so the filter behaves
 * the same at 5 Hz (GPS) and 25 Hz (barometer). Larger = smoother but slower.
 */
class VerticalFilter(
    private val timeConstantS: Double,
    private val maxGapS: Double = 3.0
) {
    var altitudeM: Double? = null
        private set
    var rateMps: Double = 0.0
        private set
    private var lastT: Double? = null

    fun reset() {
        altitudeM = null
        rateMps = 0.0
        lastT = null
    }

    fun update(rawAltM: Double, tS: Double) {
        val prevT = lastT
        val prevAlt = altitudeM
        if (prevT == null || prevAlt == null || tS - prevT > maxGapS) {
            altitudeM = rawAltM
            rateMps = 0.0
            lastT = tS
            return
        }
        val dt = tS - prevT
        if (dt <= 0.0) return
        lastT = tS

        val alpha = 1.0 - exp(-dt / timeConstantS)
        val beta = alpha * alpha / (2.0 - alpha)

        val predicted = prevAlt + rateMps * dt
        val residual = rawAltM - predicted
        altitudeM = predicted + alpha * residual
        rateMps += (beta / dt) * residual
    }

    /** Vertical speed in ft/min, with a dead band so a parked phone reads 0. Null before the first sample. */
    fun vsiFpm(deadBandFpm: Double = 40.0): Double? {
        if (altitudeM == null) return null
        val v = rateMps * MPS_TO_FPM
        return if (abs(v) < deadBandFpm) 0.0 else v
    }
}
