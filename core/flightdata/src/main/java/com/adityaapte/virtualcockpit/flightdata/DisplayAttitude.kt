package com.adityaapte.virtualcockpit.flightdata

import android.os.SystemClock
import com.adityaapte.virtualcockpit.navmath.AttitudeFilter

/**
 * The one smoothed GPS attitude that every view draws (PFD, HUD, spot view), sampled at frame time.
 * [FlightDataSource] feeds the targets; [NavData.pitchDeg] / [NavData.rollDeg] stay the unsmoothed targets for
 * logic, callouts and the recorder. Phone-sensor attitude (SENSORS) is drawn as it comes and does not pass here.
 */
object DisplayAttitude {
    val filter = AttitudeFilter()

    fun nowS(): Double = SystemClock.elapsedRealtimeNanos() / 1e9

    /** [n] with its GPS attitude replaced by the smoothed display attitude. Other sources pass unchanged. */
    fun apply(n: NavData, tS: Double = nowS()): NavData {
        if (n.attitudeSource != AttitudeSource.GPS) return n
        val a = filter.sample(tS) ?: return n
        return n.copy(pitchDeg = a.pitchDeg, rollDeg = a.rollDeg)
    }
}
