package com.adityaapte.virtualcockpit.flightdata

import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.navmath.MPS_TO_KT

enum class MountStyle { FLAT, UPRIGHT }
enum class MountMode { AUTO, FLAT, UPRIGHT }

enum class NavSource { HDG, GPS }

/**
 * Where the attitude (pitch/bank) comes from.
 * GPS (default): turn rate and flight-path angle from GPS only, so how the phone is held never matters.
 * BLEND: GPS with the phone's gyro filling in between fixes (quicker roll-in; for a phone in a fixed mount).
 * SENSORS: the phone's own tilt (fixed mount only).
 * AUTO (GPS above 40 kt, else sensors) was removed; a stored AUTO reads as GPS.
 */
enum class AttitudeMode { GPS, BLEND, SENSORS }
enum class AttitudeSource { GPS, SENSORS, NONE }

data class Waypoint(
    val ident: String,   // ICAO/IATA
    val name: String,
    val lat: Double,
    val lon: Double
)

data class DirectToPlan(
    val from: Waypoint? = null,
    val to: Waypoint? = null,
    val isActive: Boolean = false,
    /** Airway fixes between [from] and [to] (empty = straight line). */
    val via: List<Waypoint> = emptyList(),
    /** Index of the leg being flown: leg i goes from points[i] to points[i + 1]. */
    val leg: Int = 0,
    /** Departure procedure picked on FMS › PROC (SID fixes or a typical departure track), flown after [from]. */
    val sid: List<Waypoint> = emptyList(),
    /** Arrival procedure picked on FMS › PROC (STAR / approach fixes or a typical arrival), flown before [to]. */
    val star: List<Waypoint> = emptyList(),
) {
    /**
     * Departure, departure procedure, airway fixes, arrival procedure, destination. Airway fixes that lie
     * inside the procedures (closer to the airport than the SID's last / the STAR's first point) are
     * dropped, so the route joins the procedure's end instead of doubling back.
     */
    val points: List<Waypoint> by lazy { buildPoints() }
    private fun buildPoints(): List<Waypoint> {
        if (from == null || to == null) return listOfNotNull(from) + listOfNotNull(to)
        val sidEnd = sid.lastOrNull()?.let { com.adityaapte.virtualcockpit.navmath.distanceNm(from.lat, from.lon, it.lat, it.lon) }
        val starStart = star.firstOrNull()?.let { com.adityaapte.virtualcockpit.navmath.distanceNm(to.lat, to.lon, it.lat, it.lon) }
        val mid = via.filter { w ->
            (sidEnd == null || com.adityaapte.virtualcockpit.navmath.distanceNm(from.lat, from.lon, w.lat, w.lon) > sidEnd) &&
                (starStart == null || com.adityaapte.virtualcockpit.navmath.distanceNm(to.lat, to.lon, w.lat, w.lon) > starStart) &&
                sid.none { it.ident == w.ident } && star.none { it.ident == w.ident }
        }
        return listOf(from) + sid + mid + star + to
    }
    private val inner: Boolean get() = from != null && to != null && (via.isNotEmpty() || sid.isNotEmpty() || star.isNotEmpty())
    private val safeLeg: Int get() = leg.coerceIn(0, (points.size - 2).coerceAtLeast(0))
    /** Start of the leg being flown (CDI reference). */
    val legFrom: Waypoint? get() = if (!inner) from else points[safeLeg]
    /** Fix the leg being flown goes to (bearing / distance / ETE target). */
    val legTo: Waypoint? get() = if (!inner) to else points[safeLeg + 1]
    /** True when the route has fixes between departure and destination (airways and/or procedures). */
    val hasAirways: Boolean get() = inner
}

data class GnssSat(
    val svid: Int,
    val constellation: Int,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val cn0DbHz: Float,
    val usedInFix: Boolean
)

data class NavData(
    // ---- GPS (raw) ----
    val lat: Double? = null,
    val lon: Double? = null,
    val speedMps: Double? = null,
    val trackDeg: Double? = null,           // GPS course over ground, TRUE
    val gpsAltitudeM: Double? = null,       // WGS-84 ellipsoid height (not MSL)
    val mslAltitudeM: Double? = null,       // height above mean sea level, when the device provides it
    val accuracyM: Double? = null,          // horizontal accuracy

    val verticalAccuracyM: Double? = null,
    val speedAccuracyMps: Double? = null,
    val bearingAccuracyDeg: Double? = null,
    val provider: String? = null,
    val fixTimeMs: Long? = null,            // elapsedRealtime of the fix

    /** True while the last fix is recent (under ~3 s old). Derived. */
    val gpsValid: Boolean = false,

    // ---- GNSS ----
    val satsInView: Int? = null,
    val satsUsed: Int? = null,
    val satellites: List<GnssSat> = emptyList(),

    // ---- Barometer ----
    val pressureHpa: Double? = null,
    val baroAltitudeM: Double? = null,      // altitude for the current QNH
    val qnhHpa: Double = 1013.25,
    val qnhSyncedToGps: Boolean = false,
    /**
     * Where the QNH came from: "GPS" (auto, from averaged stationary fixes), "METAR", "FIELD" (barometer set to
     * the arrival field elevation), "MANUAL", or "STORED" (last session).
     */
    val qnhSource: String = "STORED",
    /** The QNH was set for another airport (the departure) and has not been reset since landing: shown amber. */
    val qnhStale: Boolean = false,
    /** elapsedRealtime of the last QNH change, ms; null when not set this session. */
    val qnhSetAtMs: Long? = null,

    // ---- Altitude / vertical speed actually displayed (derived) ----
    val altitudeMode: AltitudeMode = AltitudeMode.AUTO,
    val altitudeSource: AltitudeSource = AltitudeSource.NONE,
    /** GPS lost in a pressurised cabin: the altitude is the last GPS value, held (shown amber). */
    val altitudeHeld: Boolean = false,
    /** Fast on the ground before the first climb (TakeoffRollTracker). */
    val takeoffRoll: Boolean = false,
    /** Level and braking hard after a descent (LandingRollTracker). */
    val landingRoll: Boolean = false,
    /** Flight phase from [com.adityaapte.virtualcockpit.navmath.PhaseMachine] (null before the first sample). */
    val phase: com.adityaapte.virtualcockpit.navmath.Phase? = null,
    val indicatedAltitudeFt: Double? = null,
    val baroVsiFpm: Double? = null,
    val gpsVsiFpm: Double? = null,
    val vsiFpm: Double? = null,

    // ---- Attitude ----
    /** Displayed attitude (derived from the selected source). */
    val pitchDeg: Double? = null,
    val rollDeg: Double? = null,
    /** Phone-sensor attitude (game rotation vector, mount-corrected). */
    val sensorPitchDeg: Double? = null,
    val sensorRollDeg: Double? = null,
    /** Attitude reconstructed from the GPS flight path (airliner / hand-held). */
    val gpsPitchDeg: Double? = null,
    val gpsBankDeg: Double? = null,
    val gpsTurnRateDps: Double? = null,
    val attitudeMode: AttitudeMode = AttitudeMode.GPS,
    val attitudeSource: AttitudeSource = AttitudeSource.NONE,

    // ---- Heading ----
    val magHeadingDeg: Double? = null,      // compass, MAGNETIC
    val declinationDeg: Double? = null,     // + east
    val headingMode: HeadingMode = HeadingMode.TRACK,
    val headingSource: HeadingSource = HeadingSource.NONE,
    /** Direction shown on the HSI, MAGNETIC (compass heading or GPS track converted). Derived. */
    val displayHeadingMagDeg: Double? = null,

    // ---- Mount selection ----
    val mountMode: MountMode = MountMode.AUTO,
    val mountStyle: MountStyle = MountStyle.FLAT,

    // ---- Nav mode / plan ----
    val navSource: NavSource = NavSource.HDG,
    val directTo: DirectToPlan = DirectToPlan(),

    // ---- Turn rate ----
    /** Displayed turn rate (derived). */
    val turnRateDps: Double? = null,        // deg/sec about world vertical, + = right
    /** Gyro turn rate about the world vertical, smoothed. */
    val gyroTurnRateDps: Double? = null,

    // ---- GNSS rate ----
    /** Achieved GNSS fix rate over the last few seconds, Hz. */
    val gpsRateHz: Double? = null,

    // ---- Recorder ----
    val recording: Boolean = false,

    // ---- Raw IMU vectors (nerd mode) ----
    val gyroX: Double? = null,
    val gyroY: Double? = null,
    val gyroZ: Double? = null,

    val accelX: Double? = null,
    val accelY: Double? = null,
    val accelZ: Double? = null,

    val gravityX: Double? = null,
    val gravityY: Double? = null,
    val gravityZ: Double? = null,

    val linAccX: Double? = null,
    val linAccY: Double? = null,
    val linAccZ: Double? = null,

    val magX: Double? = null,
    val magY: Double? = null,
    val magZ: Double? = null,

    // ---- Demo mode marker ----
    val isDemo: Boolean = false,
    /** Trajectory demos only: on the ground per the demo path, and height above the demo runway (m). */
    val demoOnGround: Boolean? = null,
    val demoAglM: Double? = null
) {
    /** Ground speed in knots, only while the GPS fix is current. */
    val groundSpeedKt: Double?
        get() = if (gpsValid) speedMps?.let { it * MPS_TO_KT } else null

    /** Track TRUE, only while the GPS fix is current. */
    val validTrackDeg: Double?
        get() = if (gpsValid) trackDeg else null
}
