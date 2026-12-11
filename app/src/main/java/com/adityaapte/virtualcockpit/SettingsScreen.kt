package com.adityaapte.virtualcockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.adityaapte.virtualcockpit.flightdata.FlightDataSource
import com.adityaapte.virtualcockpit.flightdata.AttitudeMode
import com.adityaapte.virtualcockpit.flightdata.MountMode
import com.adityaapte.virtualcockpit.flightdata.NavData
import com.adityaapte.virtualcockpit.navmath.AltitudeMode
import com.adityaapte.virtualcockpit.navmath.HeadingMode

private enum class SettingsPage { MAIN, OFFLINE, RECORDINGS }

@Composable
fun SettingsScreen(
    nav: NavData,
    flight: FlightDataSource,
    offlineStyleUri: String,
    onOpenQnh: () -> Unit,
    onShowNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    if (page == SettingsPage.RECORDINGS) {
        RecordingsScreen(nav = nav, flight = flight, onClose = { page = SettingsPage.MAIN }, modifier = modifier)
        return
    }
    if (page == SettingsPage.OFFLINE) {
        BasemapPacksScreen(onClose = { page = SettingsPage.MAIN }, modifier = modifier.fillMaxSize())
        return
    }

    val ctx = LocalContext.current
    val versionText = remember {
        runCatching {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "Version ${p.versionName} (${p.longVersionCode})"
        }.getOrDefault("Version —")
    }

    Column(
        modifier
            .fillMaxSize()
            .background(Av.bg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("SETTINGS", color = Av.text, style = AvType.title)

            Section("DISPLAY THEME")
            ChoiceRow(
                listOf(AvThemeMode.GLASS_DARK to "GLASS DARK", AvThemeMode.NIGHT_NVG to "NIGHT NVG", AvThemeMode.DAYLIGHT to "DAYLIGHT"),
                AvThemeState.mode
            ) { AvThemeState.set(ctx, it) }
            Hint("GLASS DARK: the default glass cockpit. NIGHT NVG: red/amber on black to keep your night vision. DAYLIGHT: high-contrast light panels for a sunny window seat. Every page follows the theme; only the map tiles and the 3D scenery keep their natural colours.")

            Section("FLIGHT RECORDER")
            LinkRow(if (nav.recording) "● Recording now · recordings, check and share" else "Recordings, check and share") { page = SettingsPage.RECORDINGS }

            Section("ATTITUDE SOURCE")
            ChoiceRow(
                listOf(AttitudeMode.AUTO to "AUTO", AttitudeMode.GPS to "GPS", AttitudeMode.SENSORS to "SENSORS"),
                nav.attitudeMode
            ) { flight.setAttitudeMode(it) }
            Hint("GPS works out bank and pitch from the flight path (turn rate and climb angle), so it does not matter how you hold the phone: use it as an airline passenger. SENSORS uses the phone's tilt and needs a fixed mount. AUTO uses GPS above 40 kt.")

            Section("ALTITUDE SOURCE")
            ChoiceRow(
                listOf(AltitudeMode.AUTO to "AUTO", AltitudeMode.BARO to "BARO", AltitudeMode.GPS to "GPS"),
                nav.altitudeMode
            ) { flight.setAltitudeMode(it) }
            Hint("AUTO uses the barometer while it agrees with GPS, and switches to GPS altitude in a pressurised cabin, where the barometer reads cabin altitude.")

            Section("PANEL AUTO-SWITCH")
            var autoSw by remember { mutableStateOf(autoSwitchPanes(ctx)) }
            ChoiceRow(listOf(true to "ON", false to "OFF"), autoSw) { autoSw = it; setAutoSwitchPanes(ctx, it) }
            Hint("ON: after landing near a route airport the map panel changes to TAXI, after take-off back to MAP, and on descent near the destination to CHARTS. It happens once per change of flight phase and only from the MAP panel, never while you are reading another panel.")

            Section("ALTIMETER (QNH)")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${"%.0f".format(nav.qnhHpa)} hPa", color = Av.cyan, style = AvType.telemetryMedium, modifier = Modifier.weight(1f))
                AvButton("SET QNH", onClick = onOpenQnh)
            }

            Section("HEADING REFERENCE")
            ChoiceRow(
                listOf(HeadingMode.AUTO to "AUTO", HeadingMode.MAG to "COMPASS", HeadingMode.TRACK to "GPS TRK"),
                nav.headingMode
            ) { flight.setHeadingMode(it) }
            Hint("AUTO uses the phone's compass when slow and GPS track above 30 kt. In an airliner the compass is disturbed by the airframe, so GPS track is more reliable in flight.")

            Section("MOUNT")
            ChoiceRow(
                listOf(MountMode.AUTO to "AUTO", MountMode.FLAT to "FLAT", MountMode.UPRIGHT to "UPRIGHT"),
                nav.mountMode
            ) { flight.setMountMode(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AvButton("CALIBRATE ATTITUDE") { flight.calibrateAttitude() }
                Text("Hold the phone in its flying position, wings level, then tap.", color = Av.dim, style = AvType.caption, modifier = Modifier.weight(1f))
            }

            Section("DEMO")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AvButton(if (nav.isDemo) "DEMO ON" else "DEMO OFF", selected = nav.isDemo, color = Av.amber) {
                    if (nav.isDemo) flight.stopDemo() else flight.startDemo()
                }
                Text("Simulated flight data for trying the app on the ground.", color = Av.dim, style = AvType.caption, modifier = Modifier.weight(1f))
            }

            Section("OFFLINE MAPS")
            LinkRow("Offline basemap packs (India, World, US Northeast)") { page = SettingsPage.OFFLINE }
            Hint("A low-detail world map is built in. Detailed packs exist for India and the US Northeast; elsewhere the Flight Pack saves a map corridor along the route.")

            Section("DEVELOPER")
            var spotDiag by remember { mutableStateOf(spotDiagnosticsOn(ctx)) }
            ChoiceRow(listOf(true to "ON", false to "OFF"), spotDiag) { spotDiag = it; setSpotDiagnostics(ctx, it) }
            Hint("3D diagnostics: shows the DIAG and DUMP tools on the 3D view (measured terrain/camera values, frame dumps). Off for normal flying.")

            Section("SAFETY")
            Body(
                "Virtual Cockpit is for recreational and educational use only. It is not certified, " +
                    "not a substitute for aircraft instruments, and must not be used for navigation " +
                    "or any safety-of-life decision. GPS, sensors and map data can be wrong, late or missing."
            )
            LinkRow("Show the safety notice again", onClick = onShowNotice)

            Section("ACCURACY")
            Body(
                "Speed is GPS ground speed: a phone cannot measure airspeed. Altitude is barometric " +
                    "(set QNH) or GPS above mean sea level, and the PFD always shows which. " +
                    "Attitude and turn rate come from the phone's motion sensors and depend on how it is mounted."
            )

            Section("PRIVACY")
            Body("Works fully offline in flight mode. Location and sensor data are used only on this device to draw the instruments, and are not sent anywhere.")

            Section("LICENCES")
            Body(
                "Airport, runway, frequency and navaid data: OurAirports (public domain).\n" +
                    "Flight-number routes: Virtual Radar Server standing data (CC0).\n" +
                    "Weather: NOAA aviationweather.gov (public domain); winds aloft: Open-Meteo.com (CC BY 4.0).\n" +
                    "FIR boundaries: VAT-Spy data project (CC BY-SA 4.0). Airways: AAI eAIP ENR 4.4 (parsed on the phone).\n" +
                    "Traffic replay, typical tracks and as-flown routes: adsb.lol globe history, ODbL 1.0 (adsb.lol). These are paths actually flown, not published procedures or filed flight plans.\n" +
                    "In-flight Wi-Fi flight data: read only from what each airline portal shows passengers for free.\n" +
                    "Terrain: produced using Copernicus WorldDEM-90 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. Gaps: ETOPO 2022, NOAA NCEI (public domain). Fallback: Open-Meteo elevation API.\n" +
                    "Towns and cities: GeoNames (geonames.org), CC BY 4.0, via all-the-cities (MIT).\n" +
                    "Map rendering: MapLibre Native (BSD 2-Clause).\n" +
                    "Offline basemap: Protomaps (BSD), map data © OpenStreetMap contributors (ODbL).\n" +
                    "Map labels: Noto Sans (SIL Open Font License).\n" +
                    "Online map tiles (fallback): © CARTO, map data © OpenStreetMap contributors (ODbL).\n" +
                    "Android Jetpack libraries: Apache License 2.0."
            )

            Section("ABOUT")
            Body("Virtual Cockpit · $versionText\nBuilt by Aditya Apte, Chennai. A personal project inspired by glass-cockpit avionics and flight simulation.")

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun <T> ChoiceRow(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(AvSpace.sm)) {
        options.forEach { (value, label) ->
            AvButton(label, selected = value == selected) { onSelect(value) }
        }
    }
}

@Composable
private fun Section(t: String) {
    Text(t, color = Av.green, style = AvType.section, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Hint(t: String) = Text(t, color = Av.dim, style = AvType.caption)

@Composable
private fun Body(t: String) = Text(t, color = Av.text, style = AvType.body)

@Composable
private fun LinkRow(t: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = AvTouch)
            .clip(RoundedCornerShape(AvRadius.sm))
            .background(Av.raised)
            .border(1.dp, Av.lineSubtle, RoundedCornerShape(AvRadius.sm))
            .clickable { onClick() }
            .padding(horizontal = AvSpace.md, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(t, color = Av.cyan, style = AvType.bodyLarge, modifier = Modifier.weight(1f))
        Text("›", color = Av.cyan, style = AvType.telemetryMedium)
    }
}
