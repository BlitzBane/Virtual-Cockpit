# tools/assets2

Build, QA and validation scripts for the assets2 job (branch grok/assets2). Everything here is original CC0 work
except the inputs listed in docs/licences/ASSETS2.md.

## Toolchain

- Python 3.12 with `pip install -r tools/assets2/requirements.txt` (Pillow, numpy, fontTools, pinned).
- Blender 4.2.3 LTS (free) for preview renders only: `blender -b --factory-startup --python <script> -- <args>`.
  Geometry is generated in pure Python (mesh2.py) so the .glb output is deterministic and has no Blender dependency.
- Font for the sign atlas: Barlow SemiBold 1.408 (SIL OFL 1.1). atlas_airport2.py expects it at
  /usr/share/fonts/truetype/sand-box/google/Barlow/Barlow-SemiBold.ttf (edit FONT_PATH if elsewhere; download from
  https://github.com/jpt/barlow).

## Section 6 (airport extras) rebuild order

```
python3 tools/assets2/approach_lights.py          # data/approach_lights/*.json
python3 tools/assets2/atlas_airport2.py           # assets/kit/atlas/airport2*.png/json, sign_font*.png/json
python3 tools/assets2/update_manifest.py          # runs build_airport2.py (assets/kit/airport2/*.glb) and rewrites manifest.json
blender -b --factory-startup --python tools/assets2/render_previews_airport2.py -- /tmp/a2tiles
python3 tools/assets2/compose_previews_airport2.py /tmp/a2tiles /workspace/vc-studio/previews/assets2 --repo-copy
python3 tools/assets2/qa_section6_2d.py /workspace/vc-studio/previews/assets2   # approach-light plans + sign text QA
python3 tools/assets2/validate.py --report        # writes tools/assets2/validate-report.txt; exit code 1 on any failure
```

In the QA renders back faces are drawn magenta (camera rays only), so any magenta on the sheet is a winding bug.

## Files

| File | Purpose |
|---|---|
| mesh2.py | Mesh builder (boxes, cylinders, convex extrusions, transforms) and the strict glTF 2.0 .glb writer |
| build_airport2.py | Section 6 assets: jet bridge parts, approach-light fixture and bar, stand signs, taxiway sign boxes, apron props |
| update_manifest.py | Manifest schema additions (OSM tags, budget class, attach points, parts, atlases, data, assemblies) |
| approach_lights.py | Approach-light layouts from FAA / ICAO text, cited per light group, unverified items flagged |
| atlas_airport2.py | Procedural 2048x2048 day/night atlases with 4 px edge-replicated padding, and the sign font atlas |
| render_previews_airport2.py | Blender Cycles QA tiles (LOD0, LOD1, night, assembled jet bridge) |
| compose_previews_airport2.py | QA contact sheet |
| qa_section6_2d.py | 2D QA plots: approach-light plan view, sign text set from the font atlas |
| validate.py | Whole-tree validator (glTF profile, manifest, atlases, JSON, sizes, licences); robust to missing directories |

## Manifest conventions (assets2 additions)

- `osm_tags`: real OSM tags (checked on taginfo) that should place the asset; `{}` when no tag fits (signs, clutter).
- `budget_class`: `prop` assets are capped at 300 LOD0 triangles; LOD1 <= 25 % of LOD0.
- Parts (`is_part: true`) have their pivot at their origin but keep min y = 0 so the app's GlbTest passes;
  `attach_points_m` are in the part's own frame and `assemblies.jet_bridge_2` lists the assembly steps.
