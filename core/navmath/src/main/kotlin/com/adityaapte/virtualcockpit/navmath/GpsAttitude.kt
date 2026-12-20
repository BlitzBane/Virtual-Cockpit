package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.exp

const val G0 = 9.80665

/**
 * Bank angle of a coordinated (balanced) turn: tan(bank) = V * omega / g.
 * Uses ground speed for V, so wind adds a small error. Positive turn rate (right turn) gives right bank.
 */
fun coordinatedBankDeg(speedMps: Double, turnRateDps: Double): Double =
    Math.toDegrees(atan(speedMps * Math.toRadians(turnRateDps) / G0))

/** Flight-path angle (climb angle) from vertical and ground speed. */
fun flightPathAngleDeg(vsMps: Double, gsMps: Double): Double =
    Math.toDegrees(atan2(vsMps, gsMps))

/**
 * Rate of change of GPS track (deg/s, + = right), as the least-squares slope of the unwrapped
 * track over a short window. A slope over several fixes is much less noisy than a difference
 * of two fixes, at the cost of about half a window of lag.
 */
class TrackRateEstimator(
    private val windowS: Double = 3.0,
    private val maxGapS: Double = 3.0,
    private val minSpanS: Double = 0.8
) {
    private val t = ArrayDeque<Double>()
    private val y = ArrayDeque<Double>()

    fun reset() {
        t.clear(); y.clear()
    }

    /** Add a fix; returns the current rate, or null until there is enough history. */
    fun update(trackDeg: Double, tS: Double): Double? {
        if (t.isNotEmpty() && (tS - t.last() > maxGapS || tS <= t.last())) {
            if (tS <= t.last()) return rate() // duplicate / out of order: ignore
            reset()
        }
        val unwrapped = if (y.isEmpty()) trackDeg else y.last() + angleDiff(trackDeg, wrap360(y.last()))
        t.addLast(tS); y.addLast(unwrapped)
        while (t.size > 2 && tS - t.first() > windowS) {
            t.removeFirst(); y.removeFirst()
        }
        return rate()
    }

    private fun rate(): Double? {
        if (t.size < 2 || t.last() - t.first() < minSpanS) return null
        val n = t.size
        val mt = t.sum() / n
        val my = y.sum() / n
        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dt = t[i] - mt
            num += dt * (y[i] - my)
            den += dt * dt
        }
        return if (den > 0) num / den else null
    }
}

/**
 * Attitude for a passenger in an airliner, with the phone in the hand.
 *
 * The phone's own tilt says nothing about the aircraft's attitude when it is hand-held, and in a
 * coordinated turn the accelerometer reads "level" anyway. So attitude is reconstructed from the
 * flight path:
 *  - bank from the turn rate (coordinated turn),
 *  - pitch from the flight-path angle plus a typical body angle (angle of attack + incidence).
 *
 * Turn rate comes from the GPS track. Between fixes the gyro's rotation about the world vertical
 * (independent of how the phone is held) carries it forward; a slowly adapting bias aligns the
 * gyro with GPS, and the gyro is ignored whenever it disagrees with GPS by more than
 * [maxDisagreeDps] (the hand turning the phone, not the aircraft turning).
 */
class GpsAttitudeEstimator(
    var bodyAngleDeg: Double = 2.5,
    private val gyroTauS: Double = 0.5,
    private val pitchTauS: Double = 1.0,
    private val maxDisagreeDps: Double = 3.0,
    private val staleS: Double = 3.0,
    private val biasGain: Double = 0.2,
    private val maxBiasDps: Double = 2.0,
    /** Below this ground speed GPS track and climb angle are noise: no GPS attitude (30 kt in, 25 kt out). */
    private val minSpeedMps: Double = 30.0 / MPS_TO_KT,
    private val dropSpeedMps: Double = 25.0 / MPS_TO_KT,
    /**
     * Most bank the gyro may add on top of the GPS turn rate (deg). The phone moving in the hand
     * shows as yaw rate; at airliner speed 3 deg/s of it was 35-53 deg of false bank in steady
     * cruise (15 Dec flight). The gyro may only lead GPS by this much bank plus [gyroLeadFraction]
     * of the GPS rate (so roll-ins are still followed quickly).
     */
    private val gyroBankCapDeg: Double = 4.0,
    private val gyroLeadFraction: Double = 0.75,
    /**
     * Let the phone's gyro carry the turn rate between fixes (BLEND). Off by default: the MAA-BOM recording
     * (19 Dec, phone in tabletop) showed the gyro added most of the roll jitter, with roll changing faster
     * than 10 deg/s in 1,797 rows against 217 from GPS track alone (Aditya: "all axes GPS driven").
     */
    var useGyro: Boolean = false,
    /** Largest bank shown (deg). An airliner rarely passes 30; GPS track noise gave 55 deg spikes on approach. */
    private val maxBankDeg: Double = 35.0,
) {
    /** True while fast enough for GPS-derived attitude to mean anything. */
    var fastEnough: Boolean = false
        private set

    private val trackRate = TrackRateEstimator()

    private var lastFixS: Double? = null
    private var speedMps: Double = 0.0
    private var gpsRateDps: Double? = null

    private var lastGyroS: Double? = null
    private var gyroLpDps: Double? = null
    private var biasDps = 0.0

    private var pitchLp: Double? = null
    private var lastPitchS: Double? = null

    /** Best current turn rate, deg/s, + = right. Null without a recent fix. */
    var turnRateDps: Double? = null
        private set

    /** True when the gyro is currently trusted (agrees with GPS). */
    var gyroInUse: Boolean = false
        private set

    fun reset() {
        trackRate.reset()
        lastFixS = null; gpsRateDps = null; speedMps = 0.0; fastEnough = false
        lastGyroS = null; gyroLpDps = null; biasDps = 0.0
        pitchLp = null; lastPitchS = null
        turnRateDps = null; gyroInUse = false
    }

    /**
     * A GNSS fix. [trackDeg] null when not moving fast enough for a meaningful track. [trackOk] false when
     * the fix reports a poor bearing accuracy: the track is skipped (the turn rate keeps its last value).
     */
    fun onFix(tS: Double, gsMps: Double, trackDeg: Double?, vsMps: Double?, trackOk: Boolean = true) {
        lastFixS = tS
        speedMps = gsMps
        val wasFast = fastEnough
        fastEnough = if (fastEnough) gsMps >= dropSpeedMps else gsMps >= minSpeedMps
        if (!fastEnough) { pitchLp = null; lastPitchS = null }
        if (fastEnough && !wasFast) trackRate.reset()
        gpsRateDps = when {
            trackDeg == null -> { trackRate.reset(); 0.0 }
            trackOk -> trackRate.update(trackDeg, tS)
            else -> gpsRateDps
        }

        val gps = gpsRateDps
        val gyro = gyroLpDps
        if (gps != null && gyro != null) {
            val err = (gps - gyro) - biasDps
            biasDps = (biasDps + biasGain * err).coerceIn(-maxBiasDps, maxBiasDps)
        }
        if (!useGyro || gyro == null || !gyroAgrees()) { turnRateDps = gps; if (!useGyro) gyroInUse = false }

        if (vsMps != null && fastEnough) {
            val target = flightPathAngleDeg(vsMps, gsMps) + bodyAngleDeg
            val prev = pitchLp
            val prevT = lastPitchS
            pitchLp = if (prev == null || prevT == null) target else {
                val a = 1.0 - exp(-(tS - prevT).coerceAtLeast(0.0) / pitchTauS)
                prev + a * (target - prev)
            }
            lastPitchS = tS
        }
    }

    /** Gyro rotation rate about the world vertical, deg/s, + = right (nose moving clockwise from above). */
    fun onGyro(tS: Double, worldYawRateDps: Double) {
        if (!useGyro) return
        val prevT = lastGyroS
        val prev = gyroLpDps
        gyroLpDps = if (prev == null || prevT == null || tS - prevT > 1.0) worldYawRateDps else {
            val a = 1.0 - exp(-(tS - prevT).coerceAtLeast(0.0) / gyroTauS)
            prev + a * (worldYawRateDps - prev)
        }
        lastGyroS = tS
        val gps = gpsRateDps ?: return
        if (gyroAgrees()) {
            val dev = gyroLpDps!! + biasDps - gps
            val cap = gyroCapDps(gps)
            turnRateDps = gps + dev.coerceIn(-cap, cap)
            gyroInUse = true
        } else {
            turnRateDps = gpsRateDps
            gyroInUse = false
        }
    }

    /** Largest gyro lead over the GPS rate (deg/s): [gyroBankCapDeg] of bank at this speed, plus a share of the GPS rate. */
    private fun gyroCapDps(gps: Double): Double {
        val v = speedMps.coerceAtLeast(10.0)
        val capBank = Math.toDegrees(G0 * kotlin.math.tan(Math.toRadians(gyroBankCapDeg)) / v)
        return capBank + gyroLeadFraction * abs(gps)
    }

    private fun gyroAgrees(): Boolean {
        val gps = gpsRateDps ?: return false
        val gyro = gyroLpDps ?: return false
        return abs(gyro + biasDps - gps) <= maxDisagreeDps
    }

    fun isValid(nowS: Double): Boolean {
        val f = lastFixS ?: return false
        return fastEnough && nowS - f <= staleS && turnRateDps != null
    }

    /** Bank, degrees, + = right wing down. Null when invalid. */
    fun bankDeg(nowS: Double): Double? {
        if (!isValid(nowS)) return null
        val r = turnRateDps ?: return null
        return coordinatedBankDeg(speedMps, r).coerceIn(-maxBankDeg, maxBankDeg)
    }

    /** Pitch estimate, degrees, + = nose up. Null when invalid or no vertical speed yet. */
    fun pitchDeg(nowS: Double): Double? {
        if (!isValid(nowS)) return null
        return pitchLp?.coerceIn(-30.0, 30.0)
    }
}
