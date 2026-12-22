package com.adityaapte.virtualcockpit

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssMeasurementsEvent
import android.location.LocationManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.Cabin
import com.adityaapte.virtualcockpit.navmath.ChimeDetector
import com.adityaapte.virtualcockpit.navmath.DeadReckoning
import com.adityaapte.virtualcockpit.navmath.EngineTone
import com.adityaapte.virtualcockpit.navmath.Fft
import com.adityaapte.virtualcockpit.navmath.InterferenceWatch
import com.adityaapte.virtualcockpit.navmath.Ionosphere
import com.adityaapte.virtualcockpit.navmath.Spectrum
import com.adityaapte.virtualcockpit.navmath.VibrationEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Extra cabin sensing for "Stats for nerds" and Relive: G-meter and turbulence, takeoff and
 * touchdown g, cabin pressure altitude and rate, light, sound level (dB only: audio is never
 * stored), GNSS clock and AGC, interference watch, window side from satellite shadowing.
 * Experimental: a phone in a cabin is not an aircraft sensor.
 */
object CabinSensors {
    data class Turb(val utcMs: Long, val rmsG: Double, val cls: Cabin.Turb)
    /** A logged cabin event (touchdown, chime, vibration step...), also written to files/cabin/events.csv. */
    data class Event(val utcMs: Long, val kind: String, val detail: String)
    data class State(
        val g: Double? = null, val gMin: Double? = null, val gMax: Double? = null,
        val rmsG: Double? = null, val turb: Cabin.Turb? = null, val turbLog: List<Turb> = emptyList(),
        val takeoffAccelG: Double? = null, val touchdownG: Double? = null,
        val cabinHpa: Double? = null, val cabinAltFt: Double? = null, val cabinRateFpm: Double? = null, val diffPsi: Double? = null,
        val lux: Double? = null, val soundDb: Double? = null, val soundOn: Boolean = false,
        val gnssUtcMs: Long? = null, val clockOffsetMs: Long? = null, val agcDb: Map<Int, Double> = emptyMap(),
        val measurementsSupported: Boolean? = null,
        val interference: String? = null, val windowSide: String? = null, val cn0Left: Double? = null, val cn0Right: Double? = null,
        val crabDeg: Double? = null,
        val events: List<Event> = emptyList(),
        /** Engine tone (Hz), takeoff reference (Hz) and the relative N1 it implies. */
        val toneHz: Double? = null, val toneRefHz: Double? = null, val n1Pct: Double? = null,
        val spectrum: FloatArray? = null,
        /** Ionosphere: median slant TEC (TECU) over satellites tracked on L1 and L5, and how many. */
        val ionoTecu: Double? = null, val ionoSats: Int = 0,
        /** Dead reckoning while GPS is lost in flight. */
        val drLat: Double? = null, val drLon: Double? = null, val drSinceS: Int? = null, val drUncNm: Double? = null, val drSource: String? = null,
        /** Input channels on this phone (name -> available). Features without their channel stay hidden. */
        val channels: Map<String, Boolean> = emptyMap(),
    )

    private val _s = MutableStateFlow(State())
    val state: StateFlow<State> = _s.asStateFlow()
    private var started = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Written by the sensor thread, read by the 1 s tick on Dispatchers.Default: always under [lock].
    private val lock = Any()
    private val gWin = ArrayDeque<Pair<Long, Double>>()
    private val pressHist = ArrayDeque<Pair<Long, Double>>()
    private fun gSnapshot(): List<Double> = synchronized(lock) { gWin.map { it.second } }
    private val watch = InterferenceWatch()
    private var lastLogMinute = -1L
    @Volatile private var rollPeak = 0.0
    private var maxGsSeen = 0.0
    private var audio: AudioRecord? = null
    private val tone = EngineTone()
    private val chimes = ChimeDetector()
    private val vib = VibrationEvents()
    private var lastFix: Triple<Pair<Double, Double>, Pair<Double, Double>, Long>? = null  // (lat,lon),(trk,gs),wall ms
    private var appCtx: Context? = null
    private var portalAnchor = false

    private fun logEvent(kind: String, detail: String) {
        val now = System.currentTimeMillis()
        _s.update { it.copy(events = (it.events + Event(now, kind, detail)).takeLast(300)) }
        appCtx?.let { c -> runCatching { File(File(c.filesDir, "cabin").apply { mkdirs() }, "events.csv").appendText("$now,$kind,$detail\n") } }
    }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        appCtx = app
        Features.load(app)
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        fun has(t: Int) = sm.getDefaultSensor(t) != null
        val pm = app.packageManager
        _s.update { it.copy(channels = linkedMapOf(
            "GNSS" to pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS),
            "Barometer" to has(Sensor.TYPE_PRESSURE),
            "Accelerometer" to has(Sensor.TYPE_ACCELEROMETER),
            "Gyroscope" to has(Sensor.TYPE_GYROSCOPE),
            "Magnetometer" to has(Sensor.TYPE_MAGNETIC_FIELD),
            "Light" to has(Sensor.TYPE_LIGHT),
            "Hinge" to (Build.VERSION.SDK_INT >= 30 && has(Sensor.TYPE_HINGE_ANGLE)),
            "Microphone" to pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
            "Camera" to pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY),
        )) }
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) {
                val now = System.currentTimeMillis()
                when (e.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / 9.80665
                        synchronized(lock) {
                            gWin.addLast(now to g)
                            while (gWin.isNotEmpty() && gWin.first().first < now - 10_000) gWin.removeFirst()
                        }
                        _s.update { it.copy(g = g, gMin = minOf(it.gMin ?: g, g), gMax = maxOf(it.gMax ?: g, g)) }
                    }
                    Sensor.TYPE_LINEAR_ACCELERATION -> {
                        val h = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / 9.80665
                        rollPeak = maxOf(rollPeak, h)
                    }
                    Sensor.TYPE_PRESSURE -> {
                        val p = e.values[0].toDouble()
                        val first = synchronized(lock) {
                            pressHist.addLast(now to p)
                            while (pressHist.isNotEmpty() && pressHist.first().first < now - 30_000) pressHist.removeFirst()
                            pressHist.first()
                        }
                        val alt = Cabin.pressureAltitudeFt(p)
                        val rate = first.let { (t0, p0) -> if (now - t0 > 10_000) (alt - Cabin.pressureAltitudeFt(p0)) / ((now - t0) / 60_000.0) else null }
                        _s.update { it.copy(cabinHpa = p, cabinAltFt = alt, cabinRateFpm = rate) }
                    }
                    Sensor.TYPE_LIGHT -> _s.update { it.copy(lux = e.values[0].toDouble()) }
                }
            }
        }
        listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_PRESSURE, Sensor.TYPE_LIGHT).forEach { t ->
            sm.getDefaultSensor(t)?.let { sm.registerListener(l, it, if (t == Sensor.TYPE_ACCELEROMETER) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL) }
        }
        // Once a second: turbulence class, flight events, interference, window side, crab.
        scope.launch {
            var gnss = false
            while (true) {
                // On a first run the location permission is granted after start(): keep asking until it is.
                if (!gnss) gnss = registerGnss(app)
                delay(1000)
                val now = System.currentTimeMillis()
                val nav = runCatching { (app as VirtualCockpitApp).flight.nav.value }.getOrNull() ?: continue
                tick(app, now, nav)
            }
        }
    }

    /** Raw GNSS measurements (clock, AGC, dual frequency). False while the location permission is missing. */
    @SuppressLint("MissingPermission")
    private fun registerGnss(app: Context): Boolean {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
        runCatching {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                lm.registerGnssMeasurementsCallback(ContextCompat.getMainExecutor(app), object : GnssMeasurementsEvent.Callback() {
                    override fun onStatusChanged(status: Int) { _s.update { it.copy(measurementsSupported = status == STATUS_READY, channels = it.channels + ("Raw GNSS" to (status == STATUS_READY))) } }
                    override fun onGnssMeasurementsReceived(ev: GnssMeasurementsEvent) {
                        val c = ev.clock
                        val utc = if (c.hasFullBiasNanos()) {
                            val gpsNs = c.timeNanos - (c.fullBiasNanos + (if (c.hasBiasNanos()) c.biasNanos else 0.0).toLong())
                            val leap = if (c.hasLeapSecond()) c.leapSecond else 18
                            gpsNs / 1_000_000 + 315_964_800_000L - leap * 1000L
                        } else null
                        @Suppress("DEPRECATION")
                        val agc = ev.measurements.filter { it.hasAutomaticGainControlLevelDb() }
                            .groupBy { it.constellationType }.mapValues { (_, m) -> m.map { it.automaticGainControlLevelDb }.average() }
                        val dual = ev.measurements.any { m -> m.hasCarrierFrequencyHz() && m.carrierFrequencyHz < 1.3e9 }
                        if (dual && Features.isOn(AppFeature.IONOSPHERE) && c.hasFullBiasNanos()) {
                            // Geometry-free L1/L5 pseudorange difference per satellite (GPS, Galileo; TOW known).
                            val pr = ev.measurements.filter { m -> (m.constellationType == 1 || m.constellationType == 6) && m.hasCarrierFrequencyHz() &&
                                (m.state and android.location.GnssMeasurement.STATE_TOW_DECODED) != 0 }
                                .mapNotNull { m -> Ionosphere.pseudorangeM(c.timeNanos, c.fullBiasNanos, if (c.hasBiasNanos()) c.biasNanos else 0.0, m.timeOffsetNanos, m.receivedSvTimeNanos)
                                    ?.let { Triple(m.constellationType to m.svid, m.carrierFrequencyHz > 1.5e9, it) } }
                            val tecs = pr.groupBy { it.first }.mapNotNull { (_, l) ->
                                val hi = l.firstOrNull { it.second }?.third; val lo = l.firstOrNull { !it.second }?.third
                                if (hi != null && lo != null) Ionosphere.stecTecu(hi, lo).takeIf { it in -50.0..300.0 } else null
                            }.sorted()
                            _s.update { it.copy(ionoTecu = tecs.getOrNull(tecs.size / 2), ionoSats = tecs.size) }
                        }
                        _s.update { it.copy(channels = it.channels + ("Raw GNSS" to true) + ("Dual-frequency L5/E5" to dual), measurementsSupported = true, gnssUtcMs = utc, clockOffsetMs = utc?.let { u -> u - System.currentTimeMillis() }, agcDb = agc) }
                    }
                })
        }
        return true
    }

    private fun tick(ctx: Context, now: Long, nav: NavData) {
        val gs10 = gSnapshot()
        val rms = Cabin.rmsG(gs10)
        val cls = Cabin.turbulence(rms)
        // A demo's speed and position are not this phone's: they were logged as turbulence, counted as a flight, and
        // the position estimate carried on from the demo once it stopped (Fold test, build 372).
        if (nav.isDemo) {
            rollPeak = 0.0
            _s.update { it.copy(rmsG = rms, turb = cls, diffPsi = null, drLat = null, drLon = null, drSinceS = null, drUncNm = null,
                drSource = null, windowSide = null, cn0Left = null, cn0Right = null, crabDeg = null) }
            return
        }
        val gs = nav.groundSpeedKt ?: 0.0
        var s = _s.value.copy(rmsG = rms, turb = cls)
        // Turbulence log: one entry per minute while airborne (GS > 120 kt).
        val minute = now / 60_000
        if (Features.isOn(AppFeature.G_METER) && gs > 120 && minute != lastLogMinute) {
            lastLogMinute = minute
            val e = Turb(now, rms, cls)
            s = s.copy(turbLog = (s.turbLog + e).takeLast(1500))
            runCatching { File(File(ctx.filesDir, "cabin").apply { mkdirs() }, "turbulence.csv").appendText("$now,${"%.3f".format(java.util.Locale.US, rms)},$cls,${nav.lat},${nav.lon}\n") }
        }
        // Takeoff roll: peak horizontal acceleration while GS goes 30 -> 140 kt.
        val tdOn = Features.isOn(AppFeature.TAKEOFF_TOUCHDOWN)
        if (tdOn && gs in 30.0..140.0 && maxGsSeen < 140) s = s.copy(takeoffAccelG = maxOf(s.takeoffAccelG ?: 0.0, rollPeak))
        // Engine tone reference: the takeoff roll at high power (GS 60-120 kt, first time).
        if (gs in 60.0..120.0 && maxGsSeen < 120 && tone.median() != null) { tone.captureTakeoff(); s = s.copy(toneRefHz = tone.referenceHz) }
        // Touchdown: after having flown (>150 kt), the peak g of the last 10 s when GS drops below 100 kt.
        if (tdOn && maxGsSeen > 150 && gs < 100 && gs > 20 && s.touchdownG == null) {
            val peak = gs10.maxOrNull()
            s = s.copy(touchdownG = peak)
            peak?.let { p -> logEvent("touchdown_g", "%.2f".format(p)) }
        }
        // Vibration steps (experimental): label by phase, never asserted.
        if (Features.isOn(AppFeature.VIBRATION_EVENTS) && gs > 40 && vib.onSecond(rms)) {
            val vs = nav.vsiFpm ?: 0.0
            val what = when {
                maxGsSeen > 150 && gs < 140 && nav.groundSpeedKt != null && vs > -100 && gs < 120 -> "reversers/spoilers?"
                vs < -300 && gs < 230 -> "gear or flaps extending?"
                vs > 300 && gs < 230 -> "flaps/gear moving after takeoff?"
                else -> "vibration step"
            }
            logEvent("vibration", what)
        }
        maxGsSeen = maxOf(maxGsSeen, gs)
        rollPeak = 0.0
        // Cabin differential pressure against the aircraft's GPS altitude.
        val acAlt = nav.mslAltitudeM?.let { it / 0.3048 }
        s = s.copy(diffPsi = if (s.cabinHpa != null && acAlt != null) Cabin.diffPsi(s.cabinHpa!!, acAlt) else null)
        // Interference watch and window side from the satellite list.
        watch.onSats(now, nav.satellites.map { it.cn0DbHz.toDouble() }, nav.satsUsed ?: 0)
        if (nav.gpsValid && nav.lat != null && nav.lon != null) watch.onFix(now, nav.lat!!, nav.lon!!)
        // Dead reckoning: keep the last good airborne fix; project it while GPS is lost (up to 30 min).
        if (nav.gpsValid && nav.lat != null && nav.lon != null && nav.trackDeg != null) {
            lastFix = Triple(nav.lat!! to nav.lon!!, nav.trackDeg!! to gs, now)
            portalAnchor = false
            s = s.copy(drLat = null, drLon = null, drSinceS = null, drUncNm = null, drSource = null)
        } else {
            // Re-anchor on the in-flight Wi-Fi portal position when it is fresh.
            val wp = WifiPortal.state.value
            val wd = wp.data
            if (AppFeature.WIFI_PORTAL.name !in Features.off.value && wp.fresh(now) && wd != null && wd.hasPosition && wd.headingDeg != null && wd.gsKt != null) {
                lastFix = Triple(wd.lat!! to wd.lon!!, wd.headingDeg!! to wd.gsKt!!, wp.lastOkMs!!)
                portalAnchor = true
            }
            val lf = lastFix
            val dt = lf?.let { (now - it.third) / 1000.0 }
            s = if (Features.isOn(AppFeature.DEAD_RECKONING) && lf != null && dt != null && dt in 5.0..1800.0 && lf.second.second > 50) {
                val p = DeadReckoning.project(lf.first.first, lf.first.second, lf.second.first, lf.second.second, dt)
                s.copy(drLat = p.lat, drLon = p.lon, drSinceS = dt.toInt(), drUncNm = DeadReckoning.uncertaintyNm(lf.second.second, dt), drSource = if (portalAnchor) "WIFI" else "DR")
            } else s.copy(drLat = null, drLon = null, drSinceS = null, drUncNm = null, drSource = null)
        }
        val trk = nav.trackDeg
        if (trk != null && gs > 50) {
            val (side, ml, mr) = Cabin.windowSide(nav.satellites.map { Cabin.Sat(it.azimuthDeg.toDouble(), it.elevationDeg.toDouble(), it.cn0DbHz.toDouble()) }, trk)
            s = s.copy(windowSide = side, cn0Left = ml, cn0Right = mr)
            // Crab angle: magnetic heading (made true) vs GPS track. Cabin magnetics make this rough.
            val hdg = nav.magHeadingDeg?.let { it + (nav.declinationDeg ?: 0.0) }
            s = s.copy(crabDeg = hdg?.let { ((trk - it + 540) % 360) - 180 })
        }
        // Merge only the fields this tick owns, so audio, GNSS and event updates made meanwhile survive.
        val t = s
        _s.update { cur -> cur.copy(rmsG = t.rmsG, turb = t.turb, turbLog = t.turbLog, takeoffAccelG = t.takeoffAccelG, touchdownG = t.touchdownG,
            toneRefHz = tone.referenceHz, diffPsi = t.diffPsi, drLat = t.drLat, drLon = t.drLon, drSinceS = t.drSinceS, drUncNm = t.drUncNm, drSource = t.drSource,
            cn0Left = t.cn0Left, cn0Right = t.cn0Right,
            interference = if (Features.isOn(AppFeature.INTERFERENCE)) watch.reason else null,
            windowSide = if (Features.isOn(AppFeature.WINDOW_SIDE)) t.windowSide else null,
            crabDeg = if (Features.isOn(AppFeature.CRAB)) t.crabDeg else null) }
    }

    /** Stop the microphone when every audio feature has been switched off. */
    fun onAudioFeaturesChanged(ctx: Context) {
        if (!Features.isOn(AppFeature.SOUND) && !Features.isOn(AppFeature.ENGINE_TONE) && !Features.isOn(AppFeature.CHIMES)) setSound(ctx, false)
    }

    /** Use the current engine tone as the takeoff (about 92 % N1) reference, or clear it. */
    fun setToneReference(clear: Boolean = false) {
        if (clear) tone.setReference(null) else tone.captureTakeoff()
        _s.update { it.copy(toneRefHz = tone.referenceHz) }
    }

    /** Sound level in dB (uncalibrated, relative). Needs the microphone permission; nothing is recorded or stored. */
    @SuppressLint("MissingPermission")
    fun setSound(ctx: Context, on: Boolean) {
        if (!on) { audio?.runCatching { stop(); release() }; audio = null; _s.update { it.copy(soundOn = false, soundDb = null) }; return }
        if (audio != null) return
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val rate = 16000
        val n = 4096
        val buf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(n * 2)
        // UNPROCESSED keeps low engine frequencies that voice processing filters out; MIC as fallback.
        fun open(src: Int): AudioRecord? = runCatching { AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf) }.getOrNull()
            ?.let { r -> if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null } }
        val rec = open(MediaRecorder.AudioSource.UNPROCESSED) ?: open(MediaRecorder.AudioSource.MIC) ?: return
        audio = rec
        runCatching { rec.startRecording() }.onFailure { rec.release(); audio = null; return }
        _s.update { it.copy(soundOn = true) }
        scope.launch(Dispatchers.IO) {
            val a = ShortArray(n)
            while (audio === rec) {
                var got = 0
                while (got < n && audio === rec) { val r = runCatching { rec.read(a, got, n - got) }.getOrDefault(-1); if (r <= 0) break; got += r }
                if (got < n) { if (audio === rec) delay(50); continue }
                var sum = 0.0
                for (i in 0 until n) sum += a[i].toDouble() * a[i]
                val rms = sqrt(sum / n).coerceAtLeast(1.0)
                // dBFS + 90 as a rough SPL-like number. The block is analysed and discarded at once.
                val db = 20 * log10(rms / 32768.0) + 90
                val wantTone = Features.isOn(AppFeature.ENGINE_TONE)
                val wantChime = Features.isOn(AppFeature.CHIMES)
                if (!wantTone && !wantChime) { _s.update { it.copy(soundDb = if (Features.isOn(AppFeature.SOUND)) db else null) }; continue }
                val spec = Fft.spectrumDb(a, n)
                val engine = if (wantTone) Spectrum.tonalPeak(spec, rate, 150.0, 4000.0, 10.0) else null
                val med = if (wantTone) tone.onPeak(engine?.hz) else null
                if (wantChime) chimes.onBlock(System.currentTimeMillis(), Spectrum.tonalPeak(spec, rate, 400.0, 3000.0, 15.0))?.let { hz -> logEvent("chime", "%.0f Hz".format(hz)) }
                // Compact spectrum for display: 128 log-spaced bands 50 Hz - 8 kHz.
                val bands = FloatArray(128) { i ->
                    val f0 = 50.0 * Math.pow(160.0, i / 128.0); val f1 = 50.0 * Math.pow(160.0, (i + 1) / 128.0)
                    val k0 = (f0 / rate * n).toInt().coerceIn(1, spec.size - 1); val k1 = (f1 / rate * n).toInt().coerceIn(k0, spec.size - 1)
                    var m = -200.0; for (k in k0..k1) if (spec[k] > m) m = spec[k]; m.toFloat()
                }
                _s.update { it.copy(soundDb = if (Features.isOn(AppFeature.SOUND)) db else null, toneHz = med, n1Pct = tone.n1Pct(med), toneRefHz = tone.referenceHz,
                    spectrum = if (wantTone) bands else null) }
            }
        }
    }

    @Suppress("unused") private val sdk = Build.VERSION.SDK_INT
}
