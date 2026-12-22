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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.Color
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("SETTINGS", color = Av.text, style = AvType.title)
            Text(versionText, color = Av.muted, style = AvType.telemetrySmall)

            AvCard(
                title = "DISPLAY", subtitle = "Every page follows the theme; only map tiles and 3D scenery keep natural colours.",
                trailing = {
                    androidx.compose.material3.Icon(
                        androidx.compose.ui.res.painterResource(R.drawable.ic_avionics_night_nvg), contentDescription = null,
                        tint = Av.cyan, modifier = Modifier.padding(4.dp)
                    )
                }
            ) {
                AvSegmented(
                    listOf(AvThemeMode.GLASS_DARK to "GLASS DARK", AvThemeMode.NIGHT_NVG to "NIGHT NVG", AvThemeMode.DAYLIGHT to "DAYLIGHT"),
                    AvThemeState.mode
                ) { AvThemeState.set(ctx, it) }
                Hint(when (AvThemeState.mode) {
                    AvThemeMode.GLASS_DARK -> "GLASS DARK: the default glass cockpit."
                    AvThemeMode.NIGHT_NVG -> "NIGHT NVG: red/amber on black to keep your night vision."
                    AvThemeMode.DAYLIGHT -> "DAYLIGHT: high-contrast light panels for a sunny window seat."
                })
            }

            AvCard(title = "INTERFACE", subtitle = "Standard: the flight-proven layout (build 205). GLASS DECK: the new full-screen 3D HUD shell with lenses and sheets.") {
                val glass by UiShell.glassDeck.collectAsState()
                AvSegmented(listOf(false to "STANDARD", true to "GLASS DECK"), glass) { UiShell.setGlassDeck(ctx, it) }
            }

            AvCard(title = "FLIGHT RECORDER", accent = if (nav.recording) Av.red else Color.Unspecified) {
                LinkRow(if (nav.recording) "● Recording now · recordings, check and share" else "Recordings, check and share") { page = SettingsPage.RECORDINGS }
            }

            AvCard(title = "INSTRUMENT SOURCES", subtitle = "Where attitude, altitude and heading come from.") {
                Field("Attitude source", "GPS works out bank and pitch from the flight path (turn rate and climb angle) only, so it does not matter how you hold or rest the phone: use it as an airline passenger. BLEND adds the phone's gyro between GPS fixes for a quicker roll-in, and needs a fixed mount. SENSORS uses the phone's own tilt and needs a fixed mount.") {
                    AvSegmented(listOf(AttitudeMode.GPS to "GPS", AttitudeMode.BLEND to "BLEND", AttitudeMode.SENSORS to "SENSORS"), nav.attitudeMode) { chooseAttitude(ctx, flight, it) }
                }
                AvDivider()
                Field("Altitude source", "AUTO uses the barometer while it agrees with GPS, and switches to GPS altitude in a pressurised cabin, where the barometer reads cabin altitude.") {
                    AvSegmented(listOf(AltitudeMode.AUTO to "AUTO", AltitudeMode.BARO to "BARO", AltitudeMode.GPS to "GPS"), nav.altitudeMode) { flight.setAltitudeMode(it) }
                }
                AvDivider()
                Field("Heading reference", "GPS TRK shows the GPS track, also while taxiing, and keeps the last track when you stop. COMPASS uses the phone's compass, which an airframe disturbs: use it only with the phone away from metal.") {
                    AvSegmented(listOf(HeadingMode.TRACK to "GPS TRK", HeadingMode.MAG to "COMPASS"), nav.headingMode) { flight.setHeadingMode(it) }
                }
                AvDivider()
                AvSettingRow("Altimeter (QNH)", subtitle = "${"%.0f".format(nav.qnhHpa)} hPa") {
                    AvButton("SET QNH", onClick = onOpenQnh)
                }
            }

            AvCard(title = "MOUNT & CALIBRATION") {
                AvSegmented(listOf(MountMode.AUTO to "AUTO", MountMode.FLAT to "FLAT", MountMode.UPRIGHT to "UPRIGHT"), nav.mountMode) { flight.setMountMode(it) }
                AvSettingRow("Calibrate attitude", subtitle = "Hold the phone in its flying position, wings level, then tap.") {
                    AvButton("CALIBRATE") { flight.calibrateAttitude() }
                }
            }

            AvCard(title = "PANELS & DEMO") {
                var autoSw by remember { mutableStateOf(autoSwitchPanes(ctx)) }
                AvSettingRow(
                    "Panel auto-switch",
                    subtitle = "After landing near a route airport the map panel changes to TAXI, after take-off back to MAP, and on descent near the destination to CHARTS. Once per change of flight phase, only from the MAP panel, never while you are reading another panel.",
                    onClick = { autoSw = !autoSw; setAutoSwitchPanes(ctx, autoSw) }
                ) { AvSwitch(autoSw, { autoSw = it; setAutoSwitchPanes(ctx, it) }) }
                AvDivider()
                AvSettingRow(
                    "Demo flight",
                    subtitle = "Simulated flight data for trying the app on the ground.",
                    onClick = { if (nav.isDemo) flight.stopDemo() else flight.startDemo() }
                ) { AvSwitch(nav.isDemo, { if (it) flight.startDemo() else flight.stopDemo() }, accent = Av.amber) }
            }

            AvCard(title = "APP UPDATE") { UpdateSettingRow(recording = nav.recording) }

            AvCard(title = "OFFLINE MAPS", subtitle = "A low-detail world map is built in. Detailed packs exist for India and the US Northeast; elsewhere the Flight Pack saves a map corridor along the route.") {
                LinkRow("Offline basemap packs (India, World, US Northeast)") { page = SettingsPage.OFFLINE }
            }

            AvCard(title = "DEVELOPER") {
                var spotDiag by remember { mutableStateOf(spotDiagnosticsOn(ctx)) }
                AvSettingRow(
                    "3D diagnostics",
                    subtitle = "Shows the DIAG and DUMP tools on the 3D view (measured terrain/camera values, frame dumps). Off for normal flying.",
                    onClick = { spotDiag = !spotDiag; setSpotDiagnostics(ctx, spotDiag) }
                ) { AvSwitch(spotDiag, { spotDiag = it; setSpotDiagnostics(ctx, it) }) }
            }

            AvCard(title = "SAFETY", accent = Av.amber) {
                Body(
                    "Virtual Cockpit is for recreational and educational use only. It is not certified, " +
                        "not a substitute for aircraft instruments, and must not be used for navigation " +
                        "or any safety-of-life decision. GPS, sensors and map data can be wrong, late or missing."
                )
                LinkRow("Show the safety notice again", onClick = onShowNotice)
            }

            AvCard(title = "ACCURACY & PRIVACY") {
                Body(
                    "Speed is GPS ground speed: a phone cannot measure airspeed. Altitude is barometric " +
                        "(set QNH) or GPS above mean sea level, and the PFD always shows which. " +
                        "Bank and pitch come from the GPS track and climb, so they do not depend on how the phone is held; " +
                        "phone-sensor attitude is an option in Settings."
                )
                AvDivider()
                Body(
                    "Works fully offline in flight mode. Location and sensor data are used on this device to draw " +
                        "the instruments, and recordings stay on the phone unless you share them. Some features send a " +
                        "request to outside services, for example route points to Open-Meteo for winds (the first one " +
                        "can be your present position); the privacy policy lists them all."
                )
                val privacyCtx = LocalContext.current
                LinkRow("Privacy policy") {
                    runCatching {
                        privacyCtx.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(PRIVACY_POLICY_URL))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        // No browser: say so instead of failing silently (AGENTS.md rule 3).
                        android.widget.Toast.makeText(privacyCtx, PRIVACY_POLICY_URL, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }

            AvCard(title = "LICENCES") {
                Body(
                    "Airport, runway, frequency and navaid data: OurAirports (public domain).\n" +
                        "Flight-number routes: Virtual Radar Server standing data (CC0).\n" +
                        "Weather: NOAA aviationweather.gov (public domain); winds aloft: Open-Meteo.com (CC BY 4.0).\n" +
                        "FIR boundaries: VAT-Spy data project (CC BY-SA 4.0). Airways: AAI eAIP ENR 4.4 (parsed on the phone).\n" +
                        "Traffic replay, typical tracks and as-flown routes: adsb.lol globe history, ODbL 1.0 (adsb.lol). These are paths actually flown, not published procedures or filed flight plans.\n" +
                        "In-flight Wi-Fi flight data: read only from what each airline portal shows passengers for free.\n" +
                        "Terrain: produced using Copernicus WorldDEM-90 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-90. Gaps: ETOPO 2022, NOAA NCEI (public domain). Fallback: Open-Meteo elevation API.\n" +
                        "Towns and cities: GeoNames (geonames.org), CC BY 4.0, via all-the-cities (MIT).\n" +
                        "Airport layouts, taxi routes and 3D airport scenery: contains information from OpenStreetMap, which is made available here under the Open Database License (ODbL). © OpenStreetMap contributors.\n" +
                        "3D aircraft (generic A320 / 737 class with hinged landing gear): original generic models, CC0 1.0. No airline liveries or brands.\n" +
                        "Night city lights: NASA Earth Observatory / Black Marble (Suomi NPP VIIRS), 2016 (public domain).\n" +
                        "Stars: Hoffleit, D. and Warren, W. H. Jr., 1991, The Bright Star Catalogue, 5th Revised Ed. (preliminary); data via NASA HEASARC.\n" +
                        "Approach-light layouts: typical FAA (Order 6850.2C) and ICAO (Annex 14) systems, drawn per runway size, not surveyed per airport.\n" +
                        "3D scenery kit (airport props, jet bridges, signs, vehicles, landmarks, clouds, moon, star map, terrain detail textures): original work, CC0 1.0.\n" +
                        "Sign lettering: Barlow SemiBold, Copyright 2017 The Barlow Project Authors (https://github.com/jpt/barlow), SIL Open Font License 1.1.\n" +
                        "Landmarks, trees and woods (OSM scenery extras, OSM data of 7 Dec 2026), airport ground files and corrected runway data: contains information from OpenStreetMap, which is made available here under the Open Database License (ODbL) 1.0, https://www.openstreetmap.org/copyright. © OpenStreetMap contributors. The extras database and the tools that build it are in the app's GitHub repository (release osm-extras). Runway table: OurAirports (public domain) corrected with OpenStreetMap data (ODbL).\n" +
                        "Runway threshold elevations (marked ~ where the AIP gives none): produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.\n" +
                        "Terrain detail classes follow the ESA WorldCover 2021 legend (Product User Manual v2.0, CC BY 4.0); no WorldCover data is used.\n" +
                        "Map rendering: MapLibre Native (BSD 2-Clause).\n" +
                        "Offline basemap: Protomaps (BSD), map data © OpenStreetMap contributors (ODbL).\n" +
                        "Map labels: Noto Sans (SIL Open Font License).\n" +
                        "Online map tiles (fallback): © CARTO, map data © OpenStreetMap contributors (ODbL).\n" +
                        "Android Jetpack libraries: Apache License 2.0.\n" +
                        "In-app updates: Google Play Core library (Play Core SDK Terms of Service).\n" +
                        "Fonts: B612 Mono © The B612 Project Authors (Airbus / Intactile DESIGN); Inter © The Inter Project Authors; Sora © The Sora Project Authors. All under the SIL Open Font License 1.1."
                )
                // Full OFL texts ship in assets/licences (required by the licence when the fonts are bundled).
                val ctxLic = androidx.compose.ui.platform.LocalContext.current
                var oflOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                AvButton(if (oflOpen) "HIDE FONT LICENCES" else "FONT LICENCES (OFL 1.1)") { oflOpen = !oflOpen }
                if (oflOpen) {
                    val text = androidx.compose.runtime.remember {
                        listOf("OFL-B612Mono.txt", "OFL-Inter.txt", "OFL-Sora.txt", "OFL-Barlow.txt").joinToString("\n\n────────\n\n") { f ->
                            runCatching { ctxLic.assets.open("licences/$f").bufferedReader().use { it.readText() } }.getOrDefault("$f missing")
                        }
                    }
                    Body(text)
                }
            }

            AvCard(title = "ABOUT") {
                Body("Virtual Cockpit · $versionText\nBuilt by Aditya Apte, Chennai. A personal project inspired by glass-cockpit avionics and flight simulation.")
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Titled control block inside a card: label, the control, then its helper text. */
@Composable
private fun Field(title: String, help: String, control: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Av.text, style = AvType.bodyLarge)
        control()
        Hint(help)
    }
}

@Composable
private fun Hint(t: String) = Text(t, color = Av.dim, style = AvType.caption)

/** Public, versioned privacy policy (also the Play Console privacy policy URL). */
const val PRIVACY_POLICY_URL = "https://github.com/BlitzBane/Virtual-Cockpit/blob/main/PRIVACY.md"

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
