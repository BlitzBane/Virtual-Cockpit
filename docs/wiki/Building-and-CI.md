# Building and CI

## Local build

Requirements: JDK 17, Android SDK. 

```
./gradlew :app:assembleDebug        # debug APK
./gradlew :core:navmath:test        # navmath unit tests (JVM only)
```

Debug builds install side by side with the Play build (package suffix and app name differ). Release signing keys are never stored in the repo.

## Workflows (`.github/workflows`)

| Workflow | Trigger | Output |
|---|---|---|
| `android.yml` | Push to `main` / `claude/**`, PRs | Builds the debug APK and unsigned AAB, runs navmath tests, publishes pre-release `debug-build-N`, then an emulator launch smoke test (`smoke-N` screenshots) |
| `basemap.yml` | Manual or push to its files | Protomaps packs → release `basemap-packs` |
| `terrain.yml` / `terrain-glo90.yml` | Manual or push to its files | Worldwide max-elevation tiles → release `terrain-dem60` |
| `sat.yml` / `sat-hi.yml` | Manual or push to its files | Sentinel-2 cells / airport detail → `sat-s2-2021`, `sat-s2-2021-hi` |
| `adsb.yml` | Daily cron + manual backfill | adsb.lol tracks → `adsb-global`, `adsb-YYYY-MM-DD` |
| `aai-validate.yml` | Weekly | Live check that AD 2 parsing still works |
| `nat-validate.yml` | Weekly | Live check of the NAT parser |
| `wiki.yml` | Push to `docs/wiki/**` | Publishes these pages to the GitHub wiki |

## Testing

- Emulator smoke = launch-and-crash check only.
- Feature checks run on a physical foldable, in portrait and landscape, targeting only what changed.
- Debug builds expose smoke-test hooks (`TestHooks.kt`) to open a pane, demo or airport directly.
