# Play release playbook

How every Virtual Cockpit store release is cut. Follow it in order and tick each step. It only
records how releases are done; [RELEASE_HANDOFF.md](RELEASE_HANDOFF.md) has the notes for one
particular release. Uploading, saving a release, sending for review and rollout are the owner's
steps, or need his explicit yes (AGENTS.md, "Never").

Package `com.adityaapte.virtualcockpit`. Play App Signing is on, and the upload key lives only on
the owner's PC.

## 1. Cut the build

- [ ] Every change for the release is merged to `main` and CI is green (build, navmath tests,
      emulator smoke).
- [ ] Bump `versionCode` (once Play has seen a code it can't be reused, even from a discarded
      draft) and `versionName` in `app/build.gradle.kts`, in their own commit.
- [ ] Bump `AirportDatabase.VERSION` only when the airport schema or the bundled CSVs changed.
- [ ] Manifest: every hardware feature that a permission implies is declared
      `android:required="false"`: camera, camera.autofocus, microphone, wifi, location,
      location.network, location.gps and the sensors. Otherwise Play filters those devices out.
- [ ] Use the bundle `virtual-cockpit-release-unsigned.aab` from the "Debug build N (main)"
      pre-release whose target is the release commit. Check the versionCode inside it.

## 2. Test on a device (lean: only what changed, plus a launch smoke)

- [ ] Install the debug APK from the same build (`.next` package). Keep the phone unlocked and
      awake while testing (`stay_on_while_plugged_in`), and restore that setting afterwards.
- [ ] Test each changed item in portrait and landscape, on the cover screen and unfolded, and
      fold/unfold once with the 3D view open.
- [ ] Run the take-off, scenic and landing demos. Check attitude, heading and altitude, and look
      for red X flags where a source is valid.
- [ ] Update prompt: `--es vc_shell std --es vc_update available` (or `ready`) shows the banner on the
      debug build. The real flow needs two Play-signed versions that both contain `AppUpdates.kt`:
      install the older one from the test track, publish the newer one, then open the app.
- [ ] Force-stop the test app when done.

## 3. Sign

- [ ] Sign with the existing upload key, the same way as the last release. Never create a new
      key, and never print, commit or log a keystore secret.
- [ ] `jarsigner -verify` says "jar verified", the certificate SHA-256 matches Play's upload key
      certificate (App integrity), and the package, versionCode and versionName are right.

## 4. Closed testing first

- [ ] Closed testing (Alpha): create a release, the owner uploads the signed `.aab` (the browser
      tool can't upload files over 10 MB), and add release notes (en-US, 500 characters at most,
      one line per user-visible change).
- [ ] Read every warning on the release review page. Unknown warnings stop the release.
- [ ] Countries / regions: all of them, plus "make available in new countries".
- [ ] Bundle explorer or Device catalog: write down the supported and excluded device counts. If
      excluded devices went up since the last release, find out why before going on.
- [ ] Pre-launch report (it runs a few hours after upload): no crashes, ANRs or security
      warnings. Check accessibility warnings and the screenshots.
- [ ] The owner sends it for review. Keep 12 or more testers opted in.

## 5. Policy pages (check on every release, update when something changes)

- [ ] Data safety: location is collected for app function, processed on the device and not
      shared. New network calls (GitHub releases, CelesTrak and so on) must not send personal
      data. Update the form if that changes.
- [ ] Declarations: foreground service type `location` (with its video), Advertising ID (none),
      and anything a new permission adds.
- [ ] Content rating questionnaire is current; target audience is 13+ (not designed for
      children); News app: no; App access: no login needed.
- [ ] Store listing: short and full description say "not for navigation", screenshots show the
      current UI, the original icon is used (`virtualcockpitico`), and the privacy policy URL works.
- [ ] Pricing: free, with no countries excluded.

## 6. Production

- [ ] One time only: Dashboard > Apply for production. The questionnaire covers the closed test,
      the app and production readiness. Give concrete answers: how testers were found, the
      feedback received, and what changed because of it. The owner reviews the answers before
      they are submitted. Google says the review usually takes up to about 7 days.
- [ ] Promote the build that passed closed testing (Promote release > Production). Don't upload
      a different build.
- [ ] Staged rollout: 10%, then 20%, 50% and 100%, at least a day apart. Before each step,
      check Android vitals: user-perceived crash rate under 1.09% and ANR rate under 0.47% (the
      bad-behaviour thresholds). Halt the rollout on a spike.
- [ ] Managed publishing is off, so approved changes go live by themselves. Turn it on if a
      release must go live at a chosen time.

## 7. After the release

- [ ] Tag the release commit `v<versionName>` and update the wiki and changelog.
- [ ] Announce it (Discord) only with a draft the owner approved.
- [ ] Trader status must be declared in Play Console by Feb 2027.
