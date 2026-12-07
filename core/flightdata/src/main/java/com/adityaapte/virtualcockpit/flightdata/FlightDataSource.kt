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

    private val _nav = MutableStateFlow(
        NavData(
            qnhHpa = prefs.getFloat(KEY_QNH, STD_PRESSURE_HPA.toFloat()).toDouble(),
            altitudeMode = enumPref(KEY_ALT_MODE, AltitudeMode.AUTO),
            headingMode = enumPref(KEY_HDG_MODE, HeadingMode.AUTO),
            mountMode = enumPref(KEY_MOUNT_MODE, MountMode.AUTO)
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
    private val headingSelector = HeadingSelector()

    // =====================================================================
    // Public controls
    // =====================================================================

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    fun start() {
        if (running || _nav.value.isDemo) return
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

    // ---- Foldable tabletop posture -------------------------------------------------------
    // In tabletop the motion sensors sit in the upright (screen) half, which leans back from
    // vertical by (hinge - 90) degrees. The flat half rests on the tray/table and is the level
    // reference, so pitch is corrected by the hinge angle. Without a hinge sensor we fall back
    // to a one-off "level now" when the phone enters tabletop.
    @Volatile private var tabletop = false
    @Volatile private var hingeDeg: Double? = null
    private var hingeListener: SensorEventListener? = null
    private var autoCalibrated = false

    fun setTabletop(on: Boolean) {
        if (on == tabletop) return
        tabletop = on
        if (on && hingeSensor() == null) {
            calibrateAttitude()
            autoCalibrated = true
        } else if (!on && autoCalibrated) {
            calibInv = null
            autoCalibrated = false
        }
    }

    private fun hingeSensor(): Sensor? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) sensorManager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) else null

    private fun startHinge() {
        if (hingeListener != null) return
        val s = hingeSensor() ?: return
        hingeListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) { hingeDeg = event.values[0].toDouble() }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(hingeListener, s, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopHinge() {
        hingeListener?.let { sensorManager.unregisterListener(it) }
        hingeListener = null
    }

    /** Pitch of the flat half when in tabletop, else the sensor pitch unchanged. */
    private fun tabletopPitch(sensorPitch: Double): Double {
        val h = hingeDeg
        return if (tabletop && h != null && h in 30.0..170.0) sensorPitch + (h - 90.0) else sensorPitch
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
        publish { it.copy(headingMode = mode) }
    }

    /** Adjust QNH by [deltaHpa] (e.g. +-1). */
    fun adjustQnh(deltaHpa: Double) = setQnh(_nav.value.qnhHpa + deltaHpa)

    fun setQnh(hpa: Double) {
        val q = hpa.coerceIn(900.0, 1100.0)
        prefs.edit().putFloat(KEY_QNH, q.toFloat()).apply()
        baroFilter.reset()
        publish { it.copy(qnhHpa = q, qnhSyncedToGps = false) }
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
        prefs.edit().putFloat(KEY_QNH, q.toFloat()).apply()
        baroFilter.reset()
        publish { it.copy(qnhHpa = q, qnhSyncedToGps = true) }
        return true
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
    }

    private fun derive(n: NavData): NavData {
        val now = SystemClock.elapsedRealtime()
        val gpsValid = n.fixTimeMs != null && now - n.fixTimeMs < GPS_STALE_MS

        val gpsAltFt = if (gpsValid && (n.verticalAccuracyM ?: 0.0) <= MAX_GPS_VACC_M) {
            n.mslAltitudeM?.let { it * M_TO_FT }
        } else null
        val baroFt = n.baroAltitudeM?.let { it * M_TO_FT }

        val altSource = altitudeSelector.select(n.altitudeMode, baroFt, gpsAltFt)
        val (indicatedFt, vsi) = when (altSource) {
            AltitudeSource.BARO -> baroFt to n.baroVsiFpm
            AltitudeSource.GPS -> gpsAltFt to n.gpsVsiFpm
            AltitudeSource.NONE -> null to null
        }

        val track = if (gpsValid) n.trackDeg else null
        val gsKt = if (gpsValid) n.speedMps?.let { it * MPS_TO_KT } else null
        val decl = n.declinationDeg ?: 0.0
        val hdgSource = headingSelector.select(n.headingMode, n.magHeadingDeg != null, track != null, gsKt)
        val displayHdg = when (hdgSource) {
            HeadingSource.MAG -> n.magHeadingDeg
            HeadingSource.TRACK -> track?.let { trueToMagnetic(it, decl) }
            HeadingSource.NONE -> null
        }

        return n.copy(
            gpsValid = gpsValid,
            altitudeSource = altSource,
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
            }
        }
    }

    // =====================================================================
    // Location
    // =====================================================================

    private fun onLocation(loc: Location, fromGnss: Boolean) {
        val nowMs = SystemClock.elapsedRealtime()
        if (fromGnss) {
            lastGnssFixMs = nowMs
        } else if (nowMs - lastGnssFixMs < GPS_STALE_MS) {
            return // a fresh GNSS fix wins over the fused/network one
        }

        val fixTimeMs = loc.elapsedRealtimeNanos / 1_000_000L
        val alt = if (loc.hasAltitude()) loc.altitude else null
        val msl = if (Build.VERSION.SDK_INT >= 34 && loc.hasMslAltitude()) loc.mslAltitudeMeters else null
        val vAcc = if (loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters.toDouble() else null

        if (msl != null) gpsFilter.update(msl, fixTimeMs / 1000.0)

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

    /** Once per install of a QNH, on the ground with a good fix: align the barometer with GPS altitude. */
    private fun maybeAutoSyncQnh(loc: Location, msl: Double?, vAcc: Double?) {
        val n = _nav.value
        if (n.qnhSyncedToGps || autoSyncDone) return
        if (msl == null || n.pressureHpa == null) return
        if (vAcc == null || vAcc > AUTO_QNH_MAX_VACC_M) return
        if (loc.hasSpeed() && loc.speed > AUTO_QNH_MAX_SPEED_MPS) return
        autoSyncDone = syncQnhToGps()
    }
    private var autoSyncDone = false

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
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 200L, 0f, l, Looper.getMainLooper())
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
                    val newStyle = if (abs(gz) > abs(gy)) MountStyle.FLAT else MountStyle.UPRIGHT
                    if (newStyle != mountStyle) {
                        mountStyle = newStyle
                        calibInv = null
                        headingSmoother.reset()
                    }
                }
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
                val pitch = tabletopPitch(rawPitch)
                publish { it.copy(pitchDeg = pitch, rollDeg = roll, mountStyle = mountStyle) }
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
                            smoothed = smoothed * 0.9 + raw * 0.1
                            smoothed
                        } else null
                        publish {
                            it.copy(
                                gyroX = event.values[0].toDouble(),
                                gyroY = event.values[1].toDouble(),
                                gyroZ = event.values[2].toDouble(),
                                turnRateDps = turn
                            )
                        }
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                sensorManager.registerListener(gyroListener, s, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        if (accelListener == null) {
            accelListener = vectorListener(Sensor.TYPE_ACCELEROMETER) { n, v -> n.copy(accelX = v[0], accelY = v[1], accelZ = v[2]) }
        }
        if (linAccListener == null) {
            linAccListener = vectorListener(Sensor.TYPE_LINEAR_ACCELERATION) { n, v -> n.copy(linAccX = v[0], linAccY = v[1], linAccZ = v[2]) }
        }
        if (magListener == null) {
            magListener = vectorListener(Sensor.TYPE_MAGNETIC_FIELD) { n, v -> n.copy(magX = v[0], magY = v[1], magZ = v[2]) }
        }
    }

    private fun vectorListener(type: Int, apply: (NavData, DoubleArray) -> NavData): SensorEventListener? {
        val s = sensorManager.getDefaultSensor(type) ?: return null
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val v = doubleArrayOf(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
                publish { apply(it, v) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensorManager.registerListener(l, s, SensorManager.SENSOR_DELAY_UI)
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

    fun startDemo() {
        stop()
        demoJob?.cancel()
        val centerLat = 13.0827
        val centerLon = 80.2707
        demoJob = scope.launch {
            val start = SystemClock.elapsedRealtime()
            while (isActive) {
                val t = (SystemClock.elapsedRealtime() - start) / 1000.0
                val r = 0.08
                val lat = centerLat + r * cos(t * 0.06)
                val lon = centerLon + r * sin(t * 0.06)
                val dLat = -r * sin(t * 0.06) * 0.06
                val dLon = r * cos(t * 0.06) * 0.06
                val bearing = (Math.toDegrees(atan2(dLon, dLat)) + 360.0) % 360.0
                val altM = 600.0 + 60.0 * sin(t * 0.1)
                val vsi = 60.0 * 0.1 * cos(t * 0.1) * 196.85
                publish {
                    it.copy(
                        isDemo = true,
                        pitchDeg = 5.0 * sin(t),
                        rollDeg = 20.0 * sin(t * 0.7),
                        turnRateDps = 3.0 * sin(t * 0.7),
                        lat = lat, lon = lon,
                        trackDeg = bearing,
                        speedMps = 55.0,
                        gpsAltitudeM = altM - 90.0,
                        mslAltitudeM = altM,
                        verticalAccuracyM = 3.0,
                        accuracyM = 5.0,
                        provider = "demo",
                        fixTimeMs = SystemClock.elapsedRealtime(),
                        gpsVsiFpm = vsi,
                        baroAltitudeM = null,
                        baroVsiFpm = null,
                        magHeadingDeg = bearing,
                        declinationDeg = -1.0,
                        satsInView = 18,
                        satsUsed = 12
                    )
                }
                delay(33)
            }
        }
    }

    fun stopDemo() {
        demoJob?.cancel()
        demoJob = null
        publish { it.copy(isDemo = false) }
        start()
    }

    // =====================================================================
    // Matrix helpers (attitude, unchanged from v1.1)
    // =====================================================================

    private fun remapForMount(src: FloatArray, dst: FloatArray, style: MountStyle) {
        when (style) {
            MountStyle.FLAT -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_MINUS_X, dst)
            MountStyle.UPRIGHT -> SensorManager.remapCoordinateSystem(src, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_Z, dst)
        }
    }

    private fun pitchRollFromMatrix(r: FloatArray, style: MountStyle): Pair<Double, Double> {
        val o = FloatArray(3)
        SensorManager.getOrientation(r, o)
        val rawRoll = Math.toDegrees(o[1].toDouble())
        val rawPitch = Math.toDegrees(o[2].toDouble())
        val pitch = -rawPitch
        val roll = if (style == MountStyle.UPRIGHT) -rawRoll else rawRoll
        return pitch to roll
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

        private const val GPS_STALE_MS = 3000L
        private const val MAX_GPS_VACC_M = 50.0
        private const val MIN_TRACK_SPEED_MPS = 1.0
        private const val AUTO_QNH_MAX_VACC_M = 10.0
        private const val AUTO_QNH_MAX_SPEED_MPS = 3.0
    }
}
