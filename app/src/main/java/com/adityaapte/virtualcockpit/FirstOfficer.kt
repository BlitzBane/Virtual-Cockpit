package com.adityaapte.virtualcockpit

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.Callouts
import com.adityaapte.virtualcockpit.navmath.M_TO_FT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Airport field elevations (OurAirports airports.csv, bundled) for height above the runway. Read once,
 * off the main thread, into three arrays; the Room database keeps no elevation, so its schema stays as is.
 */
object FieldElevation {
    class Field(val ident: String, val lat: Double, val lon: Double, val elevFt: Double, val size: Int)

    @Volatile private var fields: List<Field>? = null

    fun load(ctx: Context): List<Field> = fields ?: synchronized(this) {
        fields ?: runCatching { read(ctx) }.getOrDefault(emptyList()).also { fields = it }
    }

    private fun read(ctx: Context): List<Field> {
        val out = ArrayList<Field>(48_000)
        ctx.assets.open("airports.csv").bufferedReader().useLines { seq ->
            var iId = -1; var iType = -1; var iLat = -1; var iLon = -1; var iElev = -1
            seq.forEachIndexed { n, line ->
                val c = splitCsv(line)
                if (n == 0) {
                    iId = c.indexOf("ident"); iType = c.indexOf("type"); iLat = c.indexOf("latitude_deg")
                    iLon = c.indexOf("longitude_deg"); iElev = c.indexOf("elevation_ft")
                    return@forEachIndexed
                }
                val size = when (c.getOrNull(iType)) { "large_airport" -> 3; "medium_airport" -> 2; "small_airport" -> 1; else -> 0 }
                if (size == 0) return@forEachIndexed
                val la = c.getOrNull(iLat)?.toDoubleOrNull() ?: return@forEachIndexed
                val lo = c.getOrNull(iLon)?.toDoubleOrNull() ?: return@forEachIndexed
                val el = c.getOrNull(iElev)?.toDoubleOrNull() ?: return@forEachIndexed
                out += Field(c.getOrNull(iId) ?: "", la, lo, el, size)
            }
        }
        return out
    }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>(20); val sb = StringBuilder(); var q = false
        for (ch in line) when {
            ch == '"' -> q = !q
            ch == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
            else -> sb.append(ch)
        }
        out += sb.toString()
        return out
    }

    private fun distNm(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val x = Math.toRadians(lo2 - lo1) * cos(Math.toRadians((la1 + la2) / 2)); val y = Math.toRadians(la2 - la1)
        return sqrt(x * x + y * y) * 3440.065
    }

    /**
     * The field the aircraft is landing at or leaving: within 15 NM and roughly ahead on the track (or
     * within 2 NM in any direction), bigger airports preferred over strips. Null when none is near.
     */
    fun pick(ctx: Context, lat: Double, lon: Double, trackDeg: Double?): Field? {
        var best: Field? = null; var bestScore = Double.MAX_VALUE
        for (f in load(ctx)) {
            if (abs(f.lat - lat) > 0.26 || abs(f.lon - lon) > 0.26 / cos(Math.toRadians(lat)).coerceAtLeast(0.1)) continue
            val d = distNm(lat, lon, f.lat, f.lon)
            if (d > 15) continue
            if (d > 2 && trackDeg != null) {
                val brg = Math.toDegrees(atan2(Math.toRadians(f.lon - lon) * cos(Math.toRadians(lat)), Math.toRadians(f.lat - lat)))
                val off = abs((((brg - trackDeg) % 360) + 540) % 360 - 180)
                if (off > 35) continue
            }
            val score = d + (3 - f.size) * 2.5
            if (score < bestScore) { bestScore = score; best = f }
        }
        return best
    }
}

/**
 * Virtual First Officer: speaks the standard callouts ([Callouts]) with the phone's text-to-speech, into
 * earbuds (wired, Bluetooth or USB). The phone speaker is used only with its own switch, so a cabin never
 * hears it. Runs at 5 Hz while the switch is on; height is GPS MSL minus the field elevation, carried
 * forward between 1 Hz fixes with the vertical speed so the flare calls are on time.
 */
object FirstOfficer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var started = false
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var callouts: Callouts? = null
    private var shapeOf: SpotView.Shape? = null
    private var field: FieldElevation.Field? = null
    private var fieldAt = 0L

    /** Last thing said (for the Settings line), with its time. */
    @Volatile var lastSaid: String? = null

    fun start(app: VirtualCockpitApp) {
        if (started) return
        started = true
        scope.launch {
            var idleSince = SystemClock.elapsedRealtime()
            while (true) {
                if (!Features.isOn(AppFeature.FIRST_OFFICER)) { shutdown(); delay(2000); continue }
                val n = app.flight.nav.value
                val moving = (n.groundSpeedKt ?: 0.0) > 15 || n.phase?.airborne == true
                if (moving) idleSince = SystemClock.elapsedRealtime()
                // Parked for 10 minutes: let text-to-speech go (it starts again on the next taxi).
                if (!moving && SystemClock.elapsedRealtime() - idleSince > 600_000) { shutdown(); delay(2000); continue }
                if (moving && tts == null) kotlinx.coroutines.withContext(Dispatchers.Main) { ensureTts(app) }
                runCatching { step(app, n) }
                delay(200)
            }
        }
    }

    private fun step(ctx: Context, n: NavData) {
        val lat = n.lat ?: return; val lon = n.lon ?: return
        if (!n.gpsValid && !n.isDemo) return
        val shape = SpotView.shapeFor(AircraftType.get(ctx))
        if (callouts == null || shape != shapeOf) { callouts = Callouts(speedsFor(shape)); shapeOf = shape }
        val now = SystemClock.elapsedRealtime()
        val vs = n.gpsVsiFpm ?: n.vsiFpm
        val age = n.fixTimeMs?.let { ((now - it) / 1000.0).coerceIn(0.0, 2.0) } ?: 0.0
        val altFt = (n.mslAltitudeM?.let { it * M_TO_FT } ?: n.indicatedAltitudeFt)?.let { it + (vs ?: 0.0) / 60.0 * age }
        if (now - fieldAt > 5_000) { field = FieldElevation.pick(ctx, lat, lon, n.trackDeg); fieldAt = now }
        // Trajectory demos say where the wheels are and the height above the demo runway. The trackers and phase
        // can lag there (they run on the barometer when one is fitted), and the demo runway elevation comes from
        // the terrain, not airports.csv, so the flare calls could be cut short.
        val demoAglFt = if (n.isDemo) n.demoAglM?.let { it * M_TO_FT } else null
        val hField = demoAglFt ?: field?.let { f -> altFt?.let { it - f.elevFt } }
        val onGround = (if (n.isDemo) n.demoOnGround else null)
            ?: (n.takeoffRoll || n.landingRoll || n.phase?.airborne == false)
        val calls = callouts!!.update(Callouts.Sample(System.currentTimeMillis(), n.groundSpeedKt, altFt, hField, vs, onGround))
        for (c in calls) say(ctx, c.words, n.isDemo)
    }

    private fun speedsFor(s: SpotView.Shape) = when (s) {
        SpotView.Shape.NARROW -> Callouts.VSpeeds.NARROW
        SpotView.Shape.WIDE -> Callouts.VSpeeds.WIDE
        SpotView.Shape.QUAD -> Callouts.VSpeeds.QUAD
        SpotView.Shape.REGIONAL -> Callouts.VSpeeds.REGIONAL
        SpotView.Shape.TURBOPROP -> Callouts.VSpeeds.TURBOPROP
        SpotView.Shape.BIZJET -> Callouts.VSpeeds.BIZJET
        SpotView.Shape.GA_SINGLE -> Callouts.VSpeeds.GA_SINGLE
    }

    /** True when sound would go to earbuds or a headset, not the phone speaker. */
    fun headsetConnected(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }.getOrDefault(false)

    private fun ensureTts(ctx: Context) {
        if (tts != null) return
        ttsReady = false
        tts = TextToSpeech(ctx.applicationContext) { st ->
            val t = tts ?: return@TextToSpeech
            if (st == TextToSpeech.SUCCESS) {
                if (t.setLanguage(Locale.UK) < 0) t.setLanguage(Locale.US)
                t.setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                t.setSpeechRate(1.15f)
                ttsReady = true
            }
        }
    }

    private fun say(ctx: Context, words: String, demo: Boolean = false) {
        lastSaid = words
        // A demo runs on the ground, so it may use the phone speaker like "Hear a sample"; a real flight
        // uses the speaker only with its own switch.
        if (!demo && !headsetConnected(ctx) && !Features.isOn(AppFeature.FO_SPEAKER)) return
        val t = tts ?: return
        if (!ttsReady) return
        t.speak(words, TextToSpeech.QUEUE_ADD, null, "fo-" + SystemClock.elapsedRealtime())
    }

    /** "Hear a sample" in Settings: one call, through whatever the output is now (earbuds or speaker). */
    fun sample(ctx: Context) {
        scope.launch {
            kotlinx.coroutines.withContext(Dispatchers.Main) { ensureTts(ctx) }
            repeat(20) { if (ttsReady) return@repeat; delay(150) }
            tts?.takeIf { ttsReady }?.speak("vee one. rotate", TextToSpeech.QUEUE_FLUSH, null, "fo-sample")
        }
    }

    private fun shutdown() {
        tts?.let { runCatching { it.stop(); it.shutdown() } }
        tts = null; ttsReady = false
        callouts?.reset()
    }
}
