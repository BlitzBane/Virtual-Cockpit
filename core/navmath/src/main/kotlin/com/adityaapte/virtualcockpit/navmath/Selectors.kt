package com.adityaapte.virtualcockpit.navmath

enum class AltitudeMode { AUTO, BARO, GPS }
enum class AltitudeSource { BARO, GPS, NONE }
/**
 * Heading reference. TRACK (GPS track, the default) or MAG (the phone's compass, only when picked).
 * AUTO (compass below 30 kt) was removed: the compass in a cabin was 5-14 deg off the track while taxiing at
 * BOM and jumped 6 deg at the switch (MAA-BOM recording, 19 Dec). A stored AUTO reads as TRACK.
 */
enum class HeadingMode { MAG, TRACK }
enum class HeadingSource { MAG, TRACK, NONE }

/**
 * Picks the altitude shown on the PFD.
 *
 * AUTO prefers the barometer (smooth, fast) while it agrees with GPS. In a pressurised
 * cabin the barometer reads cabin altitude, so once it drifts more than [switchToGpsFt]
 * away from GPS the selector moves to GPS, and only returns when they agree within [switchToBaroFt].
 * AUTO also moves to GPS as soon as the ground speed reaches [gpsAboveKt] (take-off roll), and only gives
 * the speed rule up below [baroBelowKt]: the cabin barometer lags the climb, so the 400 ft rule kept BARO
 * well into the climb and the aircraft drew on the runway while airborne, then jumped (Aditya, 21 Dec).
 */
class AltitudeSelector(
    private val switchToGpsFt: Double = 400.0,
    private val switchToBaroFt: Double = 200.0,
    private val gpsAboveKt: Double = 60.0,
    private val baroBelowKt: Double = 50.0
) {
    /** Ground speed at or above [gpsAboveKt] seen, and not yet back below [baroBelowKt]. */
    var fast = false
        private set

    var current: AltitudeSource = AltitudeSource.NONE
        private set

    /**
     * Pressurised cabin seen: GPS and barometer disagreed by more than [switchToGpsFt]. While set, a GPS
     * dropout never falls back to the barometer (it reads cabin altitude: 6,470 ft at FL350 on the
     * 15 Dec flight). Cleared when both agree again (unpressurised, on the ground).
     */
    var pressurised = false
        private set

    /** Last GPS altitude seen, shown (as a hold) while GPS is lost in a pressurised cabin. */
    var lastGpsFt: Double? = null
        private set

    /** True when [select] returned GPS for a held last value, not a live one. */
    var holding = false
        private set

    /**
     * Forgets the cabin latch and the held GPS value. Called when DEMO starts or stops: demo altitudes
     * against the real barometer set the latch, and the last demo altitude was then "held" with no fix
     * (HUD showed ALT 500 GPS on the bench, Fold test build 240).
     */
    fun reset() { pressurised = false; lastGpsFt = null; holding = false; fast = false; current = AltitudeSource.NONE }

    fun select(mode: AltitudeMode, baroFt: Double?, gpsFt: Double?, gsKt: Double? = null): AltitudeSource {
        if (gsKt != null) { if (gsKt >= gpsAboveKt) fast = true else if (gsKt < baroBelowKt) fast = false }
        if (gpsFt != null) {
            lastGpsFt = gpsFt
            if (baroFt != null) {
                val d = kotlin.math.abs(baroFt - gpsFt)
                if (d > switchToGpsFt) pressurised = true else if (d < switchToBaroFt) pressurised = false
            }
        }
        holding = gpsFt == null && pressurised && lastGpsFt != null && mode != AltitudeMode.BARO
        if (holding) { current = AltitudeSource.GPS; return current }
        current = when (mode) {
            // A forced source that has no value falls back to the other one rather than showing
            // nothing; the display marks the fallback in amber (source differs from the mode).
            AltitudeMode.BARO -> if (baroFt != null) AltitudeSource.BARO else if (gpsFt != null) AltitudeSource.GPS else AltitudeSource.NONE
            AltitudeMode.GPS -> if (gpsFt != null) AltitudeSource.GPS else if (baroFt != null) AltitudeSource.BARO else AltitudeSource.NONE
            AltitudeMode.AUTO -> when {
                baroFt == null && gpsFt == null -> AltitudeSource.NONE
                baroFt == null -> AltitudeSource.GPS
                gpsFt == null -> AltitudeSource.BARO
                fast -> AltitudeSource.GPS
                else -> {
                    val diff = kotlin.math.abs(baroFt - gpsFt)
                    when (current) {
                        AltitudeSource.BARO -> if (diff > switchToGpsFt) AltitudeSource.GPS else AltitudeSource.BARO
                        AltitudeSource.GPS -> if (diff < switchToBaroFt) AltitudeSource.BARO else AltitudeSource.GPS
                        AltitudeSource.NONE -> if (diff < switchToBaroFt) AltitudeSource.BARO else AltitudeSource.GPS
                    }
                }
            }
        }
        return current
    }
}

/**
 * Smooths a change of altitude source: the shown altitude and VSI start where the old source left them and
 * ease onto the new source over [blendS] seconds, so the tapes and the 3D aircraft never jump at a switch.
 */
class AltitudeBlend(private val blendS: Double = 4.0) {
    private var source: AltitudeSource? = null
    private var lastAlt: Double? = null
    private var lastVsi: Double? = null
    private var altOffset = 0.0
    private var vsiOffset = 0.0
    private var startS = Double.NaN

    fun reset() { source = null; lastAlt = null; lastVsi = null; altOffset = 0.0; vsiOffset = 0.0; startS = Double.NaN }

    /** Returns the (altitude ft, VSI fpm) to show for [src]'s raw values at [nowS]. */
    fun update(nowS: Double, src: AltitudeSource, altFt: Double?, vsiFpm: Double?): Pair<Double?, Double?> {
        if (altFt == null) { source = src; lastAlt = null; lastVsi = vsiFpm; startS = Double.NaN; return null to vsiFpm }
        val prev = source
        if (prev != null && prev != src && prev != AltitudeSource.NONE && src != AltitudeSource.NONE && lastAlt != null) {
            // Start from what was shown, including any blend still running.
            altOffset = lastAlt!! - altFt
            vsiOffset = if (lastVsi != null && vsiFpm != null) lastVsi!! - vsiFpm else 0.0
            startS = nowS
        }
        source = src
        val k = if (startS.isNaN()) 0.0 else (1.0 - (nowS - startS) / blendS).coerceIn(0.0, 1.0)
        if (k == 0.0) startS = Double.NaN
        val alt = altFt + altOffset * k
        val vsi = vsiFpm?.let { it + vsiOffset * k }
        lastAlt = alt; lastVsi = vsi
        return alt to vsi
    }
}

/** Picks the direction shown on the HSI: the chosen reference, or NONE when it is not available. */
class HeadingSelector {
    var current: HeadingSource = HeadingSource.NONE
        private set

    fun select(mode: HeadingMode, magAvailable: Boolean, trackAvailable: Boolean): HeadingSource {
        current = when (mode) {
            HeadingMode.MAG -> if (magAvailable) HeadingSource.MAG else HeadingSource.NONE
            HeadingMode.TRACK -> if (trackAvailable) HeadingSource.TRACK else HeadingSource.NONE
        }
        return current
    }
}

/**
 * GPS track for the heading display, held when the aircraft is too slow for the track to mean anything
 * (below [minKt], or a poor bearing accuracy): parked at the gate the last taxi track stays up. Before the
 * first usable track there is none (TRK ---). [reset] drops it (demo start and stop).
 */
class TrackHold(private val minKt: Double = 3.0, private val maxBearingAccDeg: Double = 10.0) {
    var held: Double? = null
        private set

    fun reset() { held = null }

    /** [trackDeg] TRUE; returns the track to show (TRUE), or null when none has been usable yet. */
    fun update(trackDeg: Double?, gsKt: Double?, bearingAccDeg: Double?): Double? {
        if (trackDeg != null && gsKt != null && gsKt >= minKt && (bearingAccDeg == null || bearingAccDeg <= maxBearingAccDeg)) {
            held = trackDeg
        }
        return held
    }
}
