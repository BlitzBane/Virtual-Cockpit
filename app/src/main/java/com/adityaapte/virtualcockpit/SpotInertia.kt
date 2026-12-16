package com.adityaapte.virtualcockpit

import kotlin.math.abs
import kotlin.math.exp

/**
 * SPOT camera inertia (SPEC §5A.2), pure and JVM-tested: after a release the orbit keeps turning
 * with exponential friction ω(t) = ω0·e^(−t/τ) (τ = 325 ms) and stops below 2 °/s; zoom carries on
 * in log space with τ = 220 ms. Passing within ±4 % of 1× snaps to 1×.
 */
object SpotInertia {
    const val ORBIT_TAU_S = 0.325
    const val ZOOM_TAU_S = 0.220
    const val STOP_DEG_S = 2.0
    const val STOP_LNZ_S = 0.02
    /** Same touch-to-degree factors as the drag itself (px -> deg). */
    const val YAW_PER_PX = 0.25
    const val PITCH_PER_PX = 0.2

    fun decay(v: Double, dtS: Double, tauS: Double): Double = v * exp(-dtS / tauS)

    /** Total travel left in an exponential decay from velocity [v]: ∫ v·e^(−t/τ) dt = v·τ. */
    fun remaining(v: Double, tauS: Double): Double = v * tauS

    fun orbitStopped(yawDegS: Double, pitchDegS: Double) = abs(yawDegS) < STOP_DEG_S && abs(pitchDegS) < STOP_DEG_S

    /** Zoom factor to apply so a zoom near 1× lands exactly on 1× (null = leave it). */
    fun snapToOne(zoom: Double): Double? = if (zoom != 1.0 && abs(zoom - 1.0) <= 0.04) zoom else null
}
