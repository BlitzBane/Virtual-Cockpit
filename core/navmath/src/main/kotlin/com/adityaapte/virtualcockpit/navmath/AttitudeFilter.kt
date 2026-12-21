package com.adityaapte.virtualcockpit.navmath

import kotlin.math.exp

/**
 * The one display attitude every view shows (PFD, HUD, spot view), so they all move together and smoothly.
 *
 * Targets arrive at the GPS rate (about 1 Hz) from the flight data; views [sample] it at frame time. The shown
 * value follows the target with a first-order lag of [tauS] and never moves faster than [maxRollRateDps] /
 * [maxPitchRateDps], so a noisy GPS turn rate can no longer flick the horizon (MAA-BOM recording, 19 Dec:
 * roll steps of up to 52 deg between two 0.2 s rows). An airliner rolls at about 3-5 deg/s, so 6 deg/s keeps
 * real roll-ins intact.
 *
 * A null target (no attitude source) shows nothing; when a target comes back the display starts from wings
 * level and eases in. Thread-safe: targets come from sensor threads, samples from the UI thread.
 * Time is in seconds on one monotonic clock (elapsedRealtimeNanos / 1e9 on Android).
 */
class AttitudeFilter(
    private val tauS: Double = 0.7,
    private val maxRollRateDps: Double = 6.0,
    private val maxPitchRateDps: Double = 3.0,
    /** A gap longer than this (app paused, no samples) is not integrated: the display jumps to the target. */
    private val maxGapS: Double = 5.0,
) {
    data class Attitude(val pitchDeg: Double, val rollDeg: Double)

    private var tgtPitch: Double? = null
    private var tgtRoll: Double? = null
    private var pitch = 0.0
    private var roll = 0.0
    private var shown = false
    private var lastT: Double? = null

    @Synchronized
    fun reset() {
        tgtPitch = null; tgtRoll = null; shown = false; lastT = null; pitch = 0.0; roll = 0.0
    }

    /** New target attitude at time [tS]; nulls mean no attitude available. */
    @Synchronized
    fun setTarget(pitchDeg: Double?, rollDeg: Double?, tS: Double) {
        advance(tS)
        if (pitchDeg == null || rollDeg == null) {
            tgtPitch = null; tgtRoll = null; shown = false
            return
        }
        if (!shown) {
            // Back from no attitude: start level and ease into the target.
            pitch = 0.0; roll = 0.0; shown = true; lastT = tS
        }
        tgtPitch = pitchDeg; tgtRoll = rollDeg
    }

    /** The attitude to draw at time [tS], or null when there is none. */
    @Synchronized
    fun sample(tS: Double): Attitude? {
        advance(tS)
        return if (shown) Attitude(pitch, roll) else null
    }

    private fun advance(tS: Double) {
        val prev = lastT
        if (prev == null) { lastT = tS; return }
        if (tS <= prev) return
        lastT = tS
        val tp = tgtPitch ?: return
        val tr = tgtRoll ?: return
        if (!shown) return
        val dt = tS - prev
        if (dt > maxGapS) { pitch = tp; roll = tr; return }
        val a = 1.0 - exp(-dt / tauS)
        roll += (a * (tr - roll)).coerceIn(-maxRollRateDps * dt, maxRollRateDps * dt)
        pitch += (a * (tp - pitch)).coerceIn(-maxPitchRateDps * dt, maxPitchRateDps * dt)
    }
}
