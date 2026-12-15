# Meta prompt for Grok: Virtual Cockpit scenery asset kit + research

Paste everything below the line into Grok.

---

You are contributing assets and research to **Virtual Cockpit**, an open Android flight-companion app
(repo `BlitzBane/Virtual-Cockpit`). It has its own small OpenGL ES 3 renderer (no game engine). It draws
worldwide terrain (Copernicus GLO-90), Sentinel-2 imagery, and now synthetic airports built from
OpenStreetMap data. Your job is a **generic low-poly asset kit** and **research notes**, pushed to the
branch **`grok/assets`** (create it from `main`). Do not edit any app code (`app/`, `core/`).

## Hard rules
1. Original, generic work only. No real airline liveries, logos, brands, trademarks or replicas of
   recognisable real buildings. No assets copied from other games, sims or stores.
2. Licence for everything you produce: CC0 1.0. Put a `LICENSE-ASSETS.md` saying so in `tools/blender/`.
3. Everything must be regenerable: Blender 4.x Python, run headless with
   `blender -b -P tools/blender/build_kit.py -- --out app/src/main/assets/scenery/kit`.
   Seed all randomness. No manual Blender edits that the script cannot reproduce.
4. Never invent facts. In research notes, give a source URL for every claim and mark anything you could
   not verify as `UNVERIFIED`. Numbers from memory are not acceptable.
5. Report real numbers only: triangle counts and file sizes must come from the script's own output.

## Part A: asset kit (glTF 2.0 binary)

### Format contract (the app's parser relies on this exactly)
- `.glb`, glTF 2.0, one mesh per file, one primitive per LOD file, mode TRIANGLES.
- Attributes: `POSITION`, `NORMAL`, `TEXCOORD_0` only (float32). Indices `UNSIGNED_SHORT`.
- No Draco, meshopt, KHR_* extensions, skins, morph targets, animations, cameras or lights.
- Units metres, **Y up**, front faces **+Z** (glTF default). Origin at the centre of the footprint, on the
  ground (y = 0 is the base). Apply all transforms before export.
- One shared texture atlas per category, **not embedded**: `atlas_<category>.png`, 1024x1024 (2048 max),
  sRGB, no alpha except `atlas_trees.png` (alpha cut-out, straight alpha). UVs reference the atlas.
- Two levels of detail per asset: `<id>_lod0.glb` (near, under 300 m) and `<id>_lod1.glb` (far, about 25%
  of LOD0 triangles; a textured box is fine for buildings).
- Windows and night lighting: put lit-window colours in a second atlas `atlas_<category>_night.png`
  (same UVs, black where unlit). The app blends it in at dusk.

### Triangle budgets (LOD0 / LOD1)
| Group | LOD0 | LOD1 |
|---|---|---|
| Terminal modules, hangars | 600-1500 | 150-300 |
| Facade buildings | 100-400 | 12-40 |
| Trees | 40-150 | 4 (2 crossed quads) |
| Light fixtures | 20-60 | 2 (camera-facing quad) |
| Ground vehicles | 150-400 | 12-24 |

Total kit size under **8 MB** (all `.glb` + `.png`).

### Asset list
Airport (category `airport`):
- Terminal modules that tile along a line: `term_straight_40m`, `term_corner`, `term_end`, `term_pier_40m`
  (glass curtain wall, roof edge, airside side +Z). Snap length exactly 40 m. Height 18 m.
- `jetbridge` (static, retracted, 30 m), `hangar_small` (30x25 m), `hangar_large` (80x60 m),
  `control_tower` (45 m, generic cab), `fire_station`, `fuel_farm_tank` (one tank, 15 m dia),
  `cargo_shed` (60x30 m), `radar_dome`, `windsock`, `ils_localizer_array`, `glideslope_mast`.
Buildings (category `facade`), each as a unit block 20x20 m footprint per floor, height 3.5 m per floor,
  built so the app can stretch them to any footprint height: `res_lowrise`, `res_highrise`,
  `commercial_glass`, `commercial_concrete`, `industrial_shed`, `warehouse`. Provide wall and roof
  texture regions in the atlas that tile horizontally (the app also extrudes real footprints and only
  samples these textures).
Vegetation (category `trees`): `tree_broadleaf`, `tree_conifer`, `tree_palm`, `tree_shrub`. Height 10 m
  (palm 12 m, shrub 3 m). The app scales them.
Lights (category `lights`): `light_edge_elevated`, `light_approach_bar` (5 lamps across 4 m),
  `papi_unit` (box housing). Geometry only; the app draws the glow.
Vehicles (category `vehicles`): `tug`, `fuel_truck`, `baggage_cart`, `stairs_truck`, `follow_me_car`,
  generic colours only.

### Manifest
Write `app/src/main/assets/scenery/kit/kit.json`:
```json
{ "version": 1, "assets": [
  { "id": "term_straight_40m", "category": "airport", "lod0": "term_straight_40m_lod0.glb",
    "lod1": "term_straight_40m_lod1.glb", "atlas": "atlas_airport.png",
    "night": "atlas_airport_night.png", "footprint_m": [40, 30], "height_m": 18,
    "snap_m": 40, "tris": [1180, 240], "bytes": [41210, 9800] } ] }
```
(`tris` and `bytes` must be the real values your script measured.)

### Also commit
- `tools/blender/build_kit.py` (the generator), `tools/blender/README.md` (how to run, the table of assets
  with measured tris/bytes), one preview render per category as `docs/scenery/previews/<category>.png`
  (960x540, under 400 KB each).

## Part B: research notes (Markdown, in `docs/research/`)

1. `scenery-data-sources.md`: the best **free, offline-cacheable, worldwide** sources for:
   building footprints and heights (Overture Maps buildings, OSM, Microsoft Global ML Building
   Footprints, Google Open Buildings), roads, water, land cover (ESA WorldCover 10 m), tree/canopy height
   (e.g. Meta/WRI global canopy height), night lights (NASA Black Marble/VIIRS). For each: coverage
   (note India specifically), resolution, licence and exact attribution text, bulk access method that
   needs no API key or payment (S3/Azure/HTTP paths, GeoParquet/PMTiles formats), approximate size per
   100x100 km, and how to cut one area with DuckDB or ogr2ogr in a GitHub Actions runner (give the exact
   query for Overture buildings in a bounding box). Flag any licence that forbids redistribution inside
   an app.
2. `airport-markings-lighting.md`: ICAO Annex 14 (and FAA AC 150/5340-1 where it differs) **dimensions as
   a parameter table I can code from**: runway designators, threshold stripes (count by runway width),
   centreline stripe length/gap/width, aiming point, touchdown zone marks, edge stripes, taxiway centre
   line and edge, holding position markings; lighting: runway edge/centreline/TDZ spacing and colours,
   threshold/end lights, taxiway lights, approach lighting systems (ALSF-II, CAT I Calvert, MALSR, SALS),
   PAPI geometry and angles. Cite the document and section for each row.
3. `svt-conventions.md`: how synthetic vision displays present terrain, runways, the flight path
   marker, zero-pitch line, terrain colouring by height above aircraft and obstacle symbology, from public
   sources (FAA AC 20-167, pilot guides, papers). Describe conventions only; do not copy any vendor's
   artwork.

## Delivery
- Commit in small logical commits to `grok/assets`; message prefix `assets:` or `research:`.
- When done, add `docs/scenery/GROK-HANDOFF.md`: what was produced, the measured totals, any rule you
  could not meet and why, and open questions.
