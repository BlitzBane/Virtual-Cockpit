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

## Section 4 (sky) rebuild order

Needs pngquant (free, GPL; `apt install pngquant`, 2.18.0 used) to quantise the cloud atlases and moon phases.

```
python3 tools/assets2/sky_clouds.py               # assets/sky/clouds/*.png + clouds.json (about 1 minute)
python3 tools/assets2/sky_bodies.py               # sun.png, moon.png, moon_phases.png
python3 tools/assets2/sky_stars.py <heasarc_bsc5p.tdat.gz>   # stars_equirect.png, stars.json
python3 tools/assets2/sky_haze.py                 # haze_presets.json, sky.json
python3 tools/assets2/qa_sky.py /workspace/vc-studio/previews/assets2   # sky_composite, sky_clouds_sheet, sky_star_map
python3 tools/assets2/validate.py --report
```

Download the catalogue first:
`curl -O https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_bsc5p.tdat.gz`
(sha256 122628cde2d8bedf7e16ddf5f888167ac58c04b5592d6155408ce297f3073931 when fetched on 2026-12-16).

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
| sky_clouds.py | Section 4 cloud atlases: puff/metaball thickness fields, noise, baked lighting, premultiplied output |
| sky_bodies.py | Sun, procedural moon and the 8-phase strip |
| sky_stars.py | Star field and star list from the Bright Star Catalogue (BSC5P) |
| sky_haze.py | Haze presets (with the rationale) and the sky.json index |
| sky_png.py | pngquant wrapper that keeps palette entries premultiplied (rgb <= alpha) |
| qa_sky.py | Section 4 QA sheets |
| atlas_landmark.py | Section 3 procedural day/night landmark atlas (periodic noise so facades, decks and the dam face tile) |
| build_landmark.py | Section 3 landmark models and parts, tile end-profile assert, manifest entries, atlas entry and assemblies |
| render_previews_landmark.py | Blender QA tiles for section 3 (LOD0/LOD1, 3-segment tiling + joint close-ups, assemblies, night) |
| compose_previews_landmark.py | Section 3 QA contact sheet |
| validate.py | Whole-tree validator (glTF profile, manifest, atlases, JSON, sizes, licences); robust to missing directories |

## Manifest conventions (assets2 additions)

- `osm_tags`: real OSM tags (checked on taginfo) that should place the asset; `{}` when no tag fits (signs, clutter).
- `budget_class`: `prop` assets are capped at 300 LOD0 triangles; LOD1 <= 25 % of LOD0.
- Parts (`is_part: true`) have their pivot at their origin but keep min y = 0 so the app's GlbTest passes;
  `attach_points_m` are in the part's own frame and `assemblies.jet_bridge_2` lists the assembly steps.


## Section 5 (terrain detail) rebuild order

```
python3 tools/assets2/terrain_detail.py           # assets/terrain/*_albedo.png, *_normal.png, water_normal_[ab].png
python3 tools/assets2/qa_terrain.py <src_dir> <out.png>   # QA sheet; defaults assets/terrain and /workspace/vc-studio/previews/assets2/terrain_sheet.png
python3 tools/assets2/validate.py --report
```

terrain_classes.json is maintained by hand (class codes and names from the ESA WorldCover PUM V2.0, Table 3).

## Section 3 (landmark kit) rebuild order

```
python3 tools/assets2/atlas_landmark.py           # assets/kit/atlas/landmark.png, landmark_night.png, landmark.json
python3 tools/assets2/build_landmark.py           # assets/kit/landmark/*.glb + landmark entries/atlas/assemblies in manifest.json
blender -b --factory-startup --python tools/assets2/render_previews_landmark.py -- /tmp/lmtiles
python3 tools/assets2/compose_previews_landmark.py /tmp/lmtiles /workspace/vc-studio/previews/assets2 --repo-copy
python3 tools/assets2/validate.py --report
```

build_landmark.py replaces only category "landmark" entries; update_manifest.py (section 6) keeps them and owns the
shared assets2_schema text (the tileable / rotation / osm_mapping keys are documented there). Tileable assets carry
tileable_axis + segment_length_m and must have identical end-plane vertex profiles (asserted here, checked by validate.py).

## Section 7 (store and brand media) rebuild order

```
python3 tools/assets2/media_images.py            # media/icon/*, media/feature_graphic.png, media/frames/*.png+json, mask/frame previews
# promo video: square 1600 px Eevee frames per shot, then crop/cross-fade/overlay/encode
for s in s1_airport s2_taxi s3_takeoff s4_clouds s5_city; do
  blender -b --factory-startup --python tools/assets2/media_promo.py -- $s FRAMES_DIR 1600 1 9999 12
done
python3 tools/assets2/media_music.py MUSIC.wav    # original numpy-synth soundtrack, 30 s
python3 tools/assets2/media_encode.py FRAMES_DIR MUSIC.wav OUT_DIR   # vc_promo_1920x1080.mp4, vc_promo_1080x1920.mp4
python3 tools/assets2/validate.py --report
```

media_promo.py uses only kit assets (assets/kit, assets/sky, assets/terrain, assets/night) plus flat scene geometry
(runway/taxiway paint, ground planes, street-light strips). The kit has no aircraft model, so the flying shots are
cockpit-eye POV cameras. Frames take about 12-15 s each at 1600 px / 12 samples on the 8-CPU box (about 2.5 h for 768).
Eevee Next 4.2 returned inf pixels when mip-mapped atlas lookups hit zero-area swatch UVs; media_promo.py sets every
image node to Cubic filtering to avoid it.
