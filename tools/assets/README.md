# Virtual Cockpit scenery kit: generator scripts

These scripts generate every file under `assets/kit/`: the procedural texture atlases, all `.glb` models (LOD0 and LOD1, plus tree impostors) and `manifest.json`. Nothing is downloaded. There are no third-party models, textures, logos, liveries or brand marks. All of it is original procedural content released under CC0 1.0 (see `assets/kit/LICENSE`).

## Requirements

- **Blender 4.2.3 LTS** (tested with build hash 0e22e4fcea03). The bundled Python with numpy is all the scripts need, so no pip installs are required.
- Plain `python3` (3.8+, standard library only) is enough for `validate.py` without the re-import pass.

## Rebuild everything (one command)

```bash
blender -b --factory-startup --python tools/assets/build_all.py
```

This takes about 20 s on a 4-core box. It deletes the old `.glb` files and the manifest, rebuilds the atlases (day and night) and every model, re-measures the manifest, and then runs the validator, including a Blender re-import of every GLB. The command exits non-zero if any asset is over budget or fails validation. To also render the QA contact sheets (Cycles CPU, about 1 minute), add `-- --previews`. The sheets are rendered before validation, so the 8 MB kit-size check includes them.

### Single category / checks

```bash
blender -b --factory-startup --python tools/assets/build_airport.py      # also: build_airside / build_city / build_nature
python3 tools/assets/validate_gltf.py                                    # strict glTF profile on every .glb (raw struct parse)
python3 tools/assets/validate.py                                         # all kit checks (incl. validate_gltf), no Blender needed
python3 tools/assets/kitmanifest.py                                      # re-measure tris/bytes/bounds into manifest.json
blender -b --factory-startup --python tools/assets/validate.py           # + re-import every GLB in Blender
blender -b --factory-startup --python tools/assets/render_previews.py -- airport nature
```

Run both validators before every commit. `validate.py` must print `VALIDATION OK` and `validate_gltf.py` must report `0 failed`.

## glTF profile (validate_gltf.py)

Each `.glb` must satisfy all of the following:

- Exactly **one node with an identity transform**, carrying **one mesh** that has **one primitive** in mode TRIANGLES.
- Attributes are exactly `POSITION`, `NORMAL` and `TEXCOORD_0`, all float32. Indices are `UNSIGNED_SHORT` (5123).
- No extensions of any kind (no Draco, meshopt, `KHR_*`), and no animations, skins, morph targets, vertex colours, tangents or `TEXCOORD_1`.
- **One material**, `kit_<category>`, which is PBR-lite: base-colour texture, metallic 0, roughness 0.85. Palm and impostor meshes add alphaMode MASK (cutoff 0.5) and are double-sided.
- The image is the **external** atlas `../atlas/<category>.png`. It must resolve on disk, and there is no embedded image data.

Blender exports multi-object, multi-material GLBs with an embedded image. `glbutil.flatten_single()` rewrites each export from scratch: it bakes every node transform into the vertices, merges everything into one primitive and one material, and points the image at the external atlas.

## What validate.py enforces

- It runs every `validate_gltf` check on every file.
- **LOD0 has min y = 0 and its footprint centre on the origin** (±5 mm). LOD1 and impostor files use the same frame, so the LOD switch doesn't pop.
- Budgets: LOD0 has at most 1500 triangles (trees at most 300), and LOD1 has at most 25 % of LOD0.
- The manifest `lod*.tris`, `lod*.bytes`, `footprint_m` and `height_m` equal the values measured from the files.
- Atlases are 2048², and night atlases exist for airport, city and airside. Emissive regions are listed in the atlas JSON, and `emissive_regions` is listed per asset.
- No stray files, and the whole `assets/kit/` tree is **under 8,000,000 bytes**.

## Conventions

| Item | Rule |
|---|---|
| Format | glTF 2.0 binary (`.glb`), Y-up, metres, profile above |
| Front | **+Z**: a terminal's airside facade, a vehicle's nose, a tower cab's main view, a hangar door, the ILS boom face, the PAPI light face, and a jet-bridge's aircraft end. This is Blender −Y; jet-bridge parts are turned 180° in post-processing |
| Origin | LOD0 footprint (x/z bbox) centre on the ground, with min y = 0. Each design attachment point is recorded under `attach_points_m`, and where the modelling origin moved it is recorded as `design_origin_m` (tunnel rear floor centre, windsock mast base, roof wall-top plane, terminal wall line) |
| Textures | One atlas per category, `assets/kit/atlas/<cat>.png` plus `<cat>.json`. Rects are normalised `[u0, v0, u1, v1]` with a top-left origin, which is the glTF convention |
| Night | `<cat>_night.png` uses the same UVs. It is black except for lit windows (from glazing, randomly lit per bay) and light lenses. Add it on top of the lit day colour at night. The atlas JSON has `night_image`, `emissive_regions` and `lit_window_regions` |
| Emissive | The material carries no emissive. Lamp lenses are atlas regions marked `"night": "emissive"`, and the manifest's `emissive_regions` lists those each asset actually samples (measured from its UVs) |
| Facades | City buildings are not meshes. The renderer extrudes a footprint and samples the facade regions with `fract(wall_m / tile_m)`. Tile sizes are in `atlas/city.json` and in `manifest.json → facade_sets` |
| Normals | Smooth with sharp edges at 50°, and duplicate vertices welded |

## Files

| Script | Role |
|---|---|
| `common.py` | Atlas packer, procedural noise, mesh builder primitives (box, loft, lathe, tube, sweep, prism, blob …), material setup, export, budget gate, manifest writer |
| `atlas.py` | Procedural textures for all four atlases, plus tree impostor sprites rendered in Cycles |
| `build_<category>.py` | Asset definitions (LOD0 and LOD1) |
| `glbutil.py` | Pure-Python GLB reader/writer: flattens to the single-mesh profile, applies the re-centring offset and 180° turns, and computes stats |
| `kitmanifest.py` | Re-measures every file into `manifest.json`. Idempotent |
| `validate_gltf.py` | Strict glTF profile check (raw struct parse) |
| `validate.py` | Kit checks listed above. Exits 1 on any failure |
| `render_previews.py` | Contact sheets showing LOD0 and LOD1 side by side. Back faces render magenta so that open or inverted geometry stands out |
| `build_all.py` | The one-command rebuild |

Preview sheets: `assets/kit/previews/<category>_sheet.png`.
