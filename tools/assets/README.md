# Virtual Cockpit scenery kit: generator scripts

These scripts generate every file under `assets/kit/`: the procedural texture atlases, all `.glb` models (LOD0 and LOD1, plus tree impostors) and `manifest.json`. Nothing is downloaded. There are no third-party models, textures, logos, liveries or brand marks. All of it is original procedural content released under CC0 1.0 (see `assets/kit/LICENSE`).

## Requirements

- **Blender 4.2.3 LTS** (tested with build hash 0e22e4fcea03). The bundled Python with numpy is all the scripts need, so no pip installs are required.
- Plain `python3` (3.8+, standard library only) is enough for `validate.py` without the re-import pass.

## Rebuild everything (one command)

```bash
blender -b --factory-startup --python tools/assets/build_all.py
```

This takes about 20 s on a 4-core box. It deletes the old `.glb` files and the manifest, rebuilds the atlases and every model, then runs the validator, including a Blender re-import of every GLB. The command exits non-zero if any asset is over budget or fails validation. To also render the QA contact sheets (Cycles CPU, about 1 minute), add `-- --previews`.

### Single category / checks

```bash
blender -b --factory-startup --python tools/assets/build_airport.py      # also: build_airside / build_city / build_nature
python3 tools/assets/validate.py                                         # structural checks, no Blender needed
blender -b --factory-startup --python tools/assets/validate.py           # + re-import every GLB in Blender
blender -b --factory-startup --python tools/assets/render_previews.py -- airport nature
```

Run the validator before every commit. It must print `VALIDATION OK`.

## What validate.py enforces

- LOD0 has at most 1500 triangles, trees at most 300, and LOD1 at most 25 % of that asset's LOD0.
- Triangle-only primitives that have normals and UVs.
- Materials are PBR-lite: base-colour texture only, metallic 0, and constant roughness 0.85. Emissive is allowed only on `*_emissive` materials, and those are used only for light fixtures.
- `*_cutout` uses alphaMode MASK with cutoff 0.5 and is double-sided.
- Every image is an external URI `../atlas/<category>.png` (2048 × 2048) that exists. No embedded images.
- The manifest triangle counts and footprints match the files.
- Nothing sits below y = 0, and the footprint centre lies on the origin for anchor `ground_center`.
- The atlas JSON UV rects are within [0, 1].

## Conventions

| Item | Rule |
|---|---|
| Format | glTF 2.0 binary (`.glb`), Y-up, metres |
| Facing | Directional assets face **+Z** (glTF). This is Blender −Y. |
| Origin | Ground centre of the footprint. Exceptions use the named anchors in `manifest.json → anchor_definitions`: `rear_floor_center` (jet-bridge tunnels, extend along −Z), `roof_base_center` (city roofs, which sit on a facade box), and `mast_base` (windsock) |
| Textures | One atlas per category: `assets/kit/atlas/<cat>.png` plus `<cat>.json`. Rects are normalised `[u0, v0, u1, v1]` with a top-left origin, which is the glTF convention |
| Facades | City buildings are not meshes. The renderer extrudes a footprint and samples the facade regions with `fract(wall_m / tile_m)`. Tile sizes are in `atlas/city.json` and in the `facade_set` manifest entries |
| Materials | `kit_<cat>` (opaque), `kit_<cat>_emissive` (lamps), `kit_<cat>_cutout` (palm fronds) |
| Normals | Smooth with sharp edges at 50°, and duplicate vertices welded |

## Files

| Script | Role |
|---|---|
| `common.py` | Atlas packer, procedural noise, mesh builder primitives (box, loft, lathe, tube, sweep, prism, blob …), material setup, export, budget gate, manifest writer |
| `atlas.py` | Procedural textures for all four atlases, plus tree impostor sprites rendered in Cycles |
| `build_<category>.py` | Asset definitions (LOD0 and LOD1) |
| `glbutil.py` | Pure-Python GLB reader/writer: externalises the atlas, normalises materials, and computes stats |
| `validate.py` | Checks listed above. Exits 1 on any failure |
| `render_previews.py` | Contact sheets showing LOD0 and LOD1 side by side. Back faces render magenta so that open or inverted geometry stands out |
| `build_all.py` | The one-command rebuild |

Preview sheets: `assets/kit/previews/<category>_sheet.png`.
