# assets2 offline data pipeline (sections 8a, 8b, 8c, 9)

Owner: data worker. Everything here is Python 3 plus osmium-tool, re-runnable end to end:

```bash
sudo apt-get install -y osmium-tool          # tested with osmium-tool 1.18.0, Debian 13
tools/assets2/data/run_all.sh                # rebuild 8a, 8b, 8c (and re-check 9)
tools/assets2/data/run_all.sh --upload       # ...and upload 8a zips to the assets2-data release (needs gh login)
```

`run_all.sh` creates a venv in `$VC_DATA_WORK` (default `/workspace/vc-data-work`) from the pinned
`requirements.txt`. Bulky intermediates live in `$VC_DATA_WORK`; only small outputs are written into the
repo. Every script logs to `$VC_DATA_WORK/logs/<script>.log`, including input URLs, Last-Modified headers,
fetch times (UTC), SHA-256 of downloaded files, and the OSM replication timestamp.

Resources: ~15 GB free disk, ~6 GB RAM, and enough bandwidth to stream the ~96 GB OSM planet **once**
(it is never written to disk; tested at ~45 MB/s, ~35 min).

## Scripts

| step | script | what it does | outputs |
|---|---|---|---|
| 8a.1 | `s8a_01_scope.py` | fetch OurAirports `airports.csv`/`runways.csv`, select scope, assign keys, build clip polygon | `WORK/out/scope.json`, `WORK/osm/clip.geojson` |
| 8a.2 | `s8a_02_planet_extract.py` | `curl planet-latest.osm.pbf \| osmium extract -s simple -p clip.geojson`, then `osmium tags-filter` aeroway / building | `WORK/osm/{clip,aeroway,building}.osm.pbf`, `planet_info.json` |
| 8a.3 | `s8a_03_areas.py` | match each airport to its aeroway=aerodrome polygon (or radius fallback) | `WORK/out/areas.json`, `WORK/osm/area_clip.geojson` |
| 8a.4 | `s8a_04_build.py` | per-airport gzipped GeoJSON, index, per-letter zips | `WORK/out/ground/...`, `WORK/out/release/ground_<c>.zip`, `data/ground/index.json` |
| 8a.5 | `s8a_05_release_upload.sh` | create/update prerelease `assets2-data`, upload zips + `ground_index.json` | GitHub release assets |
| 8b | `s8b_runways_clean.py` | dedupe, fix swapped thresholds and bad headings, fill thresholds from OSM | `data/ourairports_clean/{runways,changes,unresolved}.csv` |
| 8c | `s8c_thresholds_dem.py` | sample Copernicus DEM GLO-30 (GLO-90 fallback) at every threshold | `data/thresholds.csv` |
| 9 | `s9_night_lights_check.py` | access check for NASA Black Marble VNP46A4 / EOG VNL; builds blocks only with `EARTHDATA_TOKEN` | `assets/night/` (not produced, see below) |

## 8a rules

* **Scope**: every OurAirports row with `type` = `large_airport` or `medium_airport`, plus any row with
  `scheduled_service` = `yes` (whatever its type, including heliports, seaplane bases and the few rows
  typed `closed`).
* **Key** ("icao" in outputs and file names): `icao_code`; if empty, `gps_code`; if empty, `ident`;
  upper-cased. `key_source` in index.json says which column was used. On a collision the better type
  keeps the plain key and the other becomes `<KEY>_<IDENT>` (logged).
* **OSM input**: the latest full planet from OpenStreetMap on AWS (`s3://osm-pds/planet-latest.osm.pbf`),
  streamed once and clipped to boxes around every scope airport (half-size 20 km large, 10 km medium,
  6 km others). Geofabrik extracts were tested first but downloaded at ~1 MB/s per connection.
* **Aerodrome polygon** (`s8a_03_areas.py`): (1) an aeroway=aerodrome polygon within 10 km whose
  `icao`/`ref:icao` tag equals the key; else (2) the largest polygon containing the OurAirports point whose
  icao tag is empty or equal to the key; else (3) the nearest such polygon within 1 km; else (4) **fallback**:
  a circle of 3000 m (large), 2000 m (medium) or 1500 m (other) around the OurAirports point.
  `index.json` flags these with `"aerodrome_polygon": false` and `fallback_radius_m`.
* **Features**: the matched aerodrome polygon; every aeroway=runway, taxiway, taxilane, apron, terminal,
  hangar, gate, parking_position, holding_position, stopway, windsock, navigationaid intersecting the
  aerodrome area buffered by 300 m (so localizers and approach-side windsocks just outside the fence are
  kept); every building=* whose representative point is inside the aerodrome area (not buffered).
  Properties kept: `id` (OSM type letter + id, e.g. `w123`), `aeroway`, `building`, `ref`, `name`,
  `width`, `surface`, `height`, `building:levels`. A feature near two airports appears in both files.
  Closed ways tagged aerodrome/apron/terminal/hangar/building become Polygons, the rest LineStrings/Points
  (`osmium_export.json`).
* **Files**: `ground/<first character of key>/<KEY>.geojson.gz` (WGS84, 7 decimals, gzip -9). The ICAO
  part keeps its upper case because it is an identifier, as the spec's path pattern shows. Each
  FeatureCollection carries `icao`, `osm_date`, `attribution`, `licence`. Airports with zero
  features have no file (`"file": null` in the index).
* **Release**: prerelease `assets2-data`, one stored zip per first character, `ground_<char>.zip`
  (lower-case), each containing `ground/<CHAR>/<KEY>.geojson.gz`; unzip all at one root to get the tree.
  `ground_index.json` there equals the committed `data/ground/index.json`.
* **index.json**: `{version, osm_date, attribution, key_rule, airports: [{icao, key_source, ident, name,
  type, lat, lon, aerodrome_polygon, match, aerodrome_osm_id, fallback_radius_m, features, counts, bbox
  [w,s,e,n], bytes, file, zip, osm_date}]}`.

## 8b rules

See the docstring of `s8b_runways_clean.py` (duplicates, swapped thresholds, OSM fill, heading
tolerance 10 deg vs threshold bearing, ident tolerance 25 deg vs true or WMM-magnetic heading).
`changes.csv` uses the OurAirports runway `id` as `row`; dropped duplicates have field `_row`, new
`deleted`. Rows that still disagree but cannot be fixed safely are listed in `unresolved.csv` and left
unchanged. OSM fill only covers airports in the 8a scope (the clip only holds those).

## 8c rules

Copernicus DEM COGs read through GDAL `/vsicurl/` range requests from the public AWS buckets; only the
1x1 degree tiles containing thresholds are opened, and only their needed internal blocks are fetched.
Nearest-pixel value, EGM2008 heights of the surface model (DSM). See the script docstring for notes.

## 9 night city lights

Built from the public NASA Earth Observatory "Earth at Night" Black Marble 2016 **Grayscale** maps, 500 m
(15 arc-seconds), eight 90x90 degree GeoTIFF tiles BlackMarble_2016_<Q>_geo_gray.tif (A1-D2), no login:
run s9_night_lights_2016.py; it downloads the tiles into WORK/night and writes assets/night/lights_*.png
and assets/night/index.json. The source is a tone-mapped 8-bit display image, **not radiance**; output values
are the source display values after area-average resampling to 1024x1024 (no log, no gamma, no inverse tone curve).
Blocks with max < 2 are skipped. See the script docstring.

Earlier attempt (kept for reference): s9_night_lights_check.py checks access to VNP46A4 on LAADS and EOG VNL,
which both need a sign-in.
