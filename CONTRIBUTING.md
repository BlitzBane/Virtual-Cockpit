# Contributing

How to build, test and change Virtual Cockpit. Read [AGENTS.md](AGENTS.md) for the product rules every
change must follow, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for how the code fits together.

## Setup

- JDK 17 (the modules use `jvmToolchain(17)`).
- Android SDK with platform 36. Android Studio is optional; the Gradle wrapper (8.14.3) is enough.
- Python 3 for the scripts in `tools/` (standard library only, except where a workflow installs more:
  `h5py numpy` for terrain, `rasterio numpy pillow` for satellite).
- Blender 4.2.3 LTS only if you rebuild the scenery kit (see `tools/assets/README.md`).

## Build-time assets

CI fetches these before building, and `.gitignore` keeps them out of the repo. Run the same steps
locally for a build that matches CI (commands copied from `.github/workflows/android.yml`):

```bash
# Map label glyphs (Noto Sans, OFL), Latin ranges
base="https://raw.githubusercontent.com/protomaps/basemaps-assets/main/fonts"
for stack in "Noto Sans Regular" "Noto Sans Medium" "Noto Sans Italic"; do
  d="app/src/main/assets/fonts/$stack"; mkdir -p "$d"
  for r in 0-255 256-511 512-767 768-1023 8192-8447; do
    curl -sfL --retry 3 -o "$d/$r.pbf" "$base/${stack// /%20}/$r.pbf"
  done
done
d="app/src/main/assets/fonts/Open Sans Regular,Arial Unicode MS Regular"; mkdir -p "$d"
cp "app/src/main/assets/fonts/Noto Sans Regular/"*.pbf "$d/"

# Bundled world overview basemap (zoom 0-6, about 45 MB)
mkdir -p app/src/main/assets/basemaps
curl -sfL --retry 5 -o app/src/main/assets/basemaps/world-low.pmtiles \
  "https://github.com/BlitzBane/Virtual-Cockpit/releases/download/basemap-packs/world-low.pmtiles"

# Flight-number routes (VRS standing data, CC0)
curl -sfL --retry 5 -o /tmp/sd.tgz https://codeload.github.com/vradarserver/standing-data/tar.gz/refs/heads/main
mkdir -p /tmp/sd && tar -xzf /tmp/sd.tgz -C /tmp/sd --strip-components=1
python3 -I tools/routes/build_routes.py /tmp/sd app/src/main/assets/routes

# FIR boundaries (VAT-Spy data project, CC BY-SA 4.0)
B=https://raw.githubusercontent.com/vatsimnetwork/vatspy-data-project/master
curl -sfL --retry 5 -o /tmp/b.geojson $B/Boundaries.geojson
curl -sfL --retry 5 -o /tmp/v.dat $B/VATSpy.dat
mkdir -p app/src/main/assets/fir
python3 -I tools/fir/build_fir.py /tmp/b.geojson /tmp/v.dat app/src/main/assets/fir/fir.geojson
```

These fetch upstream `main`/`master`, so two builds of the same commit can bundle different data.

## Build and test

```bash
./gradlew :core:navmath:test     # pure JVM tests; what CI runs
./gradlew :app:testDebugUnitTest # app JVM tests (Glass Deck state and physics, replay, route, mesh); not in CI yet
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew bundleRelease          # app/build/outputs/bundle/release/app-release.aab
```

- `:core:flightdata` has no tests.
- Live validation tests (`Ad2LiveValidationTest`, `Enr44LiveValidationTest`, `NatLiveValidationTest`)
  skip unless `AD2_TEXT_DIR` or `NAT_HTML` is set; their workflows set them.
- The debug build has package suffix `.next` and version suffix `-debug`, so it installs next to the
  store version. It is signed with the committed debug-only key in `keystore/`.
- Release signing values come from a git-ignored `keystore.properties` or CI environment variables (see
  `app/build.gradle.kts`). Without them `bundleRelease` produces an unsigned bundle. Never commit a
  release key or its properties.

Put new logic that does not need Android in `:core:navmath` with JVM tests. Keep Android-free helpers
for the app (as in `FlightReplay.kt`, `SpotInertia.kt`, `GlassSheet.kt`) pure so they can be tested too.

## Emulator smoke test

`tools/smoke/run.sh` installs the debug APK on an API 34 emulator, sets a GPS fix, launches screens in
both shells at Fold-like cover and unfolded sizes using the debug launch extras in `TestHooks.kt`, and
saves screenshots plus frame-timing stats. It is a launch-and-crash check; feature checks happen on a
real device. In CI it runs only on pushes to `claude/**` branches and never blocks the build.

## Device testing

Test every change on a real device in portrait and landscape. On a foldable, also check cover screen,
unfolded and tabletop. Keep test runs targeted: the changed items plus a short smoke, not a full pass.
Force-stop the app after a test so no demo is left running.

## CI workflows

| Workflow | Runs on | Does |
|---|---|---|
| `android.yml` | push to `main` or `claude/**`, PRs, manual | Fetch build-time assets, `:core:navmath:test`, debug APK (artifact and `debug-build-N` pre-release), unsigned release bundle, emulator smoke on `claude/**` |
| `basemap.yml` | change to `basemap/**`, manual | Build PMTiles packs from `basemap/packs.json` into the `basemap-packs` release |
| `terrain.yml` | change to `tools/terrain/build_dem.py`, manual | ETOPO 2022 tiles into `terrain-dem60` |
| `terrain-glo90.yml` | change to `tools/terrain/build_glo90.py`, manual | Replace them with Copernicus GLO-90 per-cell maxima |
| `sat.yml`, `sat-hi.yml` | change to their script, manual | Sentinel-2 cells and airport detail into `sat-s2-2021` and `sat-s2-2021-hi` |
| `adsb.yml` | daily 07:40 UTC, change to `tools/adsb/**`, manual | adsb.lol day products into `adsb-YYYY-MM-DD`, rolling `adsb-global` |
| `aai-validate.yml` | Mondays 03:17 UTC, parser changes, manual | Check the AD 2 and ENR 4.4 parsers against current AAI PDFs |
| `nat-validate.yml` | Wednesdays 13:25 UTC, parser changes, manual | Check the NAT parser against the live FAA feed |

Data workflows publish GitHub release assets that the app downloads at runtime. Changing a release's
file layout is a breaking change for installed apps: keep the old layout readable or bump the index.

## Changing things safely

- **Version.** Bump `versionCode` and `versionName` in `app/build.gradle.kts` for every store upload;
  each upload must be higher than the last.
- **Room schema.** `AirportDatabase.VERSION` ties the seed marker to the schema. Bump it when tables or
  bundled CSVs change, so phones reseed.
- **Permissions.** Every new hardware-backed permission needs a matching
  `<uses-feature android:required="false">` in the manifest, or the store hides the app from devices
  without that hardware.
- **Both shells.** Panes are shared by the classic `AppRoot` and Glass Deck. Check a pane change in both.
- **Feature switches.** A new function that depends on a sensor, raw GNSS, Wi-Fi or a Flight Pack item
  gets an `AppFeature` entry with its channel and fallback (see AGENTS.md).
- **Attribution.** New data needs its licence in the README table and the in-app attribution in
  Settings.

## Pull requests

- Branch from `main`. One topic per branch.
- Describe what a user would see before and after, then how it was done and how it was tested (unit
  tests, smoke, device and posture).
- Keep generated data, flight recordings and screenshots out of the repo. Large data goes in release
  assets.
