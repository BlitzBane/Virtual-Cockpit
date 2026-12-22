# Architecture

How Virtual Cockpit is put together, as of main at 4308c92 (2.19.0, versionCode 68). File names are
relative to `app/src/main/java/com/adityaapte/virtualcockpit/` unless a module is named.

## Modules

```
:app  ──depends on──>  :core:flightdata  ──api──>  :core:navmath
(Android app)          (Android library)           (pure Kotlin/JVM)
```

- **`:core:navmath`** has no Android dependency, so it is fast to test on the JVM. It holds the maths
  and parsers: `VerticalFilter` (alpha-beta altitude and VSI), `AngleSmoother`, `AltitudeSelector`,
  `HeadingSelector`, `GpsAttitudeEstimator`, `PhaseMachine`, `TakeoffRoll`, `Atmosphere` (baro altitude,
  QNH), AD 2 parser (`Ad2.kt`), ARINC 424 / CIFP (`Arinc424.kt`), airways, NAT tracks, boarding-pass
  barcodes, airport geometry and mesh, a GLB reader. `org.json` is compile-only (Android provides it).
- **`:core:flightdata`** owns the sensors. `FlightDataSource` reads every input and publishes one
  `NavData` snapshot; `FlightRecorder` writes flights to disk.
- **`:app`** is everything the user sees, plus the offline data stores, the foreground recording
  service and the 3D renderer.

## Data flow

```
GNSS / fused location ─┐
GnssStatus, raw GNSS ──┤
rotation vectors, gyro ┤                        ┌─> FlightRecorder (gzip CSV segments)
accel, magnetometer ───┼─> FlightDataSource ────┤
barometer, gravity ────┤   (filters, selectors, └─> StateFlow<NavData> ─> navForUi() ─> NavSmoother ─> UI
hinge angle ───────────┘    phase machine)                                (frame-clock      (per-frame
                                                                           slots, 66 ms)     interpolation)
Offline stores (Flight Pack, Room DB, PMTiles, terrain, sat, kit) ───────────────────────────────> UI panes
```

1. **One source per process.** `VirtualCockpitApp` creates a single `FlightDataSource`, so a recording
   survives the activity being recreated. There are no ViewModels; both UI shells read `nav`
   (`StateFlow<NavData>`, about 100 fields, defined in `core/flightdata/.../NavModels.kt`).
2. **Inputs** (`FlightDataSource.start()`): LocationManager GNSS plus fused location as an indoor
   fallback, `GnssStatus`, game rotation vector (attitude), rotation vector (magnetic heading), gyro,
   accelerometer, linear acceleration, magnetometer, barometer, gravity and, on API 30+, the hinge angle.
   Raw GNSS measurements, light and sound are read in `CabinSensors.kt`.
3. **Gating.** A fresh GNSS fix beats a fused fix. Only `provider == "gps"` counts as GPS for altitude,
   speed and track. MSL altitude comes from `Location.mslAltitudeMeters` on API 34+ only.
4. **Derivation** (`derive`): attitude source (GPS, SENSORS or NONE, by mode and ground speed), take-off
   and landing roll trackers, flight phase (PREFLIGHT, TAXI, TAKEOFF, CLIMB, CRUISE, DESCENT, APPROACH,
   LANDED), magnetic declination from `GeomagneticField`.
5. **UI hand-off** (`TestHooks.kt: navForUi`): a `withFrameNanos` loop samples `nav.value` on shared
   frame-clock slots. `NavSmoother.kt` dead-reckons position, altitude and track between 1 Hz fixes and
   blends out the error over about 0.4 s when a fix arrives; large jumps snap.
6. **Feature switches.** `Features.kt` (`AppFeature`) lists every user-switchable function with its
   input channel and fallback. Off means hidden and never fed into derived values. Some switches map to
   source ids in `core/flightdata/.../DataSources.kt`, passed to `FlightDataSource.setDisabledSources`.

## Recording

- `FlightRecorder` writes a session folder under `Android/data/<package>/files/flights/<UTC start>/` with
  gzip CSV segments (`seg_NNN.csv.gz`; line types FIX, NAV, GRV, ROT, GYR, ACC, MAG, EVT) through a
  non-blocking queue, sync-flushed every second so a killed process still leaves readable data.
- `RecordingService` is a location foreground service with a partial wake lock while recording. It holds
  no logic: `FlightDataSource.onKeepAliveChanged` decides. `START_STICKY` restarts it after a kill.
  Keep-alive changes are coalesced (250 ms) so a quick start-then-stop never reaches Android.
- Stopping needs a second tap within 4 s (`RecStop.kt`).
- Relive (`ReliveScreen.kt`, `ReliveReplay.kt`, pure helpers in `FlightReplay.kt`) replays a session over
  a map with profile scrubbing, traffic, GPX/KML export and a share card.

## UI shells and layouts

- `MainActivity` picks a shell from `UiShell.glassDeck` (Settings › Interface):
  - **Classic** `AppRoot`: sections PLAN, FLY, RELIVE, SETTINGS. FLY panes PFD, MAP, SPOT, FMS, AROUND,
    CHARTS, GROUND, GNSS.
  - **Glass Deck** `ui/reimagined/GlassDeckRoot`: lenses BRIEF, FLY, LOGBOOK; FLY world modes HUD, MAP,
    SPOT, TAXI; tools open as one glass sheet at a time from the Command Pill. Its state machine is in
    `ui/reimagined/state/DeckState.kt`.
  - Both share `RouteController` (route persistence, procedure splicing, leg sequencing) and the legacy
    panes, so a pane change must be checked in both shells.
- `FoldPosture.kt` (`FlyLayout`): SINGLE (cover screen or phone), SIDE_BY_SIDE (unfolded PFD + MFD),
  TABLETOP (hinge-aware, `TabletopPanel`), COMPACT_LANDSCAPE (phone landscape). `configChanges` in the manifest keeps the activity,
  sensors and MapView alive through fold and rotation.
- Theming: `AvTheme.kt` / `AvTokens.kt` / `PfdTheme.kt` (`GLASS_DARK`, `NIGHT_NVG`, `DAYLIGHT`), bridged into
  Glass Deck by `ui/reimagined/theme/GlassBridge.kt`. Colour carries meaning: cyan pilot-set, magenta
  active route or GPS nav, green valid, amber caution or demo, red failed.

## Rendering

- **PFD:** one Compose Canvas (`PfdCanvas.kt`). Every value names its source and nothing is drawn from an
  invalid source (red X instead).
- **HUD:** `ui/reimagined/hud/OpticalHudOverlay.kt`, drawn over the 3D world in Glass Deck.
- **Maps:** MapLibre Android in texture mode (`MapViewComposeHelpers.kt`) so maps can be clipped (HSI
  inset), covered by sheets and placed side by side; capped at 30 fps. Offline style in
  `assets/styles/offlinedarkstyle.json`; packs are read straight from file (`pmtiles://file://`).
- **3D spot view:** own OpenGL ES 3 renderer, no engine (`SpotView.kt`, `SpotRenderer`). Terrain mesh from
  the app's terrain tiles with hill shading, earth curvature and haze; real sun position; aircraft from
  `assets/models/*.obj` with a procedural fallback (`AircraftModels.kt`, `PlaneModel.kt`); 3D airports
  from saved OSM layouts (`AirportLayer.kt`); scenery kit models and atlases (`SceneryKit.kt`, decoded on
  a worker, drawn on the GL thread, procedural colours if the kit is missing).

## Offline data

| Data | Where it comes from | On the phone | Code |
|---|---|---|---|
| Airports, runways, frequencies, navaids | Bundled CSVs (OurAirports) | Room DB, seeded on first start with a completion marker | `AirportRepository.kt`, `AirportDatabase.kt` |
| Cities | Bundled `assets/data/cities15k.csv` | Memory | `AroundPane.kt` |
| Basemap | `basemap-packs` release (PMTiles), world overview bundled | Packs folder | `BasemapPacks.kt` |
| Terrain | `terrain-dem60` release (GLO-90 max, ETOPO fill) | `files/dem`, Flight Pack corridor | `TerrainStore.kt`, `TerrainAwareness.kt` |
| Satellite imagery | `sat-s2-2021`, `sat-s2-2021-hi` releases, HTTP Range reads per cell | `files/sat` | `SatStore.kt` |
| Typical tracks, routes, traffic | `adsb-global` and `adsb-YYYY-MM-DD` releases | Flight Pack | `AdsbStore.kt` |
| Airport layouts | Overpass (OSM) | `files/ground/<ICAO>.json` | `Ground.kt` |
| AD 2, ENR 4.4 (India) | AAI eAIP PDFs, parsed on the phone | `files/aip`, `files/charts` | `AipStore.kt`, `AirwayStore.kt`, `Charts.kt` |
| Procedures (US) | FAA CIFP zip, streamed and filtered on the phone | `files/cifp/<ICAO>.txt` | `CifpStore.kt` |
| Weather | aviationweather.gov, Open-Meteo | Flight Pack | `WeatherStore.kt` |
| NAT tracks | FAA NOTAM feed | Flight Pack | `NatStore.kt` |
| FIRs | Bundled from VAT-Spy at build time | Assets | `FirStore.kt` |
| Flight-number routes | Bundled from VRS standing data at build time | Assets | `FlightRoutes.kt` |
| App updates | Google Play in-app updates (flexible), Play-installed copies only | Play Store | `AppUpdates.kt` |
| Scenery kit | `assets/kit` in this repo | Assets (`kit/`) | `SceneryKit.kt` |

Network is used before flight or opportunistically. Cleartext HTTP is allowed only for a few in-flight
Wi-Fi portal domains (`res/xml/network_security_config.xml`, `WifiPortal.kt`).

## Testing hooks

`TestHooks.kt` reads debug-only launch extras for the CI emulator smoke test (`vc_shell`, `vc_pane`,
`vc_deck`, `vc_demo`, `vc_cam`, `vc_fetch`). Release builds ignore them. `GroundDemo.kt` and the air demo
drive the instruments without a real fix.

## Known structural debt

- `FlightDataSource` registers every sensor listener on the main looper, whether or not the feature that
  uses it is on.
- The `navForUi` frame loop requests a frame every vsync while composed.
- Large files: `FlightDataSource.kt` (about 1,400 lines), `SpotView.kt` (about 1,100), `MapScreen.kt`
  (about 1,000).
- Mutable app state lives in top-level `object` singletons (`Features`, `UiShell`, `AvThemeState` and
  others).
- Most failures are swallowed with `runCatching` and no log line.
- `OfflineDownloadManager.kt` (world tile download) predates the PMTiles packs; whether it is still
  reachable is unverified.
