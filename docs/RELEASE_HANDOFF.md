# Release handoff: Virtual Cockpit 2.21.0 (70)

> **Update 21 Dec 2026: ship 2.21.0 (70), not 2.20.0 (69).** 69 was never uploaded; Play's newest is
> 2.19.0 (68) on closed testing. 70 = 2.20.0 plus GPS-only attitude on every axis (bank capped at 35°,
> one smoothed `DisplayAttitude`), heading from GPS track, and the arrival QNH reset (branch
> `claude/gps-attitude-qnh`, merged with the version bump). Flown BOM-MAA on 21 Dec. A 58 min red X
> mid-flight was GPS loss (phone in the seat-back), not a bug; Aditya wants the red X, no sensor
> fallback in flight. Sign the `virtual-cockpit-release-unsigned.aab` from the "Debug build N (main)"
> pre-release built from the merge commit (check versionCode 70), not build 312. Closed-test
> requirements are complete, so "Apply for production" is open in Play Console. The rest of this
> file still applies; read 69 as 70 and 2.20.0 as 2.21.0.

Written on 18 Dec 2026 for a Claude Code session on Aditya's Windows PC that has not seen the
earlier work. Read this whole file, then AGENTS.md, CONTRIBUTING.md and README.md, before acting.

## Prompt to paste into Claude Code

```
Read docs/RELEASE_HANDOFF.md in the Virtual Cockpit repo and follow it. Pull main first.
Goal: test 2.20.0 (69) on my Galaxy Fold, then sign the release bundle with my EXISTING
upload key and get it ready for Play internal testing. Ask me before installing anything on
the Fold, before using any keystore password, and before uploading to Play. Never create a
new signing key. Never commit keys, passwords or keystore.properties. Work on a new
claude/ branch if you change code; main stays untouched unless I say merge.
```

## Where things stand

- Repo: github.com/BlitzBane/Virtual-Cockpit. The release commit on `main` is `5442ddf`
  (PR #11, the airport-list fix, on top of PR #9), version 2.20.0, versionCode 69. CI on
  main is green. Later commits on main (such as this note) don't change the app.
- Play Console shows 2.19.0 (68) live. An internal testing release draft named
  "69 (2.20.0)", with release notes, is open in Aditya's Chrome at the upload step.
- The bundle to sign: GitHub pre-release "Debug build 312 (main)", built from `5442ddf`,
  asset `virtual-cockpit-release-unsigned.aab` (107,160,419 bytes, SHA-256 starting
  `de73829951f2b928`, package `com.adityaapte.virtualcockpit`, versionName 2.20.0,
  versionCode 69, unsigned). The same release has `virtual-cockpit-debug.apk`.
- Do NOT sign the older bundle from "Debug build 307 (main)": it lacks the airport-list fix.
- Nothing has been tested on the Fold yet. Every check so far was CI (build, navmath tests,
  emulator launch-and-crash smoke) and Aditya's own installs of debug builds 299 to 304 and 310.

## Branch history

- `claude/project-thread-td062r` (tip `9501b3c`) was Aditya's real working line: take-off,
  scenic and landing demos, the A320 and 737 only aircraft list, Grok scenery. It was never
  merged on its own. Do not change this branch.
- PR #8 merged the repo docs (README, AGENTS.md, ARCHITECTURE.md, CONTRIBUTING.md) into main
  (`501caf1`).
- `claude/planetarium-fo-citylabels-td` (tip `a758a82`) = td062r + main + the new features
  below + the version bump. PR #9 merged it into main as a fast-forward (`9db9314`), so main
  now holds everything from td062r.
- `claude/planetarium-fo-citylabels` (`30dd06e`) is an older, superseded cut of the same
  features taken from the old main. Ignore it.
- `claude/airport-list-fix` (`ea80477`) merged into main via PR #11 (`5442ddf`).
- All branches were kept. Other branches (grok/*, forge/*, other claude/project-thread-*)
  belong to other work; leave them alone.

## What 2.20.0 adds (each is a switch in Settings, all on by default except FO_SPEAKER)

- CITY_LABELS: city names in the 3D spot view and the HUD map (GeoNames, worldwide, offline).
- SKY: window planetarium. Stars, planets and the Moon in the 3D view at night, plus a
  Window sky list in Around.
- SAT_PASSES: ISS, bright satellite and Starlink passes. Orbits are saved by the Flight Pack
  step "orbits" from CelesTrak.
- FIRST_OFFICER: First Officer callouts in earbuds (V1, rotate, positive rate, landing
  heights). Callouts also fire in the take-off and landing demos.
- FO_SPEAKER: lets callouts use the phone speaker when no earbuds are connected. Off by
  default. Demos speak on the speaker anyway.
- TERRAIN_3D: detailed 3D terrain round 1,173 large airports in the spot view.
  - Data: Copernicus GLO-30 (30 m) near the airport with a 90 m ring further out. Seven
    airports (the Armenia/Azerbaijan gap) use GLO-90.
  - Size: about 0.1 to 0.2 MB per airport. It is fetched by the Flight Pack step "terrain3d"
    and also on demand when the spot view opens near an airport.
  - Source: GitHub release `terrain-hi30` in this repo, built by
    `.github/workflows/terrain-hi30.yml` with `tools/terrain/build_hi30.py` (it runs in a
    Python venv). Its index is `index.json`: `airports{ident: [lat, lon, block, offset,
    length, src]}`. The app reads it with HTTP Range requests (`TerrainDetail.kt`).
  - The release layout is now an API: do not rename or delete the release or its assets.
  - Runways, taxiways, aprons and terminals are flattened onto a fitted plane where an OSM
    airport layout is saved, so the airport sits level on the terrain.
  - The older warning terrain (`terrain-dem60`, 1 arc-minute) is unchanged.
- The original Play app icon (`@mipmap/virtualcockpitico`) is back.

## Fixes made along the way

- Depth-pass runway fix (`8ab882b`): the detail terrain was drawn with glPolygonOffset in the
  airport layer's depth prepass, so it hid the runway and taxiway paint. The offset now
  applies only in the colour pass (`SpotView.kt`, `drawPatches(colour)`). Aditya confirmed
  runways show over the terrain at VOMM in build 304.
- FO callouts in demos (`ae13774`).
- Airport list fix (`ea80477`, PR #11): Brief found no airports ("VOMM: No match", "airport
  MAA is not in the airport list") on Aditya's debug app. That install went 290 (schema 4)
  -> 298 (old main, schema 3) -> 299 and later (schema 4). Room's destructive migration
  emptied the tables, but the "seed_complete_v4" marker from build 290 survived, so the app
  never reloaded the bundled CSVs. `AirportRepository.ensureSeededFromAssets` now checks the
  marker against the airport and runway counts and reseeds if they are empty. Aditya
  confirmed build 310 fixed it. Store users coming from 2.19.0 (68, schema 3) were never
  affected. If Brief ever finds no airports again, check this first.

## Known risks

- Sensors and GPS listeners register on the main looper (`FlightDataSource.kt`, around lines
  758, 783 and 839). It worked in testing but could cause jank on a busy main thread.
- TERRAIN_3D is on by default and also downloads over mobile data (small, about 0.2 MB per
  airport).
- The `terrain-hi30` GitHub release must stay published, or detail terrain silently falls back
  to the 1.85 km mesh.
- Not tested on the Fold, folded or unfolded.
- Release builds have no R8 (`isMinifyEnabled = false`), so nothing new there.
- Manifest permissions are unchanged from 2.19.0. AirportDatabase.VERSION is 4 with
  destructive migration, which is safe because it holds reference data only.

## 1. Build and install the debug build

Debug builds install next to the store app: package `com.adityaapte.virtualcockpit.next`,
signed with the committed debug key.

Toolchain: JDK 17, Android SDK 36, Gradle wrapper (8.14.3), AGP 8.13.0, Kotlin 2.2.21.

Option A, quickest: download `virtual-cockpit-debug.apk` from the "Debug build 312 (main)"
pre-release. It was built from `5442ddf`.

Option B, local build:

```
git checkout main
git pull
gradlew.bat :core:navmath:test
gradlew.bat assembleDebug
```

A local build without the build-time assets compiles but has no map label fonts, basemap,
routes or FIR boundaries. Fetch them first with the commands in CONTRIBUTING.md, section
"Build-time assets" (run them in Git Bash). Never commit those assets.

Install, only after Aditya says yes and the Fold is connected with USB debugging on:

```
adb devices
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

After testing, force-stop the test app:

```
adb shell am force-stop com.adityaapte.virtualcockpit.next
```

## 2. Fold test checklist

Test in portrait and landscape, and both folded (cover screen) and unfolded. Keep it lean.

- [ ] App launches without a crash; Settings shows the six switches above.
- [ ] Spot view at VOMM (Chennai): hills and terrain detail visible round the airport.
- [ ] Runways, taxiways and airport props drawn over the terrain, not hidden by it.
- [ ] No visible seams or gaps where the 30 m patch meets the 90 m ring and the coarse mesh.
- [ ] Stats for nerds / diagnostics line "TERRAIN DETAIL ..." shows the patch loaded.
- [ ] Frame rate smooth in the spot view with terrain on; compare with TERRAIN_3D off.
- [ ] Take-off, scenic and landing demos present and running; FO callouts heard in the
      take-off and landing demos.
- [ ] Planetarium: stars, planets and Moon at night in the 3D view; Window sky list in Around.
- [ ] City labels in the spot view and HUD map.
- [ ] Satellite passes listed after the Flight Pack "orbits" step.
- [ ] Fold and unfold while the spot view is open: no crash, layout recovers.
- [ ] Force-stop the test app afterwards.

Report findings to Aditya. If a fix is needed, make it on a new `claude/` branch, let CI go
green, and ask before merging.

## 3. Sign the release bundle with the EXISTING upload key

Earlier store releases were signed on this PC with Aditya's upload key, using `jarsigner`
(see the comment in `.github/workflows/android.yml`) or via a local, git-ignored
`keystore.properties` read by `app/build.gradle.kts`. The key never goes to CI.

Rules:
- Never generate a new key or keystore. A new key will not match Play's upload certificate.
- Never commit the keystore, `keystore.properties`, passwords or their paths. Never print a
  password in the chat or a log.
- Ask Aditya where the keystore is if it is not obvious, and let him type passwords himself.

Find the key: look for an existing `keystore.properties` in the repo folder (it is
git-ignored, so it may already be there), the `VC_KEYSTORE_FILE` / `VC_KEY_ALIAS`
environment variables, or a `.jks` / `.keystore` file Aditya names. Ignore
`keystore/debug.keystore`; that is the debug key.

Way 1, sign the CI bundle (matches CI exactly):

First check it is the build 312 bundle: `certutil -hashfile virtual-cockpit-release-unsigned.aab SHA256`
must start with `de73829951f2b928`.

```
jarsigner -verbose -sigalg SHA256withRSA -digestalg SHA-256 ^
  -keystore <path-to-upload-keystore> ^
  -signedjar virtual-cockpit-2.20.0-69-signed.aab ^
  virtual-cockpit-release-unsigned.aab <key-alias>
```

jarsigner prompts for the passwords; Aditya types them.

Way 2, local signed build: with `keystore.properties` present (keys `storeFile`,
`storePassword`, `keyAlias`, `keyPassword`), run `gradlew.bat bundleRelease`. Output:
`app\build\outputs\bundle\release\app-release.aab`. This needs the build-time assets too.

Verify before upload:

```
jarsigner -verify -verbose -certs virtual-cockpit-2.20.0-69-signed.aab
keytool -list -v -keystore <path-to-upload-keystore> -alias <key-alias>
```

- jarsigner must say "jar verified".
- The certificate SHA-256 must match the upload key certificate in Play Console
  (Test and release > App integrity > App signing > Upload key certificate).
- Check package `com.adityaapte.virtualcockpit`, versionCode 69, versionName 2.20.0.

Optional: test the signed release itself on the Fold with bundletool (`build-apks --mode
universal`, then `install-apks`), only with Aditya's yes. It replaces the store app's data
only if it is the same package and key, so ask first.

## 4. Play internal testing

- Upload and rollout are Aditya's steps. Do not upload or roll out without his explicit yes.
- The draft "69 (2.20.0)" with notes is already open in his Chrome. He uploads the signed .aab
  there, checks for warnings, and starts the internal testing rollout first.
- Data safety: compare with the current form before saving. Nothing new collects personal
  data. New network calls are GitHub releases (terrain-hi30) and CelesTrak (satellite orbits);
  neither sends personal or location data beyond a normal HTTP request. Permissions are
  unchanged. Expect no Data safety change, but let Aditya confirm.
- Production only after internal testing looks good, and only on his word.
