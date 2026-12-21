# AGENTS.md

Instructions for coding agents (Claude Code, Codex, Copilot and others) and new contributors working in
this repository. Read this first, then [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and
[CONTRIBUTING.md](CONTRIBUTING.md).

This file replaces the earlier `Agents.md` template. The app has no runtime "agents": it is one Android
app, two libraries, data pipelines in `tools/` and GitHub Actions workflows.

## What the app is

An offline-first glass cockpit for Android phones and foldables, for aviation enthusiasts and simmers
following a flight from a passenger seat. It must work in airplane mode with data saved before
departure. It is not for navigation, and every screen that shows terrain, procedures or charts says so.

## Product rules (do not break these)

1. **Worldwide data only.** Never hard-code a region, route or airport. A test flight or demo airport is
   an example, not a default. Where only a regional source exists (FAA CIFP for US procedures, AAI eAIP
   for India AD 2), label it as regional in the UI and keep the feature working elsewhere.
2. **No paid services, no keys.** Only free, openly licensed data and APIs. No Google, Esri or Mapbox
   imagery or tiles (their terms forbid offline caching). No third-party 3D models, liveries, logos or
   airline marks; models are procedural or CC0 from `tools/assets`.
3. **Offline in flight.** Anything needed in the air is downloaded into the Flight Pack or a pack on the
   ground. An online fallback must fail visibly, never silently.
4. **Capability detection with fallbacks.** Every function that needs an input channel (a sensor, raw
   GNSS, dual-frequency GNSS, microphone, Wi-Fi portal, Flight Pack item) has an `AppFeature` entry in
   `app/.../Features.kt` with its channel and fallback. Hide the UI when the input is absent or the switch
   is off, and do not feed it into derived values.
5. **Raw data lives on Stats for nerds.** Main screens show derived values only. Raw sensor and GNSS
   numbers go on the Stats for nerds pages (`NerdsPane.kt`, `RawDataScreen.kt`).
6. **GPS-derived by default, on every axis.** Bank comes from the GPS track rate, pitch from the
   flight-path angle and heading from the GPS track (held when stopped), with no gyro or compass. Every view
   draws the one smoothed attitude in `DisplayAttitude` (sampled through `NavSmoother`), never its own.
   BLEND (gyro between fixes), SENSORS (phone tilt, `SENSOR_ATTITUDE`, `defaultOn = false`) and COMPASS
   heading are opt-in in Settings.
7. **Every value names its source.** Instruments never draw from an invalid source; they show a red X
   flag instead.
8. **No PC or simulator bridge.** The app is phone-only: no SimConnect or desktop companion unless the
   owner approves one.
9. **Colour carries meaning.** Cyan pilot-set, magenta active route or GPS nav, green valid, amber
   caution or demo, red failed. Use theme tokens (`Av.*`, `PfdTheme`, Glass tokens), never raw colours.

## Where things go

| Change | Put it in |
|---|---|
| Maths, parsers, filters, geometry (no Android) | `core/navmath`, with JVM tests |
| Sensor input, fusion, recording | `core/flightdata` (`FlightDataSource`, `FlightRecorder`) |
| Screens and panes | `app/` (classic shell `AppRoot.kt`, Glass Deck `ui/reimagined/`) |
| Offline data download and storage | an `*Store.kt` in `app/`, data built by a workflow in `tools/` |
| 3D models and atlases | `assets/kit` via `tools/assets` (Blender generator), never hand-edited |
| Data pipelines | `tools/<name>/` plus a workflow in `.github/workflows/` |

## Working rules

- **Build and test** with `./gradlew :core:navmath:test`, `./gradlew :app:testDebugUnitTest` and
  `./gradlew assembleDebug`. See CONTRIBUTING.md for the build-time assets CI fetches.
- **Both shells.** A pane change affects the classic shell and Glass Deck. Check both.
- **Foldables.** Check cover screen, unfolded and tabletop layouts, portrait and landscape. The activity
  handles fold and rotation through `configChanges`, so do not rely on recreation.
- **Main thread.** Parsing, file IO and network go off the main thread; the stores say "call off the main
  thread" where it matters.
- **Do not reintroduce fixed bugs.** The recorder needs a second tap within 4 s to stop (`RecStop.kt`);
  `RecordingService` start and stop changes are coalesced so a stop never lands before
  `startForeground()`. Keep both.
- **Release asset layouts are an API.** Installed apps read `basemap-packs`, `terrain-dem60`, `sat-*`
  and `adsb-*` releases. Do not change file names or formats without keeping the old ones readable.
- **Versions.** Bump `versionCode` and `versionName` in `app/build.gradle.kts` for store builds only, and
  `AirportDatabase.VERSION` when the airport schema or bundled CSVs change.
- **Manifest.** A new hardware-backed permission needs `<uses-feature android:required="false">`.

## Never

- Commit release keys, `keystore.properties`, store credentials, tokens or personal file paths. The only
  key in the repo is `keystore/debug.keystore`, which is debug-only by design.
- Commit flight recordings, screenshots of real flights, or other personal location data.
- Commit generated build-time assets (`app/src/main/assets/basemaps`, `routes`, `fir`, `fonts`).
- Rewrite history on `main` or force-push a branch someone else is working on.
- Upload to an app store or change store listings.

## Branch conventions

- Agent work goes on a branch, for example `claude/<topic>`. Pushes to `claude/**` run the build and the
  emulator smoke test.
- Asset-only branches (scenery kit, research) change nothing under `app/`, `core/` or the Gradle files,
  and describe themselves in a summary file kept with the assets.
