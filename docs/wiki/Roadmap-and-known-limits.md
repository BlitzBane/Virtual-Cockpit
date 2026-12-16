# Roadmap and known limits

## Known limits

- **Not for navigation.** No certified data, no integrity monitoring.
- **No airspeed.** Speeds are groundspeed; TAS/Mach come from forecast winds aloft.
- **Altitude** is GNSS-derived in airliner mode; the cabin barometer is not aircraft altitude.
- **Attitude** is GPS-derived, so it lags 1–2 s; slip/skid and autopilot modes are not shown.
- **GNSS in the cabin** depends on a window seat; dead reckoning bridges short gaps.
- **Procedures** (SID/STAR/approach) are available where an open source exists (FAA CIFP for the US); elsewhere the app uses as-flown and typical tracks.
- **Official charts** exist only where a national eAIP can be fetched on the phone; elsewhere the OSM-generated diagram is used.
- **3D airports** depend on OSM mapping quality at each airport.
- **Aircraft model:** one generic narrowbody (737/A320 class) with animated gear.
- **Performance:** frame jank is measured with `adb shell dumpsys gfxinfo`; that metric counts frames over 16 ms only and does not capture GL-thread stalls, so treat it as a guide.

## Roadmap

- Move Overpass airport extras to a prebuilt **`osm-extras`** release so packs never hit Overpass rate limits.
- Integrate the remaining scenery assets (landmarks, terrain textures, store media) from the asset branches.
- More national chart and procedure providers, added only after a licence check.
- Play Store production release after closed testing.
