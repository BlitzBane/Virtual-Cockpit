# SUMMARY: branch `grok/assets` (scenery asset kit)

By Skunkworks (asset studio) for Virtual Cockpit. Updated 15 Dec 2026 (IST). Based on `claude/project-thread-td062r` @ d96d549.

**No app code changed.** Nothing under `app/`, `src/`, `core/` or the Gradle files was touched. History is linear and was never rewritten or force-pushed. The integrator spec update was applied in new commits (2a4f6d9 onward).

## What's here

| Path | What |
|---|---|
| `assets/kit/<category>/<id>_lod0.glb`, `_lod1.glb` | 32 low-poly models (single mesh per file, see the profile below) |
| `assets/kit/nature/<tree>_impostor.glb` | 4 crossed-quad tree impostors (4 tris each) |
| `assets/kit/atlas/<category>.png` and `.json` | 4 procedural 2048² day atlases. The JSON has normalised UV rects (top-left origin), `emissive_regions` and `lit_window_regions`. |
| `assets/kit/atlas/<category>_night.png` | Night atlases for airport, city and airside. Same UVs as the day atlas, RGB. Lit window bays (warm, randomised) plus emissive lamp/lens regions; everything else is black. |
| `assets/kit/manifest.json` | v2 schema. Per asset: id, category, `lod0`/`lod1` {path, tris, bytes}, atlas, night_atlas, footprint_m [w,d], height_m, anchor, front, tags, notes, emissive_regions, alpha_mode, plus design_origin_m / design_anchor / attach_points_m where relevant. All values are measured from the files by `kitmanifest.py`. |
| `assets/kit/LICENSE` | CC0 1.0 for the kit **and** `tools/assets/**` |
| `assets/kit/previews/<category>_sheet.png` | QA contact sheets (LOD0 left, LOD1 right, back faces in magenta) |
| `tools/assets/*.py`, `tools/assets/README.md` | Blender 4.2.3 LTS generator, `validate_gltf.py` (raw GLB parser), `validate.py` (full kit checks), `kitmanifest.py`, preview renderer |
| `docs/research/open-scenery-data.md` | Open building, land-cover, canopy and airport data: licences and tiling |
| `docs/research/airport-markings-lighting.md` | FAA AC 150/5340-1M Chg 1 + AC 150/5340-30J + ICAO Annex 14 Vol I marking and lighting tables, cited by paragraph |
| `docs/research/svt-conventions.md` | SVS conventions (AC 20-185A, AC 20-167B, AC 23-26 (cancelled), NASA TP-2008-215130 and TP-2007-214864), cited by section |

**Rebuild:** `blender -b --factory-startup --python tools/assets/build_all.py`. It builds, renders previews, then validates, and exits non-zero on failure.
**Validate only:**
```
python3 tools/assets/validate_gltf.py
python3 tools/assets/validate.py
```
To also re-import every GLB in Blender, run validate.py under `blender -b --python`.

## Integrator spec compliance

1. **glTF profile.** Every .glb is glTF 2.0 with:
   - 1 scene → 1 node (identity) → 1 mesh → 1 TRIANGLES primitive
   - only POSITION/NORMAL/TEXCOORD_0 attributes, all float32, with UNSIGNED_SHORT indices
   - no extensions, animations, skins, morph targets, COLOR_0, TANGENT or TEXCOORD_1
   - one material, `kit_<category>`

   Emissive is **not** on the material. It is listed in `atlas/<cat>.json → emissive_regions` and in the per-asset manifest `emissive_regions` (detected from UVs). `validate_gltf.py` parses the raw GLB chunks and checks all of this. **68 files checked, 0 failed.**
2. **Units and orientation.**
   - Metres, Y-up. The front faces +Z: terminal airside facade, vehicle noses, tower cab main view, hangar doors, ILS boom face, PAPI lens face, and the jet-bridge aircraft end.
   - The origin is the LOD0 footprint centre on the ground: min y = 0, with x/z bbox centre within ±5 mm (checked). LOD1 shares LOD0's frame.
   - Transforms are applied, and there is a single identity root node.
3. **External atlas.**
   - `images[0].uri` is exactly `../atlas/<category>.png`, with no bufferView image data. The validator resolves the path.
   - Night atlases `airport_night.png`, `city_night.png` and `airside_night.png` use the same UVs. They are referenced from the atlas JSON (`night_image`) and manifest (`night_atlas`).
4. **Manifest.** Every field is in the manifest, and `validate.py` checks tris/bytes/footprint/height against the files.
5. **Size.** The `assets/kit/` total is **6,462,899 bytes (6.463 MB / 6.164 MiB)**, under the 8,000,000-byte limit. That includes previews (~2.29 MB) and the night atlases.
6. **Research.** The two new docs above. Every row cites a URL plus section/paragraph, and anything not confirmed in the source text is marked **(unverified)**.

## Counts

- **airport (15):** atc_radar_dome, cargo_shed, control_tower_a, control_tower_b, fuel_farm_tank, hangar_large, hangar_small, jetbridge_cab, jetbridge_rotunda, jetbridge_tunnel_a, jetbridge_tunnel_b, terminal_corner, terminal_glass_facade, terminal_pier_end, terminal_straight
- **airside (10):** approach_light, bus, fuel_truck, ils_localizer_array, papi_unit, runway_edge_light, stairs_truck, threshold_light, tug, windsock
- **city (3):** roof_flat_parapet, roof_gable, roof_hip
- **nature (4):** tree_broadleaf, tree_conifer, tree_palm, tree_shrub
- **city facade sets (texture-only, 4):** facade_commercial, facade_highrise, facade_industrial, facade_residential
- **nature impostors (4):** one per tree

**Total:** 32 meshed assets × 2 LODs + 4 impostors = 68 GLB files.

## Triangle budget (LOD0 ≤ 1500, trees ≤ 300, LOD1 ≤ 25 % of LOD0): all pass

| Category | Asset | LOD0 tris | LOD1 tris | LOD1/LOD0 | Footprint w × d × h (m) | Bytes (LOD0+LOD1) |
|---|---|---|---|---|---|---|
| airport | `atc_radar_dome` | 750 | 84 | 11 % | 9 × 8.863 × 24.01 | 51144 |
| airport | `cargo_shed` | 276 | 32 | 12 % | 70.4 × 41.5 × 11.575 | 23732 |
| airport | `control_tower_a` | 492 | 68 | 14 % | 18.4 × 14.4 × 45.03 | 31120 |
| airport | `control_tower_b` | 518 | 88 | 17 % | 20.4 × 20.4 × 42.43 | 32008 |
| airport | `fuel_farm_tank` | 695 | 70 | 10 % | 28 × 29.5 × 13.6 | 49328 |
| airport | `hangar_large` | 578 | 32 | 6 % | 90.8 × 67.3 × 28 | 44076 |
| airport | `hangar_small` | 202 | 16 | 8 % | 25.2 × 20.9 × 10.116 | 17744 |
| airport | `jetbridge_cab` | 176 | 32 | 18 % | 3.9 × 4 × 7.7 | 13856 |
| airport | `jetbridge_rotunda` | 172 | 38 | 22 % | 5 × 6.4 × 7.7 | 14032 |
| airport | `jetbridge_tunnel_a` | 88 | 12 | 14 % | 3.2 × 14 × 3.2 | 8108 |
| airport | `jetbridge_tunnel_b` | 88 | 12 | 14 % | 2.8 × 14 × 2.9 | 8136 |
| airport | `terminal_corner` | 162 | 22 | 14 % | 33 × 33 × 15.8 | 15188 |
| airport | `terminal_glass_facade` | 290 | 48 | 17 % | 24 × 40.2 × 18.5 | 22968 |
| airport | `terminal_pier_end` | 216 | 40 | 19 % | 18.026 × 36 × 15.6 | 16132 |
| airport | `terminal_straight` | 218 | 38 | 17 % | 24 × 40 × 15.8 | 18000 |
| airside | `approach_light` | 426 | 30 | 7 % | 4.3 × 0.6 × 3.22 | 23148 |
| airside | `bus` | 248 | 32 | 13 % | 3.6 × 13.2 × 3.38 | 17252 |
| airside | `fuel_truck` | 632 | 68 | 11 % | 2.6 × 10.25 × 3.3 | 35900 |
| airside | `ils_localizer_array` | 1464 | 176 | 12 % | 27.9 × 2.2 × 2.47 | 117772 |
| airside | `papi_unit` | 170 | 24 | 14 % | 1.16 × 0.9 × 1 | 14504 |
| airside | `runway_edge_light` | 180 | 18 | 10 % | 0.22 × 0.22 × 0.345 | 10808 |
| airside | `stairs_truck` | 518 | 68 | 13 % | 2.4 × 8.3 × 4.825 | 38864 |
| airside | `threshold_light` | 176 | 20 | 11 % | 0.22 × 0.24 × 0.353 | 11620 |
| airside | `tug` | 304 | 44 | 14 % | 2.62 × 7.2 × 2.6 | 21040 |
| airside | `windsock` | 306 | 32 | 10 % | 4.84 × 1.6 × 6.424 | 15340 |
| city | `roof_flat_parapet` | 226 | 36 | 16 % | 10 × 10 × 2.72 | 18312 |
| city | `roof_gable` | 152 | 6 | 4 % | 12.6 × 8.8 × 4.231 | 14052 |
| city | `roof_hip` | 162 | 6 | 4 % | 12.956 × 8.956 × 2.81 | 13656 |
| nature | `tree_broadleaf` | 288 | 48 (+4-tri impostor) | 17 % | 7.188 × 6.229 × 9.184 | 34592 |
| nature | `tree_conifer` | 174 | 28 (+4-tri impostor) | 16 % | 5.6 × 5.6 × 13.6 | 15076 |
| nature | `tree_palm` | 246 | 56 (+4-tri impostor) | 23 % | 7.256 × 7.423 × 8.588 | 17900 |
| nature | `tree_shrub` | 240 | 40 (+4-tri impostor) | 17 % | 2.437 × 2.069 × 1.543 | 31492 |

## Deviations and notes for Forge

1. **Recentring.** Assets whose old anchor wasn't the footprint centre were shifted. The shift is recorded as `design_origin_m` (where the old origin now sits).
   - Jet-bridge tunnels and the windsock keep their old pivot as `design_anchor` + `attach_points_m`.
   - City roofs: min y = 0, and the wall-top plane is at `design_origin_m[1]` (gable 0.43 m, hip 0.38 m). Place the roof so that this plane meets the top of the extruded wall.
2. **Single mesh means no sub-node animation.**
   - Windsock: yaw the whole asset about `attach_points_m.mast_base`.
   - Jet bridge: rotunda, tunnel_a, tunnel_b and cab are separate static meshes. Snap them using `attach_points_m` and yaw them about the rotunda `pivot`.
   - The jet-bridge parts were turned 180° in post so that the aircraft end faces +Z.
3. **LOD1 centring tolerance.** LOD1 is in LOD0's frame, so its own bbox centre can drift. The tolerance is max(0.5 m, 10 % of size): windsock ≈0.37 m, palm ≈0.39 m.
4. **Alpha.** Only `tree_palm` and the 4 impostors use alpha MASK (cutoff 0.5) with double-sided. Everything else is opaque and single-sided.
5. **Emissive.** The renderer adds emissive from the night atlas, or from `emissive_regions` UV rects, so the material stays a single plain PBR.
   - PAPI lens colour (red/white) should be chosen by the renderer from the viewing angle (ICAO §5.3.5.26).
6. **City buildings are facade tiles, not meshes.** Extrude OSM/Overture footprints and sample with `fract(wall_m / tile_m)`. The ground tile goes once at the base and the upper tile repeats.
7. Approach-light bars should be instanced along the approach (e.g. 30 m pitch per ICAO crossbar/centreline layouts). Stair treads on the stairs truck are single-sided to save tris.
8. No third-party models, textures, fonts, logos, liveries or airline/manufacturer marks. Everything is procedural.

## Research highlights

- **Markings (`airport-markings-lighting.md`):**
  - FAA AC 150/5340-1M Chg 1 is current; AC 150/5340-30J is current for lighting.
  - FAA threshold stripes are 150 ft × 5.75 ft (¶2.5). ICAO's are ≥30 m × 1.8 m (§5.2.4.5).
  - Aiming point and TDZ geometry come from FAA ¶2.6/¶2.7 and ICAO Table 5-1 / §5.2.6.
  - Pattern A/B hold-short dimensions come from FAA ¶3.3.4.1 / ¶3.4.4.1.
  - Edge lights: ≤200 ft (FAA ¶2.3.1.2.1) vs ≤60 m instrument (ICAO §5.3.9.6).
  - Colour rules: threshold green, end red, taxiway edge blue, taxiway centreline green, yellow caution zone.
  - PAPI: 4 units, 2 red + 2 white on slope.
- **SVT (`svt-conventions.md`):**
  - **AC 20-167A is cancelled** by AC 20-167B (09/08/2025). SVS guidance itself is in **AC 20-185A**.
  - Blue over brown, show water, an outlined high-contrast horizon, and symbology layered above terrain (AC 23-26 §7).
  - FPM recommended (20-185A §4.1.2.5.1). DEM ≥15 arc-sec for new systems (20-185A C.4).
  - NASA best practice: selectable 30/60/90° FOV; >90° looks fish-eye.
  - Obstacles: white/red barber pole. Runway outline with haloed markings.
- **Open data (`open-scenery-data.md`):** Overture buildings (ODbL), Google Open Buildings 2.5D for India heights, ESA WorldCover, Meta canopy height, and OSM aeroway tags mapped to kit ids.

## Preview sheets

- In the repo (half-size): `assets/kit/previews/{airport,airside,city,nature}_sheet.png`
- Full-size, with per-asset tiles, on the shared box: `/workspace/vc-studio/previews/kit/`
