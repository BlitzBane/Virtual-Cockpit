package com.adityaapte.virtualcockpit.flightdata

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.core.content.ContextCompat
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.AltitudeSelector
import com.adityaapte.virtualcockpit.navmath.AltitudeSource
import com.adityaapte.virtualcockpit.navmath.AngleSmoother
import com.adityaapte.virtualcockpit.navmath.GpsAttitudeEstimator
import com.adityaapte.virtualcockpit.navmath.HeadingMode
import com.adityaapte.virtualcockpit.navmath.HeadingSelector
import com.adityaapte.virtualcockpit.navmath.HeadingSource
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import com.adityaapte.virtualcockpit.navmath.MPS_TO_KT
import com.adityaapte.virtualcockpit.navmath.Orientation
import com.adityaapte.virtualcockpit.navmath.STD_PRESSURE_HPA
import com.adityaapte.virtualcockpit.navmath.VerticalFilter
import com.adityaapte.virtualcockpit.navmath.baroAltitudeM
import com.adityaapte.virtualcockpit.navmath.qnhFor
import com.adityaapte.virtualcockpit.navmath.trueToMagnetic
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Owns every sensor and location stream and publishes one [NavData] snapshot.
 *
 * Inputs work with no network: GNSS chip (via LocationManager), fused location as an
 * indoor fallback, barometer, rotation vectors and gyro. Call [start] when the UI is
 * visible and [stop] when it is not.
 */
class FlightDataSource(context: Context) {

    private val app = context.applicationContext
    private val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val fusedClient: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(app)
    private val prefs = app.getSharedPreferences("flight_settings", Context.MODE_PRIVATE)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // All axes GPS-driven (Aditya, 20 Dec, after MAA-BOM): once per install, attitude goes to GPS and heading to
    // GPS track, whatever was stored (AUTO no longer exists; a stored compass heading is reset once too).
    private val axesMigrated = run {
        if (!prefs.getBoolean(KEY_GPS_AXES, false)) prefs.edit()
            .putString(KEY_ATT_MODE, AttitudeMode.GPS.name).putString(KEY_HDG_MODE, HeadingMode.TRACK.name)
            .putBoolean(KEY_GPS_AXES, true).apply()
        true
    }

    private val _nav = MutableStateFlow(
        NavData(
            qnhHpa = prefs.getFloat(KEY_QNH, STD_PRESSURE_HPA.toFloat()).toDouble(),
            altitudeMode = enumPref(KEY_ALT_MODE, AltitudeMode.AUTO),
            headingMode = enumPref(KEY_HDG_MODE, HeadingMode.TRACK),
            mountMode = enumPref(KEY_MOUNT_MODE, MountMode.AUTO),
            attitudeMode = enumPref(KEY_ATT_MODE, AttitudeMode.GPS)
        )
    )
    val nav: StateFlow<NavData> = _nav

    private var running = false

    // ---- listeners ----
    private var fusedCallback: LocationCallback? = null
    private var gpsListener: LocationListener? = null
    private var gnssCallback: GnssStatus.Callback? = null
    private var gameRotListener: SensorEventListener? = null
    private var magRotListener: SensorEventListener? = null
    private var gravityListener: SensorEventListener? = null
    private var gyroListener: SensorEventListener? = null
    private var accelListener: SensorEventListener? = null
    private var linAccListener: SensorEventListener? = null
    private var magListener: SensorEventListener? = null
    private var pressureListener: SensorEventListener? = null
    private var tickerJob: Job? = null
    private var demoJob: Job? = null

    // ---- state ----
    @Volatile private var mountMode: MountMode = _nav.value.mountMode
    @Volatile private var mountStyle: MountStyle = MountStyle.FLAT
    private var calibInv: FloatArray? = null
    private val worldFromDevice = FloatArray(9).also { it[0] = 1f; it[4] = 1f; it[8] = 1f }
    private var haveWorldMatrix = false

    private var lastGnssFixMs: Long = 0L
    private var declinationComputedAtMs: Long = 0L

    private val baroFilter = VerticalFilter(timeConstantS = 1.5)
    private val gpsFilter = VerticalFilter(timeConstantS = 2.5)
    private val headingSmoother = AngleSmoother(timeConstantS = 0.4)
    private val altitudeSelector = AltitudeSelector()
    private val altitudeBlend = com.adityaapte.virtualcockpit.navmath.AltitudeBlend()

    // ---- Airliner (GPS-derived) attitude ----
    private val gpsAtt = GpsAttitudeEstimator(bodyAngleDeg = prefs.getFloat(KEY_BODY_ANGLE, 2.5f).toDouble()).also {
        it.useGyro = _nav.value.attitudeMode == AttitudeMode.BLEND
    }
    private val trackHold = com.adityaapte.virtualcockpit.navmath.TrackHold()
    private val gnssFixTimes = ArrayDeque<Long>()

    // ---- Recorder ----
    val recorder = FlightRecorder(app, appVersion(app))
    /** Called (main thread) when recording starts or stops, so the app can run its foreground service. */
    var onRecordingChanged: ((Boolean) -> Unit)? = null
    /** Called (main thread) with a message for the user when a recording ended because it could not be written. */
    var onRecordingError: ((String) -> Unit)? = null
    /** Auto-record waits until then after a write error, so a full phone does not start and fail every few seconds. */
    private var autoRecBlockedUntilMs = 0L

    init { recorder.onWriteError = ::postRecordingFailed }

    private fun postRecordingFailed(t: Throwable) { mainHandler.post { onRecordingFailed(t) } }

    private fun onRecordingFailed(t: Throwable) {
        if (recorder.isRecording) return // a new recording has started since
        autoStarted = false
        autoRecBlockedUntilMs = SystemClock.elapsedRealtime() + REC_RETRY_MS
        publish { it.copy(recording = false) }
        prefs.edit().putBoolean(KEY_REC_ACTIVE, false).apply()
        onRecordingChanged?.invoke(false)
        updateKeepAlive()
        val full = runCatching { recorder.rootDir.usableSpace < 20_000_000L }.getOrDefault(false)
        onRecordingError?.invoke(if (full) "Recording stopped: the phone's storage is full." else "Recording stopped: the file could not be written (${t.javaClass.simpleName}).")
    }

    // ---- Background keep-alive (Aditya, 10 Dec: switching apps must not stop tracking) ----
    /**
     * Called (main thread) when the process should be kept alive in the background by the location
     * foreground service: (keepAlive, recording). Keep-alive = recording, DEMO, or an active route
     * (GPS NAV) until 30 min after the app went to the background with no fast movement.
     */
    var onKeepAliveChanged: ((Boolean, Boolean) -> Unit)? = null
    private var keepAliveSent: Pair<Boolean, Boolean>? = null
    private var backgroundSinceMs = 0L
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Set by the app: a route is being flown (GPS NAV). */
    @Volatile var routeActive: Boolean = false
        set(v) { if (field != v) { field = v; updateKeepAlive() } }
    /** Set by the app when the user exits with double back: no keep-alive for route/DEMO until the UI is shown again. */
    @Volatile var exitRequested: Boolean = false
        set(v) { field = v; updateKeepAlive() }

    private fun wantsKeepAlive(): Boolean {
        if (recorder.isRecording) return true
        if (exitRequested) return false
        if (_nav.value.isDemo) return true
        if (!routeActive) return false
        if (uiVisible) return true
        val since = maxOf(lastFastMs, backgroundSinceMs)
        return SystemClock.elapsedRealtime() - since < BG_ROUTE_KEEP_MS
    }

    /** Re-evaluates keep-alive; stops sensors when nothing needs them in the background. */
    fun updateKeepAlive() {
        val k = wantsKeepAlive()
        val r = recorder.isRecording
        val now = k to r
        if (now != keepAliveSent) {
            keepAliveSent = now
            mainHandler.post { onKeepAliveChanged?.invoke(k, r) }
        }
        if (!k && !uiVisible && running) stop()
    }

    /** True if a recording was running when the process last died (the service restarts and resumes it). */
    fun wasRecordingWhenKilled(): Boolean = prefs.getBoolean(KEY_REC_ACTIVE, false)

    @Volatile private var uiVisible = false
    /** True while the app's UI is in the foreground. */
    val uiShown: Boolean get() = uiVisible
    private var autoStarted = false
    private var lastFastMs = 0L
    /** Last moment without a current GNSS fix (a slow spell only counts after GPS is back for a while). */
    private var lastNoFixMs = 0L
    private var fastSinceMs = 0L
    private var demoStoppedMs = 0L
    private var recordStartedMs = 0L
    private var lastNavLogMs = 0L
    private var lastSatLogMs = 0L
    var autoRecord: Boolean = prefs.getBoolean(KEY_AUTO_REC, true)
        set(v) { field = v; prefs.edit().putBoolean(KEY_AUTO_REC, v).apply() }
    val isRecording: Boolean get() = recorder.isRecording
    private val headingSelector = HeadingSelector()

    // =====================================================================
    // Public controls
    // =====================================================================

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    fun start() {
        // demoJob too: a start() right after startDemo() (before its first publish) ran the real GPS alongside DEMO.
        if (running || _nav.value.isDemo || demoJob?.isActive == true) return
        if (!hasLocationPermission()) return
        running = true
        startGravityAutoDetect()
        startAttitude()
        startHinge()
        startMagneticHeading()
        startGnssLocation()
        startFusedLocation()
        startGnssStatus()
        startImuStreams()
        startBarometer()
        startTicker()
    }

    fun stop() {
        running = false
        stopFusedLocation()
        stopGnssLocation()
        stopGnssStatus()
        stopImuStreams()
        stopBarometer()
        stopAttitude()
        stopHinge()
        stopMagneticHeading()
        stopGravityAutoDetect()
        tickerJob?.cancel(); tickerJob = null
    }

    fun close() {
        stop()
        demoJob?.cancel()
        scope.cancel()
    }

    /**
     * Current display rotation (Surface.ROTATION_*). Sensors report in the device's natural frame;
     * the instruments must use the frame of the screen as the pilot sees it. This matters on a
     * foldable in tabletop posture, where the screen is rotated 90 degrees from natural.
     */
    @Volatile private var displayRotation: Int = Surface.ROTATION_0

    fun setDisplayRotation(rotation: Int) {
        if (rotation == displayRotation) return
        displayRotation = rotation
        calibInv = null           // a calibration taken in another frame no longer applies
        headingSmoother.reset()
    }

    /** World-from-device rotation matrix -> world-from-screen. */
    private fun toScreenFrame(src: FloatArray, dst: FloatArray) {
        when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, dst)
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, dst)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, dst)
            else -> System.arraycopy(src, 0, dst, 0, 9)
        }
    }

    /**
     * Inputs the user switched off on the Stats for nerds control panel ([DataSources] ids).
     * A switched-off source never feeds a derived value; the fallback takes over.
     */
    @Volatile var disabledSources: Set<String> = setOf(DataSources.SENSOR_ATTITUDE) // GPS-first until the app pushes the user's switches
        private set

    fun setDisabledSources(ids: Set<String>) {
        if (ids == disabledSources) return
        disabledSources = ids
        recorder.log("EVT,${FlightRecorder.nowMs()},sources_off,${ids.sorted().joinToString(";")}")
        if (DataSources.AUTO_QNH in ids) qnhSamples.clear()
        publish { it }
    }

    fun setAttitudeMode(mode: AttitudeMode) {
        prefs.edit().putString(KEY_ATT_MODE, mode.name).apply()
        gpsAtt.useGyro = mode == AttitudeMode.BLEND
        recorder.log("EVT,${FlightRecorder.nowMs()},attitude_mode,${mode.name}")
        publish { it.copy(attitudeMode = mode) }
    }

    /** The activity is visible (sensors must run) or not (they may stop unless recording). */
    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        // Back in the foreground: re-send the keep-alive state (a start skipped in the background is redone).
        if (visible) { keepAliveSent = null; exitRequested = false; start() } else backgroundSinceMs = SystemClock.elapsedRealtime()
        updateKeepAlive()
    }

    /** Deletes short junk AUTO recordings (see FlightRecorder.deleteJunkAuto). */
    fun cleanJunkRecordings(): Int = runCatching { recorder.deleteJunkAuto() }.getOrDefault(0)

    fun startRecording(reason: String = "user") {
        if (recorder.isRecording) return
        autoStarted = reason == "auto"
        lastFastMs = SystemClock.elapsedRealtime()
        recordStartedMs = lastFastMs
        if (!running && !_nav.value.isDemo) start()
        recorder.start(reason, mapOf("bodyAngleDeg" to gpsAtt.bodyAngleDeg.toString()))
        logSettings()
        publish { it.copy(recording = true) }
        prefs.edit().putBoolean(KEY_REC_ACTIVE, true).apply()
        onRecordingChanged?.invoke(true)
        updateKeepAlive()
    }

    fun stopRecording(reason: String = "user") {
        if (!recorder.isRecording) return
        val dir = recorder.currentSession
        val wasAuto = autoStarted
        val startedMs = recordStartedMs
        recorder.stop(reason)
        // An auto recording that never became a flight (under 3 min) is junk: remove it.
        if (wasAuto && dir != null && SystemClock.elapsedRealtime() - startedMs < 3 * 60_000L) runCatching { dir.deleteRecursively() }
        autoStarted = false
        publish { it.copy(recording = false) }
        prefs.edit().putBoolean(KEY_REC_ACTIVE, false).apply()
        onRecordingChanged?.invoke(false)
        updateKeepAlive()
    }

    private fun logSettings() {
        val n = _nav.value
        recorder.log("EVT,${FlightRecorder.nowMs()},settings,qnh=${n.qnhHpa};alt=${n.altitudeMode};hdg=${n.headingMode};att=${n.attitudeMode};mount=${n.mountMode};rot=$displayRotation;tabletop=$tabletop")
    }

    // ---- Foldable tabletop posture ----------------------------------------------------------
    // In tabletop the sensors sit in the upright screen half, which leans back by an unknown
    // amount (the Fold's hinge sensor only reports 0/90/180). So the attitude is re-levelled
    // automatically once the phone has been still for a few seconds after entering tabletop or
    // after the hinge moves (assumes the flat half rests on something level), and LEVEL does it
    // on demand.
    @Volatile private var tabletop = false
    private var hingeListener: SensorEventListener? = null
    private var autoCalibrated = false
    @Volatile private var levelOnSettle = false
    private var stillSinceNs = 0L

    fun setTabletop(on: Boolean) {
        if (on == tabletop) return
        tabletop = on
        recorder.log("EVT,${FlightRecorder.nowMs()},tabletop,$on")
        if (on) {
            levelOnSettle = true
            stillSinceNs = 0L
        } else {
            levelOnSettle = false
            if (autoCalibrated) {
                calibInv = null
                autoCalibrated = false
            }
        }
    }

    /** Level the attitude now (phone held or resting in its flying position, wings level). */
    fun levelNow() {
        recorder.log("EVT,${FlightRecorder.nowMs()},level,manual")
        calibrateAttitude()
    }

    /** Called from the gyro stream: re-level after the phone has been still for [SETTLE_NS]. */
    private fun checkSettle(event: SensorEvent) {
        if (!levelOnSettle) return
        val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
        val still = x * x + y * y + z * z < STILL_RAD2
        if (!still) { stillSinceNs = 0L; return }
        if (stillSinceNs == 0L) { stillSinceNs = event.timestamp; return }
        if (event.timestamp - stillSinceNs >= SETTLE_NS) {
            levelOnSettle = false
            autoCalibrated = true
            recorder.log("EVT,${FlightRecorder.nowMs()},level,auto_settle")
            calibrateAttitude()
        }
    }

    private fun hingeSensor(): Sensor? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) sensorManager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) else null

    /** Hinge angle is logged only (for analysis) and re-arms level-on-settle when it changes. */
    private fun startHinge() {
        if (hingeListener != null) return
        val s = hingeSensor() ?: return
        hingeListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (recorder.isRecording) recorder.log("HNG,${event.timestamp / 1_000_000},${event.values[0]}")
                if (tabletop) { levelOnSettle = true; stillSinceNs = 0L }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(hingeListener, s, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopHinge() {
        hingeListener?.let { sensorManager.unregisterListener(it) }
        hingeListener = null
    }

    fun setMountMode(mode: MountMode) {
        mountMode = mode
        prefs.edit().putString(KEY_MOUNT_MODE, mode.name).apply()
        mountStyle = when (mode) {
            MountMode.FLAT -> MountStyle.FLAT
            MountMode.UPRIGHT -> MountStyle.UPRIGHT
            MountMode.AUTO -> mountStyle
        }
        calibInv = null
        headingSmoother.reset()
        publish { it.copy(mountMode = mode, mountStyle = mountStyle) }
    }

    fun setAltitudeMode(mode: AltitudeMode) {
        prefs.edit().putString(KEY_ALT_MODE, mode.name).apply()
        publish { it.copy(altitudeMode = mode) }
    }

    fun setHeadingMode(mode: HeadingMode) {
        prefs.edit().putString(KEY_HDG_MODE, mode.name).apply()
        recorder.log("EVT,${FlightRecorder.nowMs()},heading_mode,${mode.name}")
        publish { it.copy(headingMode = mode) }
    }

    /** Adjust QNH by [deltaHpa] (e.g. +-1). */
    fun adjustQnh(deltaHpa: Double) = setQnh(_nav.value.qnhHpa + deltaHpa)

    fun setQnh(hpa: Double) {
        val q = hpa.coerceIn(900.0, 1100.0)
        prefs.edit().putFloat(KEY_QNH, q.toFloat()).apply()
        baroFilter.reset()
        recorder.log("EVT,${FlightRecorder.nowMs()},qnh,$q")
        qnhSamples.clear()
        markQnhSet()
        publish { it.copy(qnhHpa = q, qnhSyncedToGps = false, qnhSource = "MANUAL", qnhSetAtMs = android.os.SystemClock.elapsedRealtime(), qnhStale = false) }
    }

    // ---- QNH after landing (Aditya, MAA-BOM 19 Dec: Chennai's QNH stayed set at BOM, -18 ft on the ground) ----
    @Volatile private var qnhStaleFlag = false
    @Volatile private var landedSinceTakeoff = false
    private var takeoffAtMs: Long? = null
    private var qnhSetLat: Double? = null
    private var qnhSetLon: Double? = null
    private val pressureSteady = com.adityaapte.virtualcockpit.navmath.PressureSteadiness()
    private var stillSinceMs = 0L
    private data class Field(val icao: String, val lat: Double, val lon: Double, val elevM: Double, val source: String)
    @Volatile private var arrivalField: Field? = null

    private fun markQnhSet() {
        val n = _nav.value
        qnhSetLat = n.lat; qnhSetLon = n.lon
        qnhStaleFlag = false
    }

    /** Phase edges from [derive] (inside the state update: only plain fields change here). */
    private fun onPhaseChange(prev: com.adityaapte.virtualcockpit.navmath.Phase?, next: com.adityaapte.virtualcockpit.navmath.Phase?, n: NavData) {
        if (n.isDemo) return
        val now = SystemClock.elapsedRealtime()
        when (next) {
            com.adityaapte.virtualcockpit.navmath.Phase.TAKEOFF -> { takeoffAtMs = now; landedSinceTakeoff = false }
            com.adityaapte.virtualcockpit.navmath.Phase.LANDED -> {
                landedSinceTakeoff = true
                val stale = n.qnhSource == "STORED" || com.adityaapte.virtualcockpit.navmath.ArrivalQnh.fromElsewhere(
                    n.qnhSetAtMs, takeoffAtMs, qnhSetLat, qnhSetLon, n.lat, n.lon)
                if (stale && !qnhStaleFlag) {
                    qnhStaleFlag = true
                    qnhSamples.clear(); pressureSteady.reset(); stillSinceMs = 0L
                    recorder.log("EVT,${FlightRecorder.nowMs()},qnh_stale,${n.qnhSource};${"%.2f".format(java.util.Locale.US, n.qnhHpa)}")
                }
            }
            else -> Unit
        }
    }

    /**
     * One-tap reset after landing for a QNH set by hand at the departure: it is kept until a new one arrives
     * (arrival METAR, field elevation or GPS), which may then replace it.
     */
    fun resetQnhForArrival() {
        if (!qnhStaleFlag) return
        recorder.log("EVT,${FlightRecorder.nowMs()},qnh_reset,arrival")
        qnhSamples.clear(); pressureSteady.reset(); stillSinceMs = 0L
        publish { it.copy(qnhSource = "STORED") }
    }

    /**
     * The airport the phone is at after landing, with its elevation (AIP or terrain patch), set by the app off the
     * main thread. Used for the field-elevation QNH while the QNH is stale.
     */
    fun setArrivalField(icao: String, lat: Double, lon: Double, elevM: Double, source: String) {
        val f = Field(icao, lat, lon, elevM, source)
        if (f != arrivalField) {
            arrivalField = f
            recorder.log("EVT,${FlightRecorder.nowMs()},arrival_field,$icao;${"%.1f".format(java.util.Locale.US, elevM)};$source")
        }
    }

    /** Once a second: field-elevation QNH while stale, stopped on the ground at the arrival airport, pressure steady. */
    private fun maybeFieldQnh() {
        val n = _nav.value
        if (!qnhStaleFlag || n.isDemo || n.qnhSource == "MANUAL" || DataSources.BARO in disabledSources) return
        val now = SystemClock.elapsedRealtime()
        val gs = n.groundSpeedKt
        val stopped = n.gpsValid && gs != null && gs < 1.0 && n.phase?.airborne != true
        if (!stopped) { stillSinceMs = 0L; return }
        if (stillSinceMs == 0L) stillSinceMs = now
        if (now - stillSinceMs < FIELD_QNH_STILL_MS) return
        val f = arrivalField ?: return
        val lat = n.lat ?: return; val lon = n.lon ?: return
        if (com.adityaapte.virtualcockpit.navmath.distanceNm(lat, lon, f.lat, f.lon) > FIELD_QNH_MAX_NM) return
        val p = pressureSteady.steadyHpa(SystemClock.elapsedRealtimeNanos() / 1e9) ?: return
        val q = com.adityaapte.virtualcockpit.navmath.ArrivalQnh.fieldQnhHpa(p, f.elevM)
        if (!com.adityaapte.virtualcockpit.navmath.ArrivalQnh.acceptable(q, n.qnhHpa, fromMetar = false)) return
        prefs.edit().putFloat(KEY_QNH, q.toFloat()).apply()
        baroFilter.reset()
        markQnhSet()
        recorder.log("EVT,${FlightRecorder.nowMs()},qnh_field,${f.icao},${"%.2f".format(java.util.Locale.US, q)},${f.source}")
        publish { it.copy(qnhHpa = q, qnhSyncedToGps = false, qnhSource = "FIELD", qnhSetAtMs = now, qnhStale = false) }
    }

    /**
     * Set QNH so the barometric altitude matches the GPS altitude above sea level.
     * Use on the ground, before departure. Returns false if there is no usable GPS altitude or pressure.
     */
    fun syncQnhToGps(): Boolean {
        val n = _nav.value
        val p = n.pressureHpa ?: return false
        val msl = n.mslAltitudeM ?: return false
        if (!n.gpsValid) return false
        val q = qnhFor(p, msl).coerceIn(900.0, 1100.0)
        applyGpsQnh(q)
        return true
    }

    /**
     * QNH from the METAR of the airport the phone is at. Never replaces a QNH set by hand. Before departure a GPS
     * QNH wins over it; after landing (QNH stale, set for another airport) it replaces the GPS or field one.
     */
    fun applyMetarQnh(q: Double, station: String) {
        val n = _nav.value
        if (n.qnhSource == "MANUAL") return
        if (n.qnhSource == "GPS" && !qnhStaleFlag) return
        if (n.qnhSource == "METAR" && !qnhStaleFlag && kotlin.math.abs(q - n.qnhHpa) < 0.5) return
        if (!com.adityaapte.virtualcockpit.navmath.ArrivalQnh.acceptable(q, n.qnhHpa, fromMetar = true)) return
        val v = q.coerceIn(900.0, 1100.0)
        markQnhSet()
        prefs.edit().putFloat(KEY_QNH, v.toFloat()).apply()
        baroFilter.reset()
        recorder.log("EVT,${FlightRecorder.nowMs()},qnh_metar,$station,${"%.1f".format(java.util.Locale.US, v)}")
        publish { it.copy(qnhHpa = v, qnhSyncedToGps = false, qnhSource = "METAR", qnhSetAtMs = android.os.SystemClock.elapsedRealtime(), qnhStale = false) }
    }

    private fun applyGpsQnh(q: Double) {
        markQnhSet()
        prefs.edit().putFloat(KEY_QNH, q.toFloat()).apply()
        baroFilter.reset()
        recorder.log("EVT,${FlightRecorder.nowMs()},qnh_gps,${"%.2f".format(java.util.Locale.US, q)}")
        publish { it.copy(qnhHpa = q, qnhSyncedToGps = true, qnhSource = "GPS", qnhSetAtMs = android.os.SystemClock.elapsedRealtime(), qnhStale = false) }
    }

    fun calibrateAttitude() {
        val rot = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return
        val oneShot = object : SensorEventListener {
            private val m = FloatArray(9)
            private val screen = FloatArray(9)
            private val mapped = FloatArray(9)
            private val inv = FloatArray(9)
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(m, event.values)
                toScreenFrame(m, screen)
                remapForMount(screen, mapped, mountStyle)
                invert3x3(mapped, inv)
                calibInv = inv
                sensorManager.unregisterListener(this)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(oneShot, rot, SensorManager.SENSOR_DELAY_FASTEST)
    }

    // =====================================================================
    // Derivation: everything the PFD shows is computed here, in one place
    // =====================================================================

    private inline fun publish(crossinline change: (NavData) -> NavData) {
        _nav.update { derive(change(it)) }
        if (recorder.isRecording) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastNavLogMs >= NAV_LOG_MS) {
                lastNavLogMs = now
                logNav(_nav.value, now)
            }
        }
    }

    private fun logNav(n: NavData, now: Long) {
        fun f(v: Double?, d: Int = 2) = v?.let { "%.${d}f".format(java.util.Locale.US, it) } ?: ""
        // What the views draw (smoothed GPS attitude), next to the raw target in pitch/roll.
        val disp = if (n.attitudeSource == AttitudeSource.GPS) DisplayAttitude.filter.sample(DisplayAttitude.nowS()) else null
        recorder.log(
            "NAV,$now,${n.attitudeSource},${f(n.pitchDeg)},${f(n.rollDeg)},${f(n.sensorPitchDeg)},${f(n.sensorRollDeg)}," +
                "${f(n.gpsPitchDeg)},${f(n.gpsBankDeg)},${f(n.turnRateDps, 3)},${f(n.gyroTurnRateDps, 3)},${f(n.gpsTurnRateDps, 3)}," +
                "${f(n.displayHeadingMagDeg, 1)},${n.headingSource},${f(n.indicatedAltitudeFt, 0)},${n.altitudeSource},${f(n.vsiFpm, 0)}," +
                "${f(n.groundSpeedKt, 1)},${f(n.validTrackDeg, 1)},${f(n.gpsRateHz, 1)},$displayRotation,${n.mountStyle},$tabletop," +
                "${f(disp?.pitchDeg)},${f(disp?.rollDeg)},${n.attitudeMode},${n.headingMode}"
        )
    }

    private fun gpsRateHz(): Double? {
        val now = SystemClock.elapsedRealtime()
        while (gnssFixTimes.isNotEmpty() && now - gnssFixTimes.first() > 5000L) gnssFixTimes.removeFirst()
        if (gnssFixTimes.size < 2) return null
        val span = (gnssFixTimes.last() - gnssFixTimes.first()) / 1000.0
        return if (span > 0) (gnssFixTimes.size - 1) / span else null
    }

    private fun derive(n: NavData): NavData {
        val now = SystemClock.elapsedRealtime()
        // Only a satellite (GNSS) fix counts as GPS. A network/fused fix indoors still moves the map
        // position, but never shows as "GPS 3D", never feeds altitude, speed or track.
        val gpsValid = (n.provider == "gps" || (n.provider == "demo" && demoJob?.isActive == true)) &&
            n.fixTimeMs != null && now - n.fixTimeMs < GPS_STALE_MS

        val gpsAltFt = if (gpsValid && (n.verticalAccuracyM ?: 0.0) <= MAX_GPS_VACC_M) {
            n.mslAltitudeM?.let { it * M_TO_FT }
        } else null
        val off = disabledSources
        val baroFt = if (DataSources.BARO in off) null else n.baroAltitudeM?.let { it * M_TO_FT }

        val track = if (gpsValid) n.trackDeg else null
        val gsKt = if (gpsValid) n.speedMps?.let { it * MPS_TO_KT } else null

        // AUTO: GPS from 60 kt on the take-off roll (the cabin barometer lags the climb); every switch blends.
        val altSource = altitudeSelector.select(n.altitudeMode, baroFt, gpsAltFt, gsKt)
        val (rawFt, rawVsi) = when (altSource) {
            AltitudeSource.BARO -> baroFt to n.baroVsiFpm
            // GPS lost in a pressurised cabin: last GPS altitude held (VSI unknown), shown amber as GPS HOLD.
            AltitudeSource.GPS -> if (altitudeSelector.holding) altitudeSelector.lastGpsFt to null else gpsAltFt to n.gpsVsiFpm
            AltitudeSource.NONE -> null to null
        }
        val (indicatedFt, vsi) = altitudeBlend.update(SystemClock.elapsedRealtimeNanos() / 1e9, altSource, rawFt, rawVsi)
        val decl = n.declinationDeg ?: 0.0
        val magOk = n.magHeadingDeg != null && DataSources.COMPASS !in off
        // GPS track, held when slow (parked at the gate the last taxi track stays up; no compass fallback).
        val shownTrack = if (gpsValid) trackHold.update(track, gsKt, n.bearingAccuracyDeg) else null
        val hdgSource = headingSelector.select(n.headingMode, magOk, shownTrack != null)
        val displayHdg = when (hdgSource) {
            HeadingSource.MAG -> n.magHeadingDeg
            HeadingSource.TRACK -> shownTrack?.let { trueToMagnetic(it, decl) }
            HeadingSource.NONE -> null
        }

        // Phase first: the attitude is level on the ground (taxi, take-off roll, landing roll).
        val nowS = SystemClock.elapsedRealtimeNanos() / 1e9
        val takeoffRoll = rollTracker.update(nowS, gsKt, vsi, indicatedFt)
        val landingRoll = landingTracker.update(nowS, gsKt, vsi, indicatedFt)
        val dest = n.directTo.to
        val approaching = dest != null && n.lat != null && n.lon != null && gpsValid && (vsi ?: 0.0) < -500.0 &&
            (gsKt ?: 0.0) > 80.0 && com.adityaapte.virtualcockpit.navmath.distanceNm(n.lat, n.lon, dest.lat, dest.lon) < 60.0
        val prevPhase = phaseMachine.phase
        phaseMachine.update(nowS, gsKt, vsi, indicatedFt, approaching, landingRoll)
        if (phaseMachine.phase != prevPhase) onPhaseChange(prevPhase, phaseMachine.phase, n)

        // Attitude: GPS flight path (default; BLEND adds the gyro) or phone sensors.
        val gpsBank = gpsAtt.bankDeg(nowS)
        val gpsPitch = gpsAtt.pitchDeg(nowS)
        val gpsAttOk = gpsValid && gpsBank != null && DataSources.GPS_ATTITUDE !in off
        val phase = phaseMachine.phase
        // On the ground (current fix) the aircraft is level: below the GPS-attitude speed, on a take-off or landing
        // roll, or in a ground phase. No fix at all still shows the failed-attitude cross.
        val gpsGround = gpsValid && DataSources.GPS_ATTITUDE !in off &&
            (takeoffRoll || landingRoll || (phase != null && !phase.airborne) || (!gpsAttOk && (gsKt ?: 0.0) < GROUND_LEVEL_KT))
        val sensorAttOk = n.sensorRollDeg != null && DataSources.SENSOR_ATTITUDE !in off && !faceDown
        val attSource = when (n.attitudeMode) {
            AttitudeMode.GPS, AttitudeMode.BLEND -> if (gpsAttOk || gpsGround) AttitudeSource.GPS else AttitudeSource.NONE
            AttitudeMode.SENSORS -> if (sensorAttOk) AttitudeSource.SENSORS else AttitudeSource.NONE
        }
        val (pitch, roll, turn) = when (attSource) {
            AttitudeSource.GPS -> if (gpsGround) Triple(0.0, 0.0, if (gpsAttOk) gpsAtt.turnRateDps else 0.0)
                else Triple(gpsPitch ?: AIRLINER_BODY_FALLBACK, gpsBank, gpsAtt.turnRateDps)
            AttitudeSource.SENSORS -> Triple(n.sensorPitchDeg, n.sensorRollDeg, n.gyroTurnRateDps)
            AttitudeSource.NONE -> Triple(null, null, n.gyroTurnRateDps)
        }
        // One smoothed display attitude for every view (DisplayAttitude); the targets here stay raw.
        if (attSource == AttitudeSource.GPS) DisplayAttitude.filter.setTarget(pitch, roll, nowS)
        else DisplayAttitude.filter.setTarget(null, null, nowS)

        return n.copy(
            pitchDeg = pitch,
            rollDeg = roll,
            turnRateDps = turn,
            gpsPitchDeg = gpsPitch,
            gpsBankDeg = gpsBank,
            gpsTurnRateDps = gpsAtt.turnRateDps,
            attitudeSource = attSource,
            gpsRateHz = gpsRateHz(),
            recording = recorder.isRecording,
            gpsValid = gpsValid,
            altitudeSource = altSource,
            altitudeHeld = altitudeSelector.holding,
            takeoffRoll = takeoffRoll,
            landingRoll = landingRoll,
            qnhStale = qnhStaleFlag,
            phase = phaseMachine.phase,
            indicatedAltitudeFt = indicatedFt,
            vsiFpm = vsi,
            headingSource = hdgSource,
            displayHeadingMagDeg = displayHdg
        )
    }

    /** Re-derive once a second so stale GPS data is flagged even if no new events arrive. */
    private fun startTicker() {
        if (tickerJob != null) return
        tickerJob = scope.launch {
            while (isActive) {
                delay(1000)
                publish { it }
                maybeFieldQnh()
                // Auto-stop only on evidence of being slow: CURRENT GNSS fixes below 30 kt for 15 min. Lost
                // or poor GPS after take-off (cabin, phone face down) never ends the flight's recording
                // (the 12 Dec outbound recording split 1.5 min after take-off).
                val nowT = SystemClock.elapsedRealtime()
                if (recorder.isRecording && autoStarted && nowT - lastGnssFixMs < GPS_STALE_MS &&
                    nowT - lastFastMs > AUTO_STOP_SLOW_MS && nowT - lastNoFixMs > AUTO_STOP_SLOW_MS
                ) stopRecording("auto_slow")
                if (nowT - lastGnssFixMs >= GPS_STALE_MS) lastNoFixMs = nowT
                updateKeepAlive()
            }
        }
    }

    // =====================================================================
    // Location
    // =====================================================================

    private val phaseDetector = com.adityaapte.virtualcockpit.navmath.FlightPhaseDetector()
    private val rollTracker = com.adityaapte.virtualcockpit.navmath.TakeoffRollTracker()
    private val landingTracker = com.adityaapte.virtualcockpit.navmath.LandingRollTracker()
    private val phaseMachine = com.adityaapte.virtualcockpit.navmath.PhaseMachine()

    /** DEMO values must not leak into real flight state (altitude hold, cabin latch, phase trackers) or back. */
    private fun resetDerived() {
        altitudeSelector.reset(); altitudeBlend.reset(); rollTracker.reset(); landingTracker.reset(); phaseMachine.reset()
        trackHold.reset(); DisplayAttitude.filter.reset()
    }

    private fun onLocation(loc: Location, fromGnss: Boolean) {
        val nowMs = SystemClock.elapsedRealtime()
        if (fromGnss) {
            lastGnssFixMs = nowMs
        } else if (nowMs - lastGnssFixMs < GPS_STALE_MS) {
            return // a fresh GNSS fix wins over the fused/network one
        }

        val fixTimeMs = loc.elapsedRealtimeNanos / 1_000_000L
        val alt = if (loc.hasAltitude()) loc.altitude else null
        // MSL from the platform (API 34+), else ellipsoid height minus the EGM96 geoid: Android 10-13 have no
        // MSL altitude, so AUTO never left the cabin barometer there (store review, 21 Dec).
        val msl = if (Build.VERSION.SDK_INT >= 34 && loc.hasMslAltitude()) loc.mslAltitudeMeters
            else if (fromGnss && alt != null) com.adityaapte.virtualcockpit.navmath.Geoid.mslFromEllipsoidM(alt, loc.latitude, loc.longitude)
            else null
        val vAcc = if (loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters.toDouble() else null

        if (msl != null) gpsFilter.update(msl, fixTimeMs / 1000.0)

        if (fromGnss) {
            gnssFixTimes.addLast(nowMs)
            val spd = if (loc.hasSpeed()) loc.speed.toDouble() else null
            if (spd != null) {
                val trk = if (loc.hasBearing() && spd > MIN_TRACK_SPEED_MPS * 5) loc.bearing.toDouble() else null
                val bAcc = if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else null
                gpsAtt.onFix(loc.elapsedRealtimeNanos / 1e9, spd, trk, if (msl != null) gpsFilter.rateMps else null,
                    trackOk = bAcc == null || bAcc <= MAX_ATT_BEARING_ACC_DEG)
                // Take-off / landing marks in the log (event time = start of the confirming run).
                phaseDetector.onFix(loc.time, loc.latitude, loc.longitude, spd * 1.943844)?.let { m ->
                    recorder.log("EVT,${FlightRecorder.nowMs()},${m.event.name.lowercase()}," +
                        "utc=${m.utcMs};lat=${"%.6f".format(java.util.Locale.US, m.lat)};lon=${"%.6f".format(java.util.Locale.US, m.lon)}")
                }
                // Auto-record needs a real take-off roll: >= 30 kt on every fix for 10 s, a decent
                // speed estimate, and not within a minute of DEMO (one jittery fix used to start it).
                val sAcc = if (Build.VERSION.SDK_INT >= 26 && loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null
                // Any fast fix keeps a running recording alive, whatever its accuracy.
                if (spd >= AUTO_REC_MPS) lastFastMs = nowMs
                if (spd >= AUTO_REC_MPS && (sAcc == null || sAcc < 3.0)) {
                    if (fastSinceMs == 0L) fastSinceMs = nowMs
                    if (autoRecord && !recorder.isRecording && !_nav.value.isDemo && nowMs - fastSinceMs >= 10_000L &&
                        nowMs >= autoRecBlockedUntilMs &&
                        nowMs - demoStoppedMs > 60_000L) startRecording("auto")
                } else fastSinceMs = 0L
            }
        }
        if (recorder.isRecording) logFix(loc, fixTimeMs, msl, fromGnss)

        if (nowMs - declinationComputedAtMs > 60_000L || _nav.value.declinationDeg == null) {
            declinationComputedAtMs = nowMs
            val field = GeomagneticField(
                loc.latitude.toFloat(), loc.longitude.toFloat(),
                (msl ?: alt ?: 0.0).toFloat(), System.currentTimeMillis()
            )
            publish { it.copy(declinationDeg = field.declination.toDouble()) }
        }

        publish {
            it.copy(
                lat = loc.latitude,
                lon = loc.longitude,
                speedMps = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                trackDeg = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > MIN_TRACK_SPEED_MPS) loc.bearing.toDouble() else null,
                gpsAltitudeM = alt,
                mslAltitudeM = msl,
                accuracyM = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                verticalAccuracyM = vAcc,
                speedAccuracyMps = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null,
                bearingAccuracyDeg = if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else null,
                provider = if (fromGnss) "gps" else (loc.provider ?: "fused"),
                fixTimeMs = fixTimeMs,
                gpsVsiFpm = if (msl != null) gpsFilter.vsiFpm() else it.gpsVsiFpm
            )
        }

        maybeAutoSyncQnh(loc, msl, vAcc)
    }

    private fun logFix(loc: Location, fixTimeMs: Long, msl: Double?, fromGnss: Boolean) {
        val sb = StringBuilder(160)
        sb.append("FIX,").append(fixTimeMs).append(',').append(loc.time).append(',')
            .append(if (fromGnss) "gps" else (loc.provider ?: "fused")).append(',')
            .append("%.7f".format(java.util.Locale.US, loc.latitude)).append(',')
            .append("%.7f".format(java.util.Locale.US, loc.longitude)).append(',')
            .append(if (loc.hasAltitude()) "%.1f".format(java.util.Locale.US, loc.altitude) else "").append(',')
            .append(msl?.let { "%.1f".format(java.util.Locale.US, it) } ?: "").append(',')
            .append(if (loc.hasAccuracy()) loc.accuracy else "").append(',')
            .append(if (loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters else "").append(',')
            .append(if (loc.hasSpeed()) loc.speed else "").append(',')
            .append(if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond else "").append(',')
            .append(if (loc.hasBearing()) loc.bearing else "").append(',')
            .append(if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees else "")
        recorder.log(sb.toString())
    }

    /**
     * Keeps the barometer aligned with GPS altitude while standing still on the ground: QNH is the
     * median of [AUTO_QNH_SAMPLES] stationary fixes with good vertical accuracy, re-applied whenever it
     * drifts by more than [AUTO_QNH_RESYNC_HPA] (about 15 ft). A QNH the pilot set by hand is never
     * overridden. A single noisy fix can no longer set it.
     */
    private fun maybeAutoSyncQnh(loc: Location, msl: Double?, vAcc: Double?) {
        val n = _nav.value
        if (n.qnhSource == "MANUAL" || DataSources.AUTO_QNH in disabledSources || DataSources.BARO in disabledSources) return
        val p = n.pressureHpa
        val still = loc.hasSpeed() && loc.speed <= AUTO_QNH_MAX_SPEED_MPS
        if (msl == null || p == null || vAcc == null || vAcc > AUTO_QNH_MAX_VACC_M || !still) {
            if (!still) qnhSamples.clear()
            return
        }
        qnhSamples.addLast(qnhFor(p, msl))
        while (qnhSamples.size > AUTO_QNH_SAMPLES) qnhSamples.removeFirst()
        if (qnhSamples.size < AUTO_QNH_SAMPLES) return
        val q = qnhSamples.sorted()[qnhSamples.size / 2].coerceIn(900.0, 1100.0)
        // After landing the arrival METAR and the field elevation beat GPS (GPS MSL read ~10 m low at BOM).
        if (landedSinceTakeoff && !qnhStaleFlag && (n.qnhSource == "METAR" || n.qnhSource == "FIELD")) return
        if (qnhStaleFlag && !com.adityaapte.virtualcockpit.navmath.ArrivalQnh.acceptable(q, n.qnhHpa, fromMetar = false)) return
        if (qnhStaleFlag || n.qnhSource != "GPS" || kotlin.math.abs(q - n.qnhHpa) >= AUTO_QNH_RESYNC_HPA) applyGpsQnh(q)
    }
    private val qnhSamples = ArrayDeque<Double>()

    @SuppressLint("MissingPermission")
    private fun startGnssLocation() {
        if (gpsListener != null) return
        if (!locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)) return
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) = onLocation(location, fromGnss = true)
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        try {
            // 0 ms: as fast as the chip will deliver (often 1 Hz, some chips 5-10 Hz).
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, l, Looper.getMainLooper())
            gpsListener = l
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun stopGnssLocation() {
        gpsListener?.let { locationManager.removeUpdates(it) }
        gpsListener = null
    }

    @SuppressLint("MissingPermission")
    private fun startFusedLocation() {
        if (fusedCallback != null) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .setWaitForAccurateLocation(false)
            .build()
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { onLocation(it, fromGnss = false) }
            }
        }
        try {
            fusedClient.requestLocationUpdates(request, cb, Looper.getMainLooper())
            fusedCallback = cb
        } catch (_: SecurityException) {
        }
    }

    private fun stopFusedLocation() {
        fusedCallback?.let { fusedClient.removeLocationUpdates(it) }
        fusedCallback = null
    }

    @SuppressLint("MissingPermission")
    private fun startGnssStatus() {
        if (gnssCallback != null) return
        val cb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var used = 0
                val sats = ArrayList<GnssSat>(status.satelliteCount)
                for (i in 0 until status.satelliteCount) {
                    val usedFix = status.usedInFix(i)
                    if (usedFix) used++
                    sats.add(
                        GnssSat(
                            svid = status.getSvid(i),
                            constellation = status.getConstellationType(i),
                            azimuthDeg = status.getAzimuthDegrees(i),
                            elevationDeg = status.getElevationDegrees(i),
                            cn0DbHz = status.getCn0DbHz(i),
                            usedInFix = usedFix
                        )
                    )
                }
                publish { it.copy(satsInView = status.satelliteCount, satsUsed = used, satellites = sats) }
                if (recorder.isRecording) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSatLogMs >= 1000L) {
                        lastSatLogMs = now
                        val sb = StringBuilder("SAT,").append(now).append(',').append(status.satelliteCount).append(',').append(used)
                        for (i in 0 until status.satelliteCount) {
                            sb.append(',').append(status.getSvid(i)).append(':').append(status.getConstellationType(i))
                                .append(':').append("%.1f".format(java.util.Locale.US, status.getCn0DbHz(i)))
                                .append(':').append(status.getAzimuthDegrees(i).toInt())
                                .append(':').append(status.getElevationDegrees(i).toInt())
                                .append(':').append(if (status.usedInFix(i)) 1 else 0)
                                .append(':').append(if (status.hasCarrierFrequencyHz(i)) status.getCarrierFrequencyHz(i).toLong() else 0L)
                        }
                        recorder.log(sb.toString())
                    }
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                locationManager.registerGnssStatusCallback(ContextCompat.getMainExecutor(app), cb)
            } else {
                @Suppress("DEPRECATION")
                locationManager.registerGnssStatusCallback(cb, android.os.Handler(Looper.getMainLooper()))
            }
            gnssCallback = cb
        } catch (_: SecurityException) {
        }
    }

    private fun stopGnssStatus() {
        try {
            gnssCallback?.let { locationManager.unregisterGnssStatusCallback(it) }
        } catch (_: Exception) {
        }
        gnssCallback = null
    }

    // =====================================================================
    // Attitude, heading, turn rate
    // =====================================================================

    private fun startGravityAutoDetect() {
        if (gravityListener != null) return
        val g = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: return
        gravityListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (mountMode == MountMode.AUTO) {
                    val gx = event.values[0].toDouble()
                    val gyDev = event.values[1].toDouble()
                    // Screen-frame "up/down" axis for the current display rotation.
                    val gy = when (displayRotation) {
                        Surface.ROTATION_90 -> -gx
                        Surface.ROTATION_180 -> -gyDev
                        Surface.ROTATION_270 -> gx
                        else -> gyDev
                    }
                    val gz = event.values[2].toDouble()
                    // Hysteresis (15 Dec flight: tabletop/mount flicker near 45 deg): the other style must
                    // win clearly (1.4x) and keep winning for 1.5 s before the mount changes.
                    val want = when {
                        abs(gz) > abs(gy) * MOUNT_RATIO -> MountStyle.FLAT
                        abs(gy) > abs(gz) * MOUNT_RATIO -> MountStyle.UPRIGHT
                        else -> mountStyle
                    }
                    val nowMs = SystemClock.elapsedRealtime()
                    if (want == mountStyle) mountCandidateSinceMs = 0L
                    else if (mountCandidateSinceMs == 0L) mountCandidateSinceMs = nowMs
                    else if (nowMs - mountCandidateSinceMs >= MOUNT_HOLD_MS) {
                        mountStyle = want
                        mountCandidateSinceMs = 0L
                        calibInv = null
                        headingSmoother.reset()
                    }
                }
                // Face down (screen towards the floor, gravity along -Z for 1 s): phone attitude is
                // meaningless (showed 162-176 deg roll on 15 Dec), so sensor attitude is flagged invalid.
                val gzRaw = event.values[2].toDouble()
                val nowFd = SystemClock.elapsedRealtime()
                if (gzRaw < -FACE_DOWN_G) { if (faceDownSinceMs == 0L) faceDownSinceMs = nowFd }
                else if (gzRaw > -FACE_DOWN_G + 1.5) faceDownSinceMs = 0L
                faceDown = faceDownSinceMs != 0L && nowFd - faceDownSinceMs >= 1000L
                publish {
                    it.copy(
                        mountStyle = mountStyle,
                        gravityX = event.values[0].toDouble(),
                        gravityY = event.values[1].toDouble(),
                        gravityZ = event.values[2].toDouble()
                    )
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(gravityListener, g, SensorManager.SENSOR_DELAY_UI)
    }

    @Volatile private var faceDown = false
    private var faceDownSinceMs = 0L
    private var mountCandidateSinceMs = 0L

    private fun stopGravityAutoDetect() {
        gravityListener?.let { sensorManager.unregisterListener(it) }
        gravityListener = null
    }

    /** Pitch and roll from the game rotation vector (gyro + accel, no magnetometer). */
    private fun startAttitude() {
        if (gameRotListener != null) return
        val rot = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return
        gameRotListener = object : SensorEventListener {
            private val rotMat = FloatArray(9)
            private val screen = FloatArray(9)
            private val mapped = FloatArray(9)
            private val rel = FloatArray(9)
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotMat, event.values)
                System.arraycopy(rotMat, 0, worldFromDevice, 0, 9)
                haveWorldMatrix = true

                toScreenFrame(rotMat, screen)
                remapForMount(screen, mapped, mountStyle)
                val calib = calibInv
                val use = if (calib == null) mapped else multiply3x3(calib, mapped, rel)
                val (rawPitch, roll) = pitchRollFromMatrix(use, mountStyle)
                val pitch = rawPitch
                if (recorder.isRecording) recorder.log(quat("GRV", event))
                publish { it.copy(sensorPitchDeg = pitch, sensorRollDeg = roll, mountStyle = mountStyle) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(gameRotListener, rot, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun stopAttitude() {
        gameRotListener?.let { sensorManager.unregisterListener(it) }
        gameRotListener = null
        haveWorldMatrix = false
    }

    /** Magnetic heading of the aircraft's nose from the full rotation vector (uses the magnetometer). */
    private fun startMagneticHeading() {
        if (magRotListener != null) return
        val rot = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        magRotListener = object : SensorEventListener {
            private val dev = FloatArray(9)
            private val r = FloatArray(9)
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(dev, event.values)
                if (recorder.isRecording) recorder.log(quat("ROT", event))
                toScreenFrame(dev, r)
                val forward = if (mountStyle == MountStyle.FLAT) Orientation.FORWARD_FLAT else Orientation.FORWARD_UPRIGHT
                val raw = Orientation.headingDeg(r, forward) ?: return
                val smoothed = headingSmoother.update(raw, event.timestamp / 1e9)
                publish { it.copy(magHeadingDeg = smoothed) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(magRotListener, rot, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopMagneticHeading() {
        magRotListener?.let { sensorManager.unregisterListener(it) }
        magRotListener = null
        headingSmoother.reset()
    }

    private fun startImuStreams() {
        if (gyroListener == null) {
            sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { s ->
                gyroListener = object : SensorEventListener {
                    private var smoothed = 0.0
                    override fun onSensorChanged(event: SensorEvent) {
                        val turn = if (haveWorldMatrix) {
                            val raw = Orientation.turnRateDps(worldFromDevice, event.values)
                            gpsAtt.onGyro(event.timestamp / 1e9, raw)
                            smoothed = smoothed * 0.9 + raw * 0.1
                            smoothed
                        } else null
                        if (recorder.isRecording) recorder.log(vec("GYR", event))
                        checkSettle(event)
                        publish {
                            it.copy(
                                gyroX = event.values[0].toDouble(),
                                gyroY = event.values[1].toDouble(),
                                gyroZ = event.values[2].toDouble(),
                                gyroTurnRateDps = turn
                            )
                        }
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                sensorManager.registerListener(gyroListener, s, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        if (accelListener == null) {
            accelListener = vectorListener(Sensor.TYPE_ACCELEROMETER, "ACC") { n, v -> n.copy(accelX = v[0], accelY = v[1], accelZ = v[2]) }
        }
        if (linAccListener == null) {
            linAccListener = vectorListener(Sensor.TYPE_LINEAR_ACCELERATION) { n, v -> n.copy(linAccX = v[0], linAccY = v[1], linAccZ = v[2]) }
        }
        if (magListener == null) {
            magListener = vectorListener(Sensor.TYPE_MAGNETIC_FIELD, "MAG") { n, v -> n.copy(magX = v[0], magY = v[1], magZ = v[2]) }
        }
    }

    private fun vec(tag: String, e: SensorEvent): String =
        "$tag,${e.timestamp / 1_000_000},${e.values[0]},${e.values[1]},${e.values[2]}"

    private fun quat(tag: String, e: SensorEvent): String =
        "$tag,${e.timestamp / 1_000_000},${e.values[0]},${e.values[1]},${e.values[2]},${if (e.values.size > 3) e.values[3] else ""}"

    private fun vectorListener(type: Int, tag: String? = null, apply: (NavData, DoubleArray) -> NavData): SensorEventListener? {
        val s = sensorManager.getDefaultSensor(type) ?: return null
        val l = object : SensorEventListener {
            private var lastLogMs = 0L
            override fun onSensorChanged(event: SensorEvent) {
                if (tag != null && recorder.isRecording) {
                    val t = event.timestamp / 1_000_000
                    if (t - lastLogMs >= 40) { lastLogMs = t; recorder.log(vec(tag, event)) }
                }
                val v = doubleArrayOf(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
                publish { apply(it, v) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(l, s, if (tag != null) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI)
        return l
    }

    private fun stopImuStreams() {
        listOf(gyroListener, accelListener, linAccListener, magListener).forEach { l ->
            l?.let { sensorManager.unregisterListener(it) }
        }
        gyroListener = null; accelListener = null; linAccListener = null; magListener = null
    }

    // =====================================================================
    // Barometer
    // =====================================================================

    private fun startBarometer() {
        if (pressureListener != null) return
        val p = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return
        pressureListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val hpa = event.values[0].toDouble()
                pressureSteady.add(event.timestamp / 1e9, hpa)
                if (recorder.isRecording) recorder.log("PRS,${event.timestamp / 1_000_000},${event.values[0]}")
                val altM = baroAltitudeM(hpa, _nav.value.qnhHpa)
                baroFilter.update(altM, event.timestamp / 1e9)
                publish {
                    it.copy(
                        pressureHpa = hpa,
                        baroAltitudeM = baroFilter.altitudeM ?: altM,
                        baroVsiFpm = baroFilter.vsiFpm()
                    )
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(pressureListener, p, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopBarometer() {
        pressureListener?.let { sensorManager.unregisterListener(it) }
        pressureListener = null
        baroFilter.reset()
    }

    // =====================================================================
    // Demo mode: a circuit around Chennai, no sensors needed
    // =====================================================================

    /**
     * Demo: an airliner-like flight near Chennai at 250 kt with coordinated turns, a climb and a
     * descent. GPS fixes arrive at 1 Hz (like most phones) and the gyro at 30 Hz, so the
     * GPS-derived attitude behaves as it would in the air.
     */
    fun startDemo() {
        stop()
        demoJob?.cancel()
        gpsAtt.reset()
        resetDerived()
        val gs = 250 * 0.514444
        val g = 9.80665
        fun rateFor(bankDeg: Double) = Math.toDegrees(g * kotlin.math.tan(Math.toRadians(bankDeg)) / gs)
        // (start s, end s, bank at end) - bank ramps linearly between segments (3 s roll in/out)
        data class Seg(val t0: Double, val t1: Double, val bank0: Double, val bank1: Double, val vsFpm: Double)
        val plan = listOf(
            Seg(0.0, 20.0, 0.0, 0.0, 0.0),
            Seg(20.0, 24.0, 0.0, 25.0, 0.0),
            Seg(24.0, 54.0, 25.0, 25.0, 0.0),
            Seg(54.0, 58.0, 25.0, 0.0, 0.0),
            Seg(58.0, 80.0, 0.0, 0.0, 1800.0),
            Seg(80.0, 83.0, 0.0, -15.0, 1800.0),
            Seg(83.0, 110.0, -15.0, -15.0, 0.0),
            Seg(110.0, 113.0, -15.0, 0.0, 0.0),
            Seg(113.0, 140.0, 0.0, 0.0, -1200.0)
        )
        val cycle = plan.last().t1
        mainHandler.postDelayed({ updateKeepAlive() }, 1500) // after the first demo fix (isDemo)
        demoJob = scope.launch {
            val startMs = SystemClock.elapsedRealtime()
            var lastT = 0.0
            var lat = 13.0827
            var lon = 80.2707
            var track = 40.0
            var altM = 3000.0
            var lastFixS = -1.0
            while (isActive) {
                val nowMs = SystemClock.elapsedRealtime()
                val t = (nowMs - startMs) / 1000.0
                val dt = (t - lastT).coerceIn(0.0, 0.2)
                lastT = t
                val tc = t % cycle
                val seg = plan.first { tc >= it.t0 && tc < it.t1 }
                val f = (tc - seg.t0) / (seg.t1 - seg.t0)
                val bank = seg.bank0 + (seg.bank1 - seg.bank0) * f
                val rate = rateFor(bank)
                val vs = seg.vsFpm * 0.00508
                track = (track + rate * dt + 360.0) % 360.0
                altM += vs * dt
                val dist = gs * dt
                lat += dist * cos(Math.toRadians(track)) / 111_320.0
                lon += dist * sin(Math.toRadians(track)) / (111_320.0 * cos(Math.toRadians(lat)))
                val pitch = Math.toDegrees(atan2(vs, gs)) + 2.5

                gpsAtt.onGyro(nowMs / 1000.0, rate + 0.05 * sin(t * 13.0))
                val fixDue = t - lastFixS >= 1.0
                if (fixDue) {
                    lastFixS = t
                    gnssFixTimes.addLast(nowMs)
                    gpsAtt.onFix(nowMs / 1000.0, gs, track, vs)
                    // DEMO + REC: log the simulated fixes too, so RELIVE has a track (provider "demo").
                    if (recorder.isRecording) {
                        val loc = Location("demo").apply {
                            latitude = lat; longitude = lon; altitude = altM - 90.0
                            time = System.currentTimeMillis()
                            elapsedRealtimeNanos = nowMs * 1_000_000L
                            accuracy = 5f; speed = gs.toFloat(); bearing = track.toFloat()
                        }
                        logFix(loc, nowMs, altM, fromGnss = false)
                    }
                }
                publish {
                    // A sample racing stopDemo() must not bring the demo back (phase stayed CRUISE, build 246).
                    if (!isActive) it else it.copy(
                        isDemo = true,
                        sensorPitchDeg = pitch,
                        sensorRollDeg = bank,
                        gyroTurnRateDps = rate,
                        lat = lat, lon = lon,
                        trackDeg = track,
                        speedMps = gs,
                        gpsAltitudeM = altM - 90.0,
                        mslAltitudeM = altM,
                        verticalAccuracyM = 3.0,
                        accuracyM = 5.0,
                        provider = "demo",
                        // The demo's own accuracies: a poor bearing accuracy left by the last real (indoor) fix made TrackHold
                        // reject the demo track, so heading stayed a red X in the scenic and landing demos (Fold test, build 320).
                        bearingAccuracyDeg = 1.0,
                        speedAccuracyMps = 0.3,
                        fixTimeMs = if (fixDue) nowMs else it.fixTimeMs,
                        gpsVsiFpm = seg.vsFpm,
                        baroAltitudeM = null,
                        baroVsiFpm = null,
                        magHeadingDeg = track + 1.0,
                        declinationDeg = -1.0,
                        satsInView = 18,
                        satsUsed = 12
                    )
                }
                delay(33)
            }
        }
    }

    /**
     * Ground demo at an airport (Fold test request, build 225: the 3D view near the ground could only be checked
     * with a real fix). Parked 20 s at the runway start, taxi 12 kt for 40 s along the runway heading, take-off
     * roll to 150 kt, then a 2,000 fpm climb for 60 s; the cycle restarts at the runway start.
     * [elevM] is the field elevation (terrain model, or 0 when unknown).
     */
    /**
     * Ground demo: taxi, take-off roll and climb from [lat0]/[lon0]. With [approach], [lat0]/[lon0] is the
     * landing threshold instead: a 3 deg straight-in from 6 NM at 140 kt (aiming [aimM] past the threshold),
     * touchdown and roll-out, so PAPI, approach views and the runway can be checked without a real flight.
     */
    fun startGroundDemo(lat0: Double, lon0: Double, elevM: Double, headingTrue: Double, approach: Boolean = false, aimM: Double = 300.0,
                        groundAt: (() -> Double?)? = null, glideAt: ((Double, Double) -> Double?)? = null) {
        stop()
        demoJob?.cancel()
        gpsAtt.reset()
        resetDerived()
        mainHandler.postDelayed({ updateKeepAlive() }, 1500)
        val kt = 0.514444
        val tan3 = kotlin.math.tan(Math.toRadians(3.0))
        val apprM = 6 * 1852.0
        val cycle = if (approach) (apprM + aimM) / (140 * kt) + 45.0 else 155.0
        // Approach start: 6 NM before the threshold on the extended centre line, on the 3 deg path.
        val sLat = if (approach) lat0 - apprM * cos(Math.toRadians(headingTrue)) / 111_320.0 else lat0
        val sLon = if (approach) lon0 - apprM * sin(Math.toRadians(headingTrue)) / (111_320.0 * cos(Math.toRadians(lat0))) else lon0
        // The PAPI is set for the pilot's eye, not the wheels: the 3D view puts the eye 4 m above the aircraft's
        // reference point and the lamps 0.5 m above the ground, so the reference flies 3.5 m below the eye's path
        // (build 247 read 3.6 deg on short final with the reference on the path).
        val eyeM = 3.5
        val sAlt = if (approach) elevM + (apprM + aimM) * tan3 - eyeM else elevM
        demoJob = scope.launch {
            var startMs = SystemClock.elapsedRealtime()
            var lastT = 0.0
            var lat = sLat; var lon = sLon; var altM = sAlt
            var flownM = 0.0; var touchT = -1.0
            var lastFixS = -1.0
            var gndM = elevM; var gndT = -10.0
            while (isActive) {
                val nowMs = SystemClock.elapsedRealtime()
                var t = (nowMs - startMs) / 1000.0
                if (t >= cycle) { startMs = nowMs; t = 0.0; lastT = 0.0; lat = sLat; lon = sLon; altM = sAlt; lastFixS = -1.0; flownM = 0.0; touchT = -1.0; gpsAtt.reset() }
                val dt = (t - lastT).coerceIn(0.0, 0.2)
                lastT = t
                val gsKt = when {
                    approach -> if (touchT < 0) 140.0 else (140.0 - 120.0 * (t - touchT) / 30.0).coerceAtLeast(20.0)
                    t < 20 -> 0.0
                    t < 60 -> 12.0
                    t < 95 -> 12.0 + (150.0 - 12.0) * (t - 60) / 35.0
                    else -> 160.0
                }
                val gs = gsKt * kt
                val vsFpm: Double
                if (approach) {
                    // Re-read the drawn ground once a second (the 3D view's terrain arrives after the demo starts).
                    if (t - gndT >= 1.0 || t < gndT) { gndT = t; gndM = runCatching { groundAt?.invoke() }.getOrNull() ?: elevM }
                    // Prefer the drawn PAPI's own 3 deg path (its position and ground); the computed line is the fallback.
                    val target = runCatching { glideAt?.invoke(lat, lon) }.getOrNull()
                        ?: (gndM + ((apprM + aimM) - flownM) * tan3 - eyeM)
                    vsFpm = if (touchT < 0) -gs * tan3 / 0.00508 else 0.0
                    altM = if (touchT < 0) maxOf(gndM, target) else gndM
                    if (touchT < 0 && target <= gndM) touchT = t
                } else {
                    vsFpm = if (t >= 95) 2000.0 else 0.0
                    altM += vsFpm * 0.00508 * dt
                }
                val vs = vsFpm * 0.00508
                val dist = gs * dt
                flownM += dist
                lat += dist * cos(Math.toRadians(headingTrue)) / 111_320.0
                lon += dist * sin(Math.toRadians(headingTrue)) / (111_320.0 * cos(Math.toRadians(lat)))
                val pitch = if (approach) (if (touchT < 0) 2.5 else 0.0) else if (t >= 95) 8.0 else if (t >= 90) 8.0 * (t - 90) / 5.0 else 0.0
                gpsAtt.onGyro(nowMs / 1000.0, 0.05 * sin(t * 13.0))
                val fixDue = t - lastFixS >= 1.0
                if (fixDue) {
                    lastFixS = t
                    gnssFixTimes.addLast(nowMs)
                    gpsAtt.onFix(nowMs / 1000.0, gs, headingTrue, vs)
                    if (recorder.isRecording) {
                        val loc = Location("demo").apply {
                            latitude = lat; longitude = lon; altitude = altM
                            time = System.currentTimeMillis()
                            elapsedRealtimeNanos = nowMs * 1_000_000L
                            accuracy = 5f; speed = gs.toFloat(); bearing = headingTrue.toFloat()
                        }
                        logFix(loc, nowMs, altM, fromGnss = false)
                    }
                }
                publish {
                    // A sample racing stopDemo() must not bring the demo back (phase stayed CRUISE, build 246).
                    if (!isActive) it else it.copy(
                        isDemo = true,
                        sensorPitchDeg = pitch,
                        sensorRollDeg = 0.0,
                        gyroTurnRateDps = 0.0,
                        lat = lat, lon = lon,
                        trackDeg = headingTrue,
                        speedMps = gs,
                        gpsAltitudeM = altM,
                        mslAltitudeM = altM,
                        verticalAccuracyM = 3.0,
                        accuracyM = 5.0,
                        provider = "demo",
                        // The demo's own accuracies: a poor bearing accuracy left by the last real (indoor) fix made TrackHold
                        // reject the demo track, so heading stayed a red X in the scenic and landing demos (Fold test, build 320).
                        bearingAccuracyDeg = 1.0,
                        speedAccuracyMps = 0.3,
                        fixTimeMs = if (fixDue) nowMs else it.fixTimeMs,
                        gpsVsiFpm = vsFpm,
                        baroAltitudeM = null,
                        baroVsiFpm = null,
                        magHeadingDeg = headingTrue,
                        declinationDeg = 0.0,
                        satsInView = 18,
                        satsUsed = 12
                    )
                }
                delay(33)
            }
        }
    }

    /**
     * Plays a precomputed demo (navmath DemoFlights: taxi and take-off, scenic flight, landing and taxi in) at
     * display rate, with 1 Hz GPS fixes like a phone. On the approach part ([DemoSample.glide]) the height
     * follows the drawn PAPI's 3 deg path ([glideAt]) when the 3D view has it; on the ground it sits on the drawn
     * ground ([groundAt]) when known. The demo loops.
     */
    fun startTrajectoryDemo(traj: com.adityaapte.virtualcockpit.navmath.DemoTrajectory,
                            groundAt: (() -> Double?)? = null, glideAt: ((Double, Double) -> Double?)? = null) {
        stop()
        demoJob?.cancel()
        gpsAtt.reset()
        resetDerived()
        mainHandler.postDelayed({ updateKeepAlive() }, 1500)
        demoJob = scope.launch {
            var startMs = SystemClock.elapsedRealtime()
            var lastFixS = -1.0
            var gndM: Double? = null; var gndT = -10.0
            // The demo's runway elevation (its on-ground samples), when the drawn ground is not available.
            val trajFieldM = traj.samples.firstOrNull { it.onGround }?.altM
            // Drawn ground minus field elevation, as last seen on the ground (held after lift-off).
            var groundOffsetM = 0.0
            while (isActive) {
                val nowMs = SystemClock.elapsedRealtime()
                var t = (nowMs - startMs) / 1000.0
                if (t > traj.durationS) { startMs = nowMs; t = 0.0; lastFixS = -1.0; gpsAtt.reset(); resetDerived() }
                val s = traj.at(t)
                if (t - gndT >= 1.0 || t < gndT) { gndT = t; gndM = runCatching { groundAt?.invoke() }.getOrNull() }
                val g = gndM
                if (s.onGround && trajFieldM != null) groundOffsetM = if (g != null) g - trajFieldM else 0.0
                val altM = when {
                    s.glide -> maxOf(g ?: Double.NEGATIVE_INFINITY, runCatching { glideAt?.invoke(s.lat, s.lon) }.getOrNull() ?: s.altM)
                    s.onGround && g != null -> g
                    trajFieldM != null -> com.adityaapte.virtualcockpit.navmath.DemoFlights.airborneAltM(s.altM, trajFieldM, groundOffsetM)
                    else -> s.altM
                }
                val turnRate = traj.at(t + 0.5).trackDeg.let { com.adityaapte.virtualcockpit.navmath.DemoFlights.wrap180(it - s.trackDeg) / 0.5 }
                gpsAtt.onGyro(nowMs / 1000.0, turnRate + 0.05 * sin(t * 13.0))
                val fixDue = t - lastFixS >= 1.0
                if (fixDue) {
                    lastFixS = t
                    gnssFixTimes.addLast(nowMs)
                    gpsAtt.onFix(nowMs / 1000.0, s.gsMps, s.trackDeg, s.vsFpm * 0.00508)
                    if (recorder.isRecording) {
                        val loc = Location("demo").apply {
                            latitude = s.lat; longitude = s.lon; altitude = altM
                            time = System.currentTimeMillis()
                            elapsedRealtimeNanos = nowMs * 1_000_000L
                            accuracy = 5f; speed = s.gsMps.toFloat(); bearing = s.trackDeg.toFloat()
                        }
                        logFix(loc, nowMs, altM, fromGnss = false)
                    }
                }
                publish {
                    if (!isActive) it else it.copy(
                        isDemo = true,
                        sensorPitchDeg = s.pitchDeg,
                        sensorRollDeg = s.bankDeg,
                        gyroTurnRateDps = turnRate,
                        lat = s.lat, lon = s.lon,
                        trackDeg = s.trackDeg,
                        speedMps = s.gsMps,
                        gpsAltitudeM = altM,
                        mslAltitudeM = altM,
                        verticalAccuracyM = 3.0,
                        accuracyM = 5.0,
                        provider = "demo",
                        // The demo's own accuracies: a poor bearing accuracy left by the last real (indoor) fix made TrackHold
                        // reject the demo track, so heading stayed a red X in the scenic and landing demos (Fold test, build 320).
                        bearingAccuracyDeg = 1.0,
                        speedAccuracyMps = 0.3,
                        fixTimeMs = if (fixDue) nowMs else it.fixTimeMs,
                        gpsVsiFpm = s.vsFpm,
                        baroAltitudeM = null,
                        baroVsiFpm = null,
                        demoOnGround = s.onGround,
                        demoAglM = (g ?: trajFieldM)?.let { (altM - it).coerceAtLeast(0.0) },
                        // Crab into the crosswind in the air (heading differs from track: FPM drift).
                        magHeadingDeg = s.headingDeg,
                        declinationDeg = 0.0,
                        satsInView = 18,
                        satsUsed = 12
                    )
                }
                delay(33)
            }
        }
    }

    fun stopDemoIfRunning() { if (demoJob != null || _nav.value.isDemo) stopDemo() }

    fun stopDemo() {
        demoStoppedMs = SystemClock.elapsedRealtime()
        demoJob?.cancel()
        demoJob = null
        // Drop the simulated fix: its speed (still "current" for GPS_STALE_MS) re-classified the phase as
        // CRUISE right after the reset, and it was then held with no real fix (Fold test, build 246).
        publish { it.copy(isDemo = false, provider = null, fixTimeMs = null, speedMps = null, trackDeg = null, mslAltitudeM = null,
            // The demo's position too: the aircraft stayed there until the next real fix.
            lat = null, lon = null, gpsAltitudeM = null,
            demoOnGround = null, demoAglM = null) }
        resetDerived()
        publish { it }
        if (uiVisible || recorder.isRecording) start()
        updateKeepAlive()
    }

    // =====================================================================
    // Matrix helpers (attitude, unchanged from v1.1)
    // =====================================================================

    /**
     * FLAT (screen up, top edge forward) needs no remap: the screen frame already is the body frame.
     * The old (-Y, -X) remap also flipped Z, so a phone lying flat read pitch +-180 (all sky or all
     * ground) until LEVEL was pressed, and every rotation change (landscape) cleared that LEVEL.
     */
    private fun remapForMount(src: FloatArray, dst: FloatArray, style: MountStyle) {
        when (style) {
            MountStyle.FLAT -> System.arraycopy(src, 0, dst, 0, 9)
            MountStyle.UPRIGHT -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_Z, dst)
        }
    }

    /** Pitch (nose up +) and roll (right wing down +) in degrees. */
    private fun pitchRollFromMatrix(r: FloatArray, style: MountStyle): Pair<Double, Double> {
        val o = FloatArray(3)
        SensorManager.getOrientation(r, o)
        val a1 = Math.toDegrees(o[1].toDouble())
        val a2 = Math.toDegrees(o[2].toDouble())
        return when (style) {
            MountStyle.FLAT -> -a1 to a2
            MountStyle.UPRIGHT -> -a2 to -a1
        }
    }

    private fun multiply3x3(a: FloatArray, b: FloatArray, out: FloatArray): FloatArray {
        for (i in 0..2) for (j in 0..2) {
            out[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
        }
        return out
    }

    private fun invert3x3(m: FloatArray, out: FloatArray) {
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
                m[1] * (m[3] * m[8] - m[5] * m[6]) +
                m[2] * (m[3] * m[7] - m[4] * m[6])
        if (det == 0f) {
            for (i in 0..8) out[i] = if (i % 4 == 0) 1f else 0f
            return
        }
        val inv = 1f / det
        out[0] = (m[4] * m[8] - m[5] * m[7]) * inv
        out[1] = (m[2] * m[7] - m[1] * m[8]) * inv
        out[2] = (m[1] * m[5] - m[2] * m[4]) * inv
        out[3] = (m[5] * m[6] - m[3] * m[8]) * inv
        out[4] = (m[0] * m[8] - m[2] * m[6]) * inv
        out[5] = (m[2] * m[3] - m[0] * m[5]) * inv
        out[6] = (m[3] * m[7] - m[4] * m[6]) * inv
        out[7] = (m[1] * m[6] - m[0] * m[7]) * inv
        out[8] = (m[0] * m[4] - m[1] * m[3]) * inv
    }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        prefs.getString(key, null)?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    companion object {
        private const val KEY_QNH = "qnh_hpa"
        private const val KEY_ALT_MODE = "altitude_mode"
        private const val KEY_HDG_MODE = "heading_mode"
        private const val KEY_MOUNT_MODE = "mount_mode"
        private const val KEY_ATT_MODE = "attitude_mode"
        /** Below this GS with a current fix and no GPS attitude yet (it needs 30 kt and a track history), wings level. */
        private const val GROUND_LEVEL_KT = 60.0
        private const val KEY_BODY_ANGLE = "airliner_body_angle_deg"
        private const val MOUNT_RATIO = 1.4
        private const val MOUNT_HOLD_MS = 1500L
        private const val FACE_DOWN_G = 7.0
        private const val KEY_AUTO_REC = "auto_record"
        private const val REC_RETRY_MS = 5 * 60_000L
        private const val KEY_REC_ACTIVE = "recording_active"
        private const val BG_ROUTE_KEEP_MS = 30 * 60_000L
        private const val MAX_ATT_BEARING_ACC_DEG = 5.0
        private const val FIELD_QNH_STILL_MS = 30_000L
        private const val FIELD_QNH_MAX_NM = 3.0
        private const val KEY_GPS_AXES = "gps_axes_v1"
        private const val AIRLINER_BODY_FALLBACK = 2.5
        private const val AUTO_REC_MPS = 15.4          // 30 kt
        private const val AUTO_STOP_SLOW_MS = 15 * 60_000L
        private const val NAV_LOG_MS = 200L
        private const val SETTLE_NS = 3_000_000_000L
        private const val STILL_RAD2 = 0.03f * 0.03f

        private fun appVersion(c: Context): String = runCatching {
            val p = c.packageManager.getPackageInfo(c.packageName, 0)
            "${p.versionName} (${if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else 0})"
        }.getOrDefault("?")

        private const val GPS_STALE_MS = 3000L
        private const val MAX_GPS_VACC_M = 50.0
        private const val MIN_TRACK_SPEED_MPS = 1.0
        private const val AUTO_QNH_MAX_VACC_M = 6.0
        private const val AUTO_QNH_MAX_SPEED_MPS = 0.8
        private const val AUTO_QNH_SAMPLES = 15
        private const val AUTO_QNH_RESYNC_HPA = 0.5
    }
}
