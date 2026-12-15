package com.adityaapte.virtualcockpit.navmath

enum class AltitudeMode { AUTO, BARO, GPS }
enum class AltitudeSource { BARO, GPS, NONE }
enum class HeadingMode { AUTO, MAG, TRACK }
enum class HeadingSource { MAG, TRACK, NONE }

/**
 * Picks the altitude shown on the PFD.
 *
 * AUTO prefers the barometer (smooth, fast) while it agrees with GPS. In a pressurised
 * cabin the barometer reads cabin altitude, so once it drifts more than [switchToGpsFt]
 * away from GPS the selector moves to GPS, and only returns when they agree within [switchToBaroFt].
 */
class AltitudeSelector(
    private val switchToGpsFt: Double = 400.0,
    private val switchToBaroFt: Double = 200.0
) {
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
    fun reset() { pressurised = false; lastGpsFt = null; holding = false; current = AltitudeSource.NONE }

    fun select(mode: AltitudeMode, baroFt: Double?, gpsFt: Double?): AltitudeSource {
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
 * Picks the direction shown on the HSI.
 *
 * AUTO uses the compass on the ground and at low speed, and GPS track once moving faster than
 * [toTrackKt] (an airliner cabin disturbs the magnetometer, while GPS track is reliable).
 * Drops back to the compass below [toMagKt].
 */
class HeadingSelector(
    private val toTrackKt: Double = 30.0,
    private val toMagKt: Double = 20.0
) {
    var current: HeadingSource = HeadingSource.NONE
        private set

    fun select(mode: HeadingMode, magAvailable: Boolean, trackAvailable: Boolean, gsKt: Double?): HeadingSource {
        current = when (mode) {
            HeadingMode.MAG -> if (magAvailable) HeadingSource.MAG else HeadingSource.NONE
            HeadingMode.TRACK -> if (trackAvailable) HeadingSource.TRACK else HeadingSource.NONE
            HeadingMode.AUTO -> {
                val speed = gsKt ?: 0.0
                val wantTrack = if (current == HeadingSource.TRACK) speed >= toMagKt else speed >= toTrackKt
                when {
                    wantTrack && trackAvailable -> HeadingSource.TRACK
                    magAvailable -> HeadingSource.MAG
                    trackAvailable -> HeadingSource.TRACK
                    else -> HeadingSource.NONE
                }
            }
        }
        return current
    }
}
