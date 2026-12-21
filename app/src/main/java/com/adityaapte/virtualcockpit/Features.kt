package com.adityaapte.virtualcockpit

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.adityaapte.virtualcockpit.flightdata.DataSources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every app function that a user can switch off on the Stats for nerds control panel, grouped by
 * the input channel it needs. Off = hidden from the UI and never fed into derived values; the
 * fallback takes over. Channel names match [CabinSensors.State.channels].
 */
enum class AppFeature(val label: String, val channel: String, val fallback: String, val core: String? = null, val defaultOn: Boolean = true) {
    KEEP_SCREEN_ON("Keep the screen on while the app is open", "Display", "Phone's normal screen timeout and lock"),
    SCREEN_DIM("Dim after 2 min without a touch (saves battery; tap to brighten)", "Display", "Full brightness all the time"),
    GPS_ATTITUDE("GPS attitude (airliner bank/pitch)", "GNSS", "Phone-sensor attitude", DataSources.GPS_ATTITUDE),
    DEAD_RECKONING("Dead reckoning when GPS drops", "GNSS", "Position freezes at the last fix"),
    WINDOW_SIDE("Window side from satellite shadowing", "GNSS", "Not shown"),
    INTERFERENCE("Interference / jamming watch", "GNSS", "Not shown"),
    SUN_COMPASS("Sun compass (sun clock position)", "GNSS", "Not shown"),
    GNSS_CLOCK("GNSS clock and AGC", "Raw GNSS", "Not shown"),
    IONOSPHERE("Ionosphere (L1/L5 electron content)", "Dual-frequency L5/E5", "Not shown"),
    BARO_ALT("Barometric altitude", "Barometer", "GPS altitude", DataSources.BARO),
    AUTO_QNH("Auto QNH on the ground", "Barometer", "QNH stays as set", DataSources.AUTO_QNH),
    CABIN_PRESSURE("Cabin pressure (ECAM CAB PRESS)", "Barometer", "Not shown"),
    G_METER("G-meter and turbulence log", "Accelerometer", "Not shown"),
    TAKEOFF_TOUCHDOWN("Takeoff and touchdown g", "Accelerometer", "Not logged"),
    VIBRATION_EVENTS("Gear / flap / reverser events (experimental)", "Accelerometer", "Not logged"),
    // Off by default (Aditya, 15 Dec: phone pitch/roll is jittery and useless on the ground; GPS attitude only).
    SENSOR_ATTITUDE("Phone-sensor attitude", "Gyroscope", "GPS attitude", DataSources.SENSOR_ATTITUDE, defaultOn = false),
    COMPASS("Compass heading", "Magnetometer", "GPS track", DataSources.COMPASS),
    CRAB("Crab angle (compass vs track)", "Magnetometer", "Not shown"),
    LIGHT("Ambient light", "Light", "Not shown"),
    SOUND("Sound level (dB only, nothing recorded)", "Microphone", "Not shown"),
    ENGINE_TONE("Engine tone and relative N1", "Microphone", "Not shown"),
    CHIMES("Cabin chime log", "Microphone", "Not logged"),
    WIFI_PORTAL("In-flight Wi-Fi portal flight data", "Wi-Fi", "Phone GPS only"),
    WIFI_AIRLINE("Airline from Wi-Fi name", "Wi-Fi", "Not shown"),
    WINDS("Winds, OAT, TAS and Mach", "Flight Pack", "Not shown"),
    TERRAIN("Terrain, MORA and profile", "Flight Pack", "Not shown"),
    TAWS_MAP("Terrain colours on the map, relative to altitude (TAWS style)", "Flight Pack", "Not shown"),
    HSI_MAP("Moving map inside the HSI rose", "GNSS", "Plain HSI"),
    FIR("FIR boundaries and ATC", "Flight Pack", "Not shown"),
    PROCEDURES("SIDs, STARs and approaches (US)", "Flight Pack", "Not shown"),
    NAT_TRACKS("North Atlantic Tracks", "Flight Pack", "Not shown"),
    TYPICAL_TRACKS("Typical tracks and as-flown routes (adsb.lol, worldwide)", "Flight Pack", "Not shown"),
    TRAFFIC_REPLAY("Traffic in Relive replay (adsb.lol)", "Internet", "Own track only"),
    NIGHT_MAP("Day/night shading on the map", "Flight Pack", "Not shown"),
    LIVEATC("LiveATC button", "Internet", "Not shown"),
    SPOT_VIEW("3D spot view of the aircraft over terrain", "Display", "Not shown"),
    AIRPORT_3D("3D airports in the 3D view (runway markings, taxiways, buildings, lights) from saved OpenStreetMap layouts", "Flight Pack", "Terrain only"),
    SATELLITE("Satellite imagery in the 3D view and Flight Pack (Sentinel-2, about 0.3 MB per degree square)", "Flight Pack", "Terrain colours"),
    TERRAIN_3D("Detailed 3D terrain round large airports in the 3D view (Copernicus GLO-30, about 0.2 MB per airport)", "Flight Pack", "1.85 km terrain"),
    CITY_LABELS("City names in the 3D view and HUD (GeoNames, worldwide, offline)", "Display", "No city names"),
    SKY("Window planetarium: stars, planets and the Moon in the 3D view at night, and a Window sky list in Around", "Display", "Not shown"),
    SAT_PASSES("ISS, bright satellite and Starlink passes (orbits saved with the Flight Pack from CelesTrak)", "Flight Pack", "Not shown"),
    FIRST_OFFICER("First Officer callouts in your earbuds (V1, rotate, positive rate, landing heights)", "Headphones", "Silent"),
    FO_SPEAKER("First Officer may use the phone speaker when no earbuds are connected", "Headphones", "Earbuds only", defaultOn = false),
}

object Features {
    private const val PREFS = "features"
    private const val KEY_OFF = "off"
    private const val KEY_GPS_FIRST = "gps_first_219"
    private const val KEY_FO_SPEAKER = "fo_speaker_off_once"
    private val _off = MutableStateFlow<Set<String>>(emptySet())
    val off: StateFlow<Set<String>> = _off.asStateFlow()
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_OFF, null)
        _off.value = saved?.toSet() ?: AppFeature.entries.filter { !it.defaultOn }.map { it.name }.toSet()
        // 2.19 GPS-first: switch phone-sensor attitude off once on installs that saved their switches earlier.
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (saved != null && !prefs.getBoolean(KEY_GPS_FIRST, false)) {
            _off.value = _off.value + AppFeature.SENSOR_ATTITUDE.name
            prefs.edit().putStringSet(KEY_OFF, _off.value).putBoolean(KEY_GPS_FIRST, true).apply()
        } else if (!prefs.getBoolean(KEY_GPS_FIRST, false)) prefs.edit().putBoolean(KEY_GPS_FIRST, true).apply()
        // First Officer speaker came later and starts off: switch it off once on installs that saved their switches before.
        if (saved != null && !prefs.getBoolean(KEY_FO_SPEAKER, false)) {
            _off.value = _off.value + AppFeature.FO_SPEAKER.name
            prefs.edit().putStringSet(KEY_OFF, _off.value).putBoolean(KEY_FO_SPEAKER, true).apply()
        } else if (!prefs.getBoolean(KEY_FO_SPEAKER, false)) prefs.edit().putBoolean(KEY_FO_SPEAKER, true).apply()
        pushCore(ctx)
    }

    fun isOn(f: AppFeature): Boolean = f.name !in _off.value

    fun set(ctx: Context, f: AppFeature, on: Boolean) {
        _off.value = if (on) _off.value - f.name else _off.value + f.name
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY_OFF, _off.value).apply()
        pushCore(ctx)
        if (f == AppFeature.SOUND || f == AppFeature.ENGINE_TONE || f == AppFeature.CHIMES) CabinSensors.onAudioFeaturesChanged(ctx)
    }

    fun resetAll(ctx: Context) {
        _off.value = AppFeature.entries.filter { !it.defaultOn }.map { it.name }.toSet()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_OFF).apply()
        pushCore(ctx)
    }

    private fun pushCore(ctx: Context) {
        val ids = AppFeature.entries.filter { it.core != null && it.name in _off.value }.mapNotNull { it.core }.toSet()
        runCatching { (ctx.applicationContext as VirtualCockpitApp).flight.setDisabledSources(ids) }
    }
}

/** Collects the switched-off set so a composable recomposes when the user flips a switch. */
@Composable
fun featureOn(f: AppFeature): Boolean {
    val off by Features.off.collectAsState()
    return f.name !in off
}

/** The control panel: every function grouped by input channel, next to the channel's status. */
@Composable
fun FeatureControlPanel(ctx: Context, channels: Map<String, Boolean>) {
    val off by Features.off.collectAsState()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Switch off anything that looks wrong or isn't useful. It disappears from the screens and the fallback takes over.",
            color = Av.dim, fontSize = AvType.sm)
        AppFeature.entries.groupBy { it.channel }.forEach { (channel, list) ->
            val avail = when (channel) {
                "Display", "Flight Pack", "Internet", "Wi-Fi", "Headphones" -> true
                else -> channels[channel]
            }
            val status = when (avail) { true -> "available"; false -> "not on this phone"; null -> "checking" }
            Text("$channel · $status", color = if (avail == false) Av.dim else Av.cyan, fontSize = AvType.base, fontFamily = Av.mono,
                modifier = Modifier.padding(top = 6.dp))
            if (channel == "Display") Text("Foldables: the app stays up over the lock screen when you fold. On Samsung, also set Settings › Display › " +
                "Continue apps on cover screen › Virtual Cockpit, so it carries on without a swipe.", color = Av.dim, fontSize = AvType.xs, modifier = Modifier.padding(start = 6.dp))
            if (channel == "Headphones") {
                Text("Spoken into earbuds only, unless the speaker switch below is on. Ground speed stands in for airspeed, " +
                    "so take-off calls come late into a headwind; landing heights are GPS height above the nearest airport, " +
                    "good to about 30 ft.", color = Av.dim, fontSize = AvType.xs, modifier = Modifier.padding(start = 6.dp))
                Text("HEAR A SAMPLE", color = Av.cyan, fontSize = AvType.base, fontFamily = Av.mono,
                    modifier = Modifier.clickable { FirstOfficer.sample(ctx) }.padding(start = 6.dp, top = 2.dp, bottom = 2.dp))
            }
            list.forEach { f ->
                val on = f.name !in off
                Row(Modifier.fillMaxWidth().clickable(enabled = avail != false) { Features.set(ctx, f, !on) }.padding(start = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.label, color = if (avail == false) Av.dim else Av.text, fontSize = AvType.base)
                        if (!on || avail == false) Text("Fallback: ${f.fallback}", color = Av.dim, fontSize = AvType.xs)
                    }
                    Switch(checked = on && avail != false, enabled = avail != false, onCheckedChange = { Features.set(ctx, f, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = Av.green))
                }
            }
        }
        Text("RESET ALL TO ON", color = Av.amber, fontSize = AvType.md, fontFamily = Av.mono,
            modifier = Modifier.clickable { Features.resetAll(ctx) }.padding(vertical = 8.dp))
    }
}

/**
 * Picks the attitude source and switches on the input it needs, so the Settings choice and the Stats for nerds
 * switches never contradict each other (picking SENSORS with phone-sensor attitude switched off showed the ATT
 * cross).
 */
fun chooseAttitude(ctx: Context, flight: com.adityaapte.virtualcockpit.flightdata.FlightDataSource, mode: com.adityaapte.virtualcockpit.flightdata.AttitudeMode) {
    when (mode) {
        com.adityaapte.virtualcockpit.flightdata.AttitudeMode.SENSORS -> if (!Features.isOn(AppFeature.SENSOR_ATTITUDE)) Features.set(ctx, AppFeature.SENSOR_ATTITUDE, true)
        else -> if (!Features.isOn(AppFeature.GPS_ATTITUDE)) Features.set(ctx, AppFeature.GPS_ATTITUDE, true)
    }
    flight.setAttitudeMode(mode)
}

/** Next attitude source when a key cycles through them: GPS -> BLEND -> SENSORS -> GPS. */
fun com.adityaapte.virtualcockpit.flightdata.AttitudeMode.next(): com.adityaapte.virtualcockpit.flightdata.AttitudeMode = when (this) {
    com.adityaapte.virtualcockpit.flightdata.AttitudeMode.GPS -> com.adityaapte.virtualcockpit.flightdata.AttitudeMode.BLEND
    com.adityaapte.virtualcockpit.flightdata.AttitudeMode.BLEND -> com.adityaapte.virtualcockpit.flightdata.AttitudeMode.SENSORS
    com.adityaapte.virtualcockpit.flightdata.AttitudeMode.SENSORS -> com.adityaapte.virtualcockpit.flightdata.AttitudeMode.GPS
}
