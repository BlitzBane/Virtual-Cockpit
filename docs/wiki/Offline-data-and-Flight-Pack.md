# Offline data and Flight Pack

## Bundled in the APK

- OurAirports airports, runways, frequencies and navaids (CSV → Room DB)
- Cities (15k+) for map labels
- Generic narrowbody model with gear parts, scenery kit models and atlases
- Approach-light layouts, fonts (OFL)

## Offline basemaps

Protomaps vector packs (`.pmtiles`) from the GitHub release **`basemap-packs`**, downloaded in Settings → Offline.

## Flight Pack

Built per saved flight from PLAN, best on Wi-Fi (auto-starts once per plan on Wi-Fi). Steps run in order; each shows WAITING / RUNNING / DONE / SKIPPED / FAILED and is skipped if already on the phone.

| Step | Source | Where |
|---|---|---|
| Airport taxi map | OpenStreetMap ground layouts | Release `assets2-data` (per airport), Overpass fallback |
| AD 2 data and charts | National eAIP where a provider exists | Fetched on the phone, never rehosted |
| Airway route | National ENR 4.4 where a provider exists; otherwise as-flown or direct | Phone |
| As-flown route for the flight number | adsb.lol | Release `adsb-global` / daily `adsb-YYYY-MM-DD` |
| Typical departure/arrival tracks | adsb.lol | Same |
| SIDs, STARs, approaches | FAA CIFP (US airports) | Fetched from FAA |
| North Atlantic Tracks | FAA NAT message | Only if the route crosses the NAT; refresh near departure |
| Route map | Basemap tiles along the route | Basemap packs |
| Weather | METAR, TAF (aviationweather.gov), winds aloft (Open-Meteo) | Fetched at pack time |
| Terrain, MORA, TAWS colours | Copernicus GLO-90 max + ETOPO 2022 | Release `terrain-dem60` |
| Satellite imagery for 3D | Sentinel-2 2021 (ESA WorldCover) | Releases `sat-s2-2021`, `sat-s2-2021-hi` |

Each release is built by a GitHub Actions workflow (see [Building and CI](Building-and-CI)) so the app never depends on a paid or rate-limited API in flight.
