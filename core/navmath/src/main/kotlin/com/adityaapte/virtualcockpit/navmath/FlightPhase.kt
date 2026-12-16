package com.adityaapte.virtualcockpit.navmath

/**
 * Basic live take-off / landing detection from GPS ground speed, for marks in the flight log.
 *
 * Take-off: ground speed at or above [takeoffKt] for [holdS] seconds; the event time is the first
 * fix of that run (the roll through [takeoffKt]). Landing: once airborne, ground speed below
 * [landedKt] for [landedHoldS] seconds; the event time is the first slow fix. A gap in fixes
 * longer than [maxGapS] restarts the current run, so a dropout never fakes an event.
 * Thresholds suit airliners and light aircraft alike (both rotate well above 50 kt and taxi below 30).
 */
class FlightPhaseDetector(
    private val takeoffKt: Double = 50.0,
    private val holdS: Double = 10.0,
    private val landedKt: Double = 30.0,
    private val landedHoldS: Double = 20.0,
    private val maxGapS: Double = 5.0,
) {
    enum class Event { TAKEOFF, LANDING }
    data class Mark(val event: Event, val utcMs: Long, val lat: Double, val lon: Double)

    var airborne = false
        private set
    private var runStart: Mark? = null
    private var lastMs: Long? = null

    /** Feed every GPS fix; returns a mark when take-off or landing is confirmed. */
    fun onFix(utcMs: Long, lat: Double, lon: Double, groundSpeedKt: Double?): Mark? {
        val gap = lastMs?.let { (utcMs - it) / 1000.0 > maxGapS } ?: false
        lastMs = utcMs
        if (gap) runStart = null
        val gs = groundSpeedKt ?: run { runStart = null; return null }
        val candidate = if (airborne) gs < landedKt else gs >= takeoffKt
        if (!candidate) { runStart = null; return null }
        val start = runStart ?: Mark(if (airborne) Event.LANDING else Event.TAKEOFF, utcMs, lat, lon).also { runStart = it }
        val need = if (airborne) landedHoldS else holdS
        if ((utcMs - start.utcMs) / 1000.0 >= need) {
            airborne = !airborne
            runStart = null
            return start
        }
        return null
    }
}
