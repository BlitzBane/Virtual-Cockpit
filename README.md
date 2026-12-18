# Virtual Cockpit

An offline-first glass cockpit for Android phones and foldables. Virtual Cockpit turns the phone's own
sensors (GNSS, barometer, motion sensors) plus data saved before departure into a PFD, HUD, moving map,
FMS-style pages and a 3D spot view, so it keeps working in airplane mode from an airliner seat.

It is built for aviation enthusiasts and simmers who want real-world detail (airways, procedures, AD 2
data, terrain, 3D airports) while following a flight as a passenger.

**Not for navigation.** Everything here is for curiosity and entertainment. A phone in a cabin is not an
aircraft sensor.

## Features

- **Instruments:** Canvas PFD (attitude, ground-speed and altitude tapes, VSI, heading arc, red-X flags
  for any invalid source), borderless optical HUD with flight-path marker, HSI with an optional
  moving-map inset.
- **GPS-derived attitude by default:** bank from track rate and pitch from flight-path angle. Phone-sensor
  attitude is available but off by default.
- **Moving map:** MapLibre with offline PMTiles basemap packs (Protomaps / OpenStreetMap), route,
  trail, FIR boundaries, TAWS-style relative terrain colours, day/night shading.
- **Plan and Flight Pack:** saved flights (typed or read from a boarding-pass barcode on the phone),
  airway routing, procedures, and a one-tap Flight Pack download (terrain corridor and MORA, winds aloft,
  METAR/TAF, FIRs, NAT tracks, typical tracks, satellite imagery) for use in airplane mode.
- **3D spot view:** own OpenGL ES 3 renderer with worldwide terrain, real sun position, 3D airports from
  saved OpenStreetMap layouts (markings, lights, PAPI) and a CC0 low-poly scenery kit.
- **Stats for nerds:** every raw number (satellites by constellation, C/N0, GNSS clock and AGC,
  interference watch, cabin pressure, G-meter, sound level, Wi-Fi portal data) lives here, plus a control
  panel to switch each feature off with a stated fallback.
- **Recorder and Relive:** crash-safe flight recorder with auto start and stop, replay over a map with
  altitude and speed profile, GPX/KML export and a share card.
- **Foldable layouts:** single pane, unfolded PFD + MFD split, hinge-aware tabletop posture and phone
  landscape. Two UI shells share the same data: the classic layout (default) and Glass Deck
  (Settings › Interface).

## Requirements

- Android 10 (API 29) or later. Target and compile SDK 36.
- GNSS is strongly recommended. Barometer, gyroscope, camera, microphone and Wi-Fi are optional; features
  that need a missing input hide themselves and fall back.
- Known gap: GPS MSL altitude is read only on Android 14+ (API 34), so GPS altitude, GPS VSI and GPS pitch
  are blank on Android 10 to 13 until a geoid fallback lands.

## Build

Toolchain (from `gradle/libs.versions.toml` and the wrapper): Gradle 8.14.3, AGP 8.13.0, Kotlin 2.2.21,
KSP 2.2.21-2.0.4, Compose BOM 2025.10.01, MapLibre Android 11.13.5, Room 2.7.2, JDK 17.

```bash
./gradlew :core:navmath:test     # JVM unit tests (what CI runs)
./gradlew :app:testDebugUnitTest # app JVM unit tests (not yet run in CI)
./gradlew assembleDebug          # debug APK
./gradlew bundleRelease          # release bundle (unsigned unless signing values are set)
```

Some assets are fetched by CI at build time and are git-ignored: map glyphs, the bundled world basemap,
flight-number routes and FIR boundaries. A build without them should still compile, but expect no map
labels, no offline world overview, and empty flight-number lookup and FIRs (not verified on a device). See
[CONTRIBUTING.md](CONTRIBUTING.md#build-time-assets) for the commands that fetch them.

The debug build installs as a separate app (`com.adityaapte.virtualcockpit.next`) next to the Play
version and uses a debug-only signing key committed to the repo, so CI debug builds install over each
other. That key is never used for Play.

## Repository layout

| Path | What |
|---|---|
| `app/` | Android app: UI (Compose, Canvas, OpenGL ES 3), stores for offline data, recorder service |
| `core/flightdata/` | Android library: `FlightDataSource` (all sensors into one `NavData` flow) and `FlightRecorder` |
| `core/navmath/` | Pure Kotlin/JVM: filters, phase machine, GPS attitude, AD 2 and ARINC 424 parsers, airways, geometry. Most tests live here |
| `assets/kit/` | CC0 low-poly glTF scenery kit and atlases, shipped in the app as `kit/` |
| `tools/` | Python data pipelines (terrain, satellite, ADS-B, routes, FIR, AAI) and the Blender asset generator |
| `basemap/packs.json` | Basemap pack definitions built by the basemap workflow |
| `.github/workflows/` | App build and smoke test, plus data workflows that publish release assets |
| `docs/` | Architecture, scenery plan and research notes |

More detail: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Contributor and agent rules:
[CONTRIBUTING.md](CONTRIBUTING.md), [AGENTS.md](AGENTS.md).

## Data sources and licences

All data is free and worldwide where a worldwide source exists. Regional sources are labelled as such in
the app.

| Data | Source | Licence |
|---|---|---|
| Airports, runways, frequencies, navaids | OurAirports | Public domain |
| Cities | GeoNames cities15000 | CC BY 4.0 |
| Basemap | Protomaps build of OpenStreetMap | ODbL |
| Airport layouts | OpenStreetMap via Overpass | ODbL |
| Terrain | Copernicus GLO-90 (max per cell), ETOPO 2022 fill | Copernicus terms; ETOPO public domain |
| Satellite imagery | ESA WorldCover Sentinel-2 2021 composite | CC BY 4.0 |
| Typical tracks, as-flown routes, replay traffic | adsb.lol globe history | ODbL |
| Flight-number routes | Virtual Radar Server standing data | CC0 |
| FIR boundaries | VAT-Spy data project (simulation data, not authoritative) | CC BY-SA 4.0 |
| Weather | aviationweather.gov (METAR/TAF), Open-Meteo (winds aloft) | Public domain; CC BY 4.0 |
| Procedures (US only) | FAA CIFP | Public domain |
| AD 2 and ENR (India only) | AAI eAIP, parsed on the phone | AAI terms |
| NAT tracks | FAA NOTAM site | Public |
| Scenery kit | Generated in this repo (`tools/assets`) | CC0 1.0 |
| Fonts | B612 Mono, Inter, Sora | SIL OFL |

The in-app Settings page carries the attribution text. The repository has no top-level licence for the
app code yet.
