# SUMMARY: branch `grok/assets` (scenery asset kit)

By Skunkworks (asset studio) for Virtual Cockpit · 15 Dec 2026 (IST) · based on `claude/project-thread-td062r` @ d96d549.
**No app code changed.** Nothing under `app/`, `src/`, `core/` or the Gradle files was touched.

## What's here

| Path | What |
|---|---|
| `assets/kit/<category>/<name>_lod0.glb`, `_lod1.glb` | 32 low-poly models: glTF 2.0, Y-up, metres, origin at ground centre unless the anchor says otherwise |
| `assets/kit/nature/<tree>_impostor.glb` | 4 crossed-quad tree impostors (4 tris each) |
| `assets/kit/atlas/<category>.png` and `.json` | 4 procedural 2048² atlases. Normalised UV rects (top-left origin), with tile metres for facades |
| `assets/kit/manifest.json` | Per asset: category, type, tris per LOD, footprint, anchor, tags, notes, materials and LOD rules |
| `assets/kit/LICENSE` | CC0 1.0 (full legal code) for the kit **and** the generator scripts. The rest of the repo is not covered |
| `assets/kit/previews/<category>_sheet.png` | QA contact sheets (LOD0 left, LOD1 right, back faces in magenta) |
| `tools/assets/*.py`, `tools/assets/README.md` | Blender 4.2.3 LTS generator, validator and preview renderer |
| `docs/research/open-scenery-data.md` | Licences, formats, sizes and offline tiling for open building, road, land-cover, canopy and airport data, with India and Play Store notes |

**Rebuild:** `blender -b --factory-startup --python tools/assets/build_all.py` takes about 17 s. Validation is built in, and the command exits non-zero on failure. Two consecutive rebuilds produced byte-identical files (no git diff).

## Counts

- **airport (15):** terminal_straight, terminal_glass_facade, terminal_corner, terminal_pier_end, jetbridge_rotunda, jetbridge_tunnel_a, jetbridge_tunnel_b, jetbridge_cab, hangar_small, hangar_large, control_tower_a, control_tower_b, fuel_farm_tank, cargo_shed, atc_radar_dome
- **airside (10):** runway_edge_light, threshold_light, approach_light, papi_unit, windsock, ils_localizer_array, tug, fuel_truck, bus, stairs_truck
- **city (3 meshes + 4 facade sets):** roof_flat_parapet, roof_gable, roof_hip, plus the texture-only facade sets facade_residential, facade_commercial, facade_industrial, facade_highrise
- **nature (4 + 4 impostors):** tree_palm, tree_broadleaf, tree_conifer, tree_shrub

## Triangle budget (LOD0 ≤ 1500, trees ≤ 300, LOD1 ≤ 25 % of LOD0): all pass

| Category | Asset | LOD0 | LOD1 | LOD1/LOD0 | Footprint x × z × h (m) | Anchor |
|---|---|---|---|---|---|---|
| airport | `atc_radar_dome` | 750 | 84 | 11 % | 9 × 8.863 × 24.01 | ground_center |
| airport | `cargo_shed` | 276 | 32 | 12 % | 70.4 × 41.5 × 11.575 | ground_center |
| airport | `control_tower_a` | 492 | 68 | 14 % | 18.4 × 14.4 × 45.03 | ground_center |
| airport | `control_tower_b` | 518 | 88 | 17 % | 20.4 × 20.4 × 42.43 | ground_center |
| airport | `fuel_farm_tank` | 695 | 70 | 10 % | 28 × 29.5 × 13.6 | ground_center |
| airport | `hangar_large` | 578 | 32 | 6 % | 90.8 × 67.3 × 28 | ground_center |
| airport | `hangar_small` | 202 | 16 | 8 % | 25.2 × 20.9 × 10.116 | ground_center |
| airport | `jetbridge_cab` | 176 | 32 | 18 % | 3.9 × 4 × 7.7 | ground_center |
| airport | `jetbridge_rotunda` | 172 | 38 | 22 % | 5 × 6.4 × 7.7 | ground_center |
| airport | `jetbridge_tunnel_a` | 88 | 12 | 14 % | 3.2 × 14 × 3.2 | rear_floor_center |
| airport | `jetbridge_tunnel_b` | 88 | 12 | 14 % | 2.8 × 14 × 2.9 | rear_floor_center |
| airport | `terminal_corner` | 162 | 22 | 14 % | 33 × 33 × 15.8 | ground_center |
| airport | `terminal_glass_facade` | 290 | 48 | 17 % | 24 × 40.2 × 18.5 | ground_center |
| airport | `terminal_pier_end` | 216 | 40 | 19 % | 18.026 × 36 × 15.6 | ground_center |
| airport | `terminal_straight` | 218 | 38 | 17 % | 24 × 40 × 15.8 | ground_center |
| airside | `approach_light` | 426 | 30 | 7 % | 4.3 × 0.6 × 3.22 | ground_center |
| airside | `bus` | 248 | 32 | 13 % | 3.6 × 13.2 × 3.38 | ground_center |
| airside | `fuel_truck` | 632 | 68 | 11 % | 2.6 × 10.25 × 3.3 | ground_center |
| airside | `ils_localizer_array` | 1464 | 176 | 12 % | 27.9 × 2.2 × 2.47 | ground_center |
| airside | `papi_unit` | 170 | 24 | 14 % | 1.16 × 0.9 × 1 | ground_center |
| airside | `runway_edge_light` | 180 | 18 | 10 % | 0.22 × 0.22 × 0.345 | ground_center |
| airside | `stairs_truck` | 518 | 68 | 13 % | 2.4 × 8.3 × 4.825 | ground_center |
| airside | `threshold_light` | 176 | 20 | 11 % | 0.22 × 0.24 × 0.353 | ground_center |
| airside | `tug` | 304 | 44 | 14 % | 2.62 × 7.2 × 2.6 | ground_center |
| airside | `windsock` | 306 | 32 | 10 % | 4.84 × 1.6 × 6.424 | mast_base |
| city | `facade_commercial` | — | — | — | tile upper 8×4 / ground 8×5 | n/a (texture) |
| city | `facade_highrise` | — | — | — | tile upper 4.5×3.75 / ground 4.5×6 | n/a (texture) |
| city | `facade_industrial` | — | — | — | tile upper 6×6 / ground 6×6 | n/a (texture) |
| city | `facade_residential` | — | — | — | tile upper 6×3 / ground 6×3.5 | n/a (texture) |
| city | `roof_flat_parapet` | 226 | 36 | 16 % | 10 × 10 × 2.72 | roof_base_center |
| city | `roof_gable` | 152 | 6 | 4 % | 12.6 × 8.8 × 4.231 | roof_base_center |
| city | `roof_hip` | 162 | 6 | 4 % | 12.956 × 8.956 × 2.81 | roof_base_center |
| nature | `tree_broadleaf` | 288 | 48 (+4-tri impostor) | 17 % | 7.188 × 6.229 × 9.184 | ground_center |
| nature | `tree_conifer` | 174 | 28 (+4-tri impostor) | 16 % | 5.6 × 5.6 × 13.6 | ground_center |
| nature | `tree_palm` | 246 | 56 (+4-tri impostor) | 23 % | 7.256 × 7.423 × 8.588 | ground_center |
| nature | `tree_shrub` | 240 | 40 (+4-tri impostor) | 17 % | 2.437 × 2.069 × 1.543 | ground_center |

The highest LOD0 is `ils_localizer_array` at 1464, which is under the 1500 cap. The highest LOD1 ratio is 25 % or below for every asset, and `validate.py` enforces it.

## Materials

Each category has three materials:

- `kit_<cat>`: opaque, base-colour atlas only, metallic 0, roughness 0.85
- `kit_<cat>_emissive`: light lenses and obstruction lamps only, `emissiveFactor` 1 plus `emissiveTexture` = atlas
- `kit_<cat>_cutout`: palm fronds only, alpha MASK with cutoff 0.5, double-sided

Images are **external** (`uri: ../atlas/<cat>.png`) so each atlas loads once per category.

## Deviations and notes for Forge

1. **Anchors that are not ground-centre:**
   - `jetbridge_tunnel_a/b` use `rear_floor_center`. They extend along −Z from the anchor, so scale Z to the bridge length.
   - `windsock` uses `mast_base`. The sock overhangs, so its footprint is intentionally off-centre.
   - City roofs use `roof_base_center`. Place them on top of an extruded facade box; the eaves hang below y = 0.
   - `terminal_corner` and `terminal_pier_end` are centred on their wall footprint, not their bounding box.
2. **Atlas images are external URIs, not embedded.** If a loader needs self-contained GLBs, it can embed them at build time, but that duplicates the atlas per file.
3. **City buildings are facade tiles, not meshes.** Extrude OSM or Overture footprints in the renderer and sample with `fract(wall_m / tile_m)`. The ground tile goes once at the base and the upper tile repeats. Rules are in the manifest `notes` and `atlas/city.json`.
4. **PAPI lens colour** is red/white in the atlas. The actual colour should be chosen by the renderer from the viewing angle.
5. **Vehicle beacons are not emissive.** Only airfield light fixtures use the emissive material, as the brief asked.
6. Where `terminal_corner` meets a straight module on an inside corner, the roof overhangs overlap slightly. This is invisible at runtime, but don't z-fight-test it at close range.
7. On the stairs truck, the stair treads are single-sided. A few faint back faces show under the steps in the preview, from below only. This was left in to keep the triangle count down.
8. The approach-light bar in the preview shows a single 5-lamp bar. Real installations repeat it every 30 m, so instance it.
9. No third-party models, textures, fonts, logos, liveries or airline/manufacturer marks were used. Everything is procedural.

## Research highlights (`docs/research/open-scenery-data.md`)

- **Overture buildings** (ODbL; GeoParquet and per-theme PMTiles, monthly) is the best single footprint and height source. It conflates OSM with Microsoft, Google and Esri data.
- **Google Open Buildings** is dual-licensed CC BY 4.0 or ODbL; pick CC BY. It covers South Asia (178 GB of polygons). Its **2.5D Temporal** raster (4 m effective, 2016–2023, heights 0–100 m) is the best open height signal for India.
- **Microsoft footprints:** the README now says **CDLA Permissive 2.0**, while Overture still lists it as ODbL. The March 2024 release added 110M footprints for India, but height coverage there is sparse.
- **Land cover:** ESA WorldCover 10 m is CC BY 4.0, 2,651 COG tiles, about 117 GB globally. Dynamic World is CC BY 4.0 but only available through Earth Engine.
- **Canopy:** Meta/WRI 1 m canopy height (CC BY 4.0, COG on S3) drives per-tree placement. ETH 10 m and Hansen 30 m (both CC BY 4.0) are fallbacks.
- **Airport hints:** OSM `aeroway=terminal|hangar|jet_bridge|tower|windsock|parking_position|…` maps one-to-one onto the kit (mapping table in §6). OurAirports (public domain) and AAI AD 2.12 place runway lights and the ILS.
- **Play Store:** ODbL means attribution, and the baked scenery packs, not the app code, must be offered under ODbL. Rendered output counts as a Produced Work. CC BY 4.0 and CDLA-P-2.0 need attribution only. Keep CC BY-NC sources (OpenAIP, some EOX vintages) out.
- **India:** the DST geospatial guidelines (15 Feb 2021) liberalised publicly available data. The negative-list specifics and the handling of joint civil–military airports are marked unverified, so keep those areas generic.

## Preview sheets

- In the repo (half-size): `assets/kit/previews/{airport,airside,city,nature}_sheet.png`
- Full-size, with per-asset tiles, on the shared box: `/workspace/vc-studio/previews/kit/`
