# OSM scenery extras: summary

Status: **complete. Built, validated (PASS) and uploaded. Release osm-extras (prerelease, tag at 031375d) has 54 assets. All 54 were downloaded again, matched the local sha256 byte for byte, and passed the validator run against the downloaded zips (0 failures, 17 Dec 2026).**

Branch `grok/osm-extras` (from main 4308c92). Release: https://github.com/BlitzBane/Virtual-Cockpit/releases/tag/osm-extras (prerelease). Licence: ODbL 1.0, "© OpenStreetMap contributors" (see docs/licences/OSM-EXTRAS.md). Rebuild with `tools/osm_extras/run_all.sh`, validate with `tools/osm_extras/validate.py`.

## Results

| Output | Count | Size |
|---|---|---|
| extras tiles (`extras/<key>.json.gz`) | 12,674 tiles, 2,862,612 features | 143.3 MB of .json.gz, in 18 zips = 144,833,178 bytes |
| woods files (`woods/<KEY>.json.gz`) | 5,490 of 6,357 airports (867 have no woods within 10 km), 13,016,511 features | 333.6 MB, in 34 zips = 334,258,983 bytes |
| extras_index.json (also committed as data/extras/index.json) | 12,674 tiles | 3,837,006 bytes |
| woods_index.json (also committed as data/woods/index.json) | 6,357 airports | 2,631,058 bytes |
| **Release total** | 54 assets | **485,560,225 bytes (485.6 MB)** |

Every zip is ZIP_STORED (the .json.gz members are not recompressed) and under 100 MB. The largest is woods_e.zip at 82.1 MB. The biggest single airport files are FKKY (190,620 features, 1.8 MB), EDDH (1.7 MB) and FKKD (1.5 MB). Most woods features are individual natural=tree nodes (11.1 M).

### Extras per kind (worldwide)
| kind | features |
|---|---|
| atc_radar_dome | 4,188 |
| bridge_cable_stay_span | 1,047 |
| bridge_truss_span | 3,245 |
| chimney | 119,404 |
| container_crane | 5,395 |
| container_stack | 327 |
| cooling_tower | 4,197 |
| dam_wall_segment | 274,936 |
| fuel_farm_tank | 826,367 |
| hangar_large | 34,410 |
| hangar_small | 91,463 |
| lighthouse | 15,138 |
| monument_tower | 221,554 |
| oil_tank | 77,478 |
| power_plant_hall | 41,388 |
| stadium_large | 7,742 |
| stadium_small | 56,528 |
| water_tower | 170,561 |
| wind_turbine_tower_nacelle | 476,558 |
| worship_dome | 168 |
| worship_spire | 419,647 |
| worship_tiered_roof | 10,871 |

### Woods per kind (all airports)
| kind | features |
|---|---|
| forest | 482,837 |
| tree | 11,100,218 |
| tree_row | 371,360 |
| wood | 1,062,096 |

### Spot check (from the validator)
Woods = the airport's woods file. Extras = extras features with any vertex within 10 km of the aerodrome reference point.

| Airport | woods per kind | extras per kind (≤ 10 km) |
|---|---|---|
| VOMM | 656: wood 80, forest 5, tree_row 46, tree 525 | 183: water_tower 87, fuel_farm_tank 43, hangar_large 13, hangar_small 2, monument_tower 10, worship_spire 9, worship_tiered_roof 8, dam_wall_segment 6, stadium_small 4, chimney 1 |
| KJFK | 10,858: wood 413, tree_row 23, tree 10,422 (no landuse=forest) | 201: fuel_farm_tank 117, worship_spire 35, hangar_large 21, chimney 7, monument_tower 6, power_plant_hall 4, water_tower 4, stadium_small 3, stadium_large 1, hangar_small 1, dam_wall_segment 1, worship_tiered_roof 1 |
| EGLL | 23,282: wood 2,732, forest 96, tree_row 599, tree 19,855 | 366: worship_spire 125, fuel_farm_tank 105, oil_tank 53, monument_tower 19, stadium_small 14, wind_turbine_tower_nacelle 11, chimney 9, hangar_large 7, power_plant_hall 6, dam_wall_segment 5, water_tower 4, stadium_large 3, hangar_small 2, atc_radar_dome 1, container_crane 1, worship_tiered_roof 1 |

### Validator
`python3 tools/osm_extras/validate.py` checked 20,442,853 items with 0 failures (PASS). The full report is in tools/osm_extras/validate-report.txt.

Geometry problems handled in the build (counts):
- 139 multipolygon relations could not be assembled (broken rings in OSM) and were skipped.
- 1 invalid extras polygon could not be repaired and was skipped.
- 2 woods polygons became invalid after clipping/projection and were repaired with make_valid. That crashed the first build run; the build was re-run with the guard.
- 336 open (unclosed) ways for area-type objects became centroid Points without a footprint.
- 773 tagged non-multipolygon relations (mostly power-plant sites and dams) were skipped.
- Post-pass `s5b_fix_tiles.py`: 6 features whose anchor rounded onto a tile edge were moved to the tile of their written coordinates, and 19 heights that rounded to 0 m were dropped.

## Commits
See `git log origin/main..grok/osm-extras`. Committed: tools/osm_extras/ (pipeline + validator + report), data/extras/index.json, data/woods/index.json, docs/licences/OSM-EXTRAS.md, and this file. No app/, core/, .github/ or gradle files were changed.

## Source

- One OpenStreetMap planet dump: `https://osm-pds.s3.amazonaws.com/2026/planet-261207.osm.pbf` (96,336,880,702 bytes, ETag `78aa6263db98168d51a861db921313cd-5743`). This is the same dump assets2 section 8a used (8a fetched it as planet-latest with the same ETag). **OSM data date: 2026-12-07.**
- It is worldwide and not a regional substitute. The 96 GB planet was never stored. It was streamed three times through osmium (same method as 8a):
  - Pass A: `osmium tags-filter -R` worldwide for the extras tags. For woods, `osmium extract -s simple` over ±20 km squares around every airport was piped into `tags-filter -R`.
  - Pass B: `osmium getid` for the 168.6 M missing way nodes and 2.6 M relation member ways.
  - Pass C: `osmium getid` for the 93.7 M nodes of those member ways.
  - After the merge, a reference check found **0 missing references**, so every way and multipolygon is complete.
- Airports: all 6,357 entries of `data/ground/index.json` from assets2 8a (branch `grok/assets2`, commit e92faf3). That file is not on main, so it was read from that branch without changing it.

## Tag → kind mapping

Kinds are asset ids from `assets/kit/manifest.json`. **Note:** main's manifest has no `osm_mapping`. The landmark assets and their `osm_mapping` field (pointing to `docs/research/osm-landmark-mapping.md`) exist only on `grok/assets2`, so the mapping was read from there. The first matching rule wins (order below):

| # | OSM tags (same object) | kind | geometry |
|---|---|---|---|
| 1 | building=hangar or aeroway=hangar | hangar_large if the footprint's oriented-bbox long side ≥ 48 m, else hangar_small (nodes: hangar_small) | point (+ footprint) |
| 2 | man_made=radar or tower:type=radar | atc_radar_dome | point (+ footprint) |
| 3 | man_made=tower + tower:type=cooling | cooling_tower | point (+ footprint) |
| 4 | man_made=tower + tower:type=observation | monument_tower | point (+ footprint) |
| 5 | man_made=tower + tower:type=communication, unless tower:construction=lattice | monument_tower (per mapping doc) | point (+ footprint) |
| 6 | man_made=chimney | chimney | point (+ footprint) |
| 7 | man_made=water_tower | water_tower | point (+ footprint) |
| 8 | man_made=lighthouse | lighthouse | point (+ footprint) |
| 9 | man_made=storage_tank + content contains oil or fuel | oil_tank | point (+ footprint) |
| 10 | man_made=storage_tank, other or untagged content | fuel_farm_tank (manifest tags it man_made=storage_tank) | point (+ footprint) |
| 11 | man_made=crane + crane:type=gantry_crane | container_crane (its boom part container_crane_boom comes from manifest assemblies) | point (+ footprint) |
| 12 | power=generator + generator:source=wind | wind_turbine_tower_nacelle (+ part wind_turbine_rotor via assemblies) | point |
| 13 | leisure=stadium or building=stadium | stadium_large if capacity ≥ 30 000 or long side ≥ 220 m, else stadium_small | point (+ footprint) |
| 14 | amenity=place_of_worship + roof:shape=dome | worship_dome | point (+ footprint) |
| 15 | amenity=place_of_worship + building=church/cathedral/chapel | worship_spire | point (+ footprint) |
| 16 | amenity=place_of_worship + building=temple/pagoda | worship_tiered_roof | point (+ footprint) |
| 17 | bridge≠no on a highway/railway way + bridge:structure=cable-stayed | bridge_cable_stay_span | LineString |
| 18 | same + bridge:structure=truss | bridge_truss_span | LineString |
| 19 | waterway=dam | dam_wall_segment | LineString (closed ring for area dams; MultiLineString of outer rings for multipolygon dams; Point for dam nodes) |
| 20 | industrial=port + cargo contains container (area) | container_stack (the footprint is the terminal area to fill with stacks) | point (+ footprint) |
| 21 | power=plant, except plant:source only solar/wind | power_plant_hall | point (+ footprint) |

Ambiguities and choices:
- Mapping-doc exclusions that depend only on tags were applied: lattice communication towers, solar/wind plants, cranes that are not gantry cranes, and places of worship without the building/roof tags. Size and height minimums ("minimum to place") were **not** applied. The app should apply them using `footprint` and `height_m`.
- The hangar and stadium size thresholds are our own (VC rule). 48 m is the geometric mean of the hangar_small (25.2 m) and hangar_large (90.8 m) long sides. The stadium rule comes from the mapping doc.
- "oil/storage tank": tanks with content=oil/fuel → oil_tank, all other storage tanks → fuel_farm_tank. If the app only wants oil tanks, it can drop fuel_farm_tank.
- "crane": only gantry cranes have an asset. Other crane types are skipped.
- "container stack": OSM has no tag for a stack. Per the mapping doc, port terminal areas with cargo=container are emitted as kind container_stack with their footprint.
- "bridge spans": bridges with no bridge:structure or another structure value have no asset (mapping doc), so they are not included. bridge:structure tagged only on a man_made=bridge outline is not used.
- A place_of_worship tag on a site polygon with the church tag on a separate building does not match. Both tags must be on the same object.
- Monuments and obelisks (historic=monument, man_made=obelisk) have no asset in the kit and are not included.
- Non-multipolygon relations (for example type=site for a power plant) are skipped. Their member ways/areas are used if they carry the tags themselves.

## File formats (for Claude Code)

**extras/<key>.json.gz**: gzip of one GeoJSON FeatureCollection, WGS84, coordinates rounded to 6 decimals.
- Key = `floor(lat)_floor(lon)`, signed, no padding (`12_80`, `-34_151`). The anchor decides the tile: the Point geometry, or for line features the centre of the line's bounding box. Empty tiles are not written.
- Foreign members on the collection: `tile`, `osm_date` ("2026-12-07"), `osm_source`, `attribution`, `licence`.
- Feature properties: `kind` (asset id), `osm_id` (`n123` / `w123` / `r123` for node / way / relation), `height_m` (number, metres, only if `height` is tagged and parses; ft is converted), `name` (only if tagged).
- **Polygons**: `geometry` is a **Point at the polygon centroid**, and `properties.footprint` is a GeoJSON Polygon or MultiPolygon geometry object with holes. It was simplified to 1 m with Douglas-Peucker (topology preserved) in a local metric tangent plane at the centroid. Nodes have no `footprint`. Open ways for area-type objects become a centroid Point without a footprint.
- Lines (bridges, dams): `geometry` is the OSM way as a LineString, not simplified.

**woods/<KEY>.json.gz**: one per airport that has woods. `KEY` = the `icao` key of `data/ground/index.json` (icao_code, else gps_code, else ident, upper case).
- Foreign members: `airport`, `center` [lon, lat] (the aerodrome reference point from the ground index), `radius_m` 10000, `osm_date`, `osm_source`, `attribution`, `licence`.
- Features: `kind` wood|forest|tree_row|tree, `osm_id`, `leaf_type` (if tagged).
  - wood/forest: Polygon/MultiPolygon clipped to the 10 km circle (an object that only partly enters the circle keeps only the part inside), then simplified to 5 m in an airport-centred azimuthal-equidistant projection.
  - tree_row: LineString clipped to the circle.
  - tree: Point within 10 km.
  - An object tagged both natural=wood and landuse=forest gets kind wood.
- Airports with no woods: no file is written. The index entry has `features: 0`, `file: null`, `zip: null`, the same rule as ground/index.json.

**Indexes**:
- `extras/index.json`: `{version, generated_utc, osm_date, osm_source, attribution, licence, release, key_rule, features, kinds, tiles:[{key, count, bytes, sha256, counts, file, zip}]}`.
- `woods/index.json`: `{..., key_rule, radius_m, simplify_m, empty_rule, features, kinds, airports:[{icao, key_source, ident, name, type, lat, lon, radius_m, features, counts, bbox, bytes, sha256, file, zip, osm_date}]}`. It has the same airports in the same order as the ground index.
- Both are committed as `data/extras/index.json` and `data/woods/index.json` (next to `data/ground/index.json` on assets2). They are also release assets as `extras_index.json` and `woods_index.json` (like `ground_index.json`).

**Zips** (release `osm-extras`, all ZIP_STORED, i.e. not recompressed; each < 100 MB):
- `extras_lat_<b>.zip` holds tiles with lat floor in [b, b+9] (b signed, a multiple of 10). Paths inside: `extras/<key>.json.gz`. A band over 95 MB is split by longitude into `extras_lat_<b>_lon_<l>.zip`.
- `woods_<c>.zip`, by the lower-cased first character of the key (like `ground_<c>.zip`). Paths inside: `woods/<KEY>.json.gz`. It would be split as `woods_<c><d>.zip` if needed.
- The index's `zip` field tells the app which zip to fetch for a tile or airport.

## Known limits
- Woods for an airport come from OSM objects with at least one node inside a ±20 km square around it. A forest polygon that completely surrounds the 10 km circle with no boundary node within 20 km would be missed. This is rare: airports are usually mapped as clearings or inner rings.
- Antimeridian: features or circles that cross ±180° are not split. A few Pacific airports could lose woods on the far side of the line.
- Bridges and dams are not simplified, so they keep full OSM line detail.
