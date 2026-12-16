# ASSETS2 summary

Each assets2 worker edits only its own section block below.

<!-- BEGIN section 4 -->
## Section 4: sky

Status: done (pushed to grok/assets2). Original CC0 work except the star catalogue facts (see docs/licences/ASSETS2.md).

| Item | Location | Count |
|---|---|---|
| Cloud sprite atlases, 2048x2048, premultiplied alpha, soft edges, 4 px padding | assets/sky/clouds/{cumulus, towering_cumulus, cumulonimbus, stratocumulus, altostratus, cirrus, stratus, fog_bank}.png | 8 atlases, 38 sprites |
| Rects, suggested world size (m), base anchor per sprite | assets/sky/clouds/clouds.json | 1 |
| Sun and full moon, 512x512 RGBA premultiplied | assets/sky/sun.png, moon.png | 2 |
| Moon phases, 8 frames (new ... waning crescent) | assets/sky/moon_phases.png (4096x512) | 1 |
| Star field from the Bright Star Catalogue (BSC5P), J2000 equirectangular | assets/sky/stars_equirect.png (4096x2048 RGB) | 9,096 stars drawn |
| Star list, V < 5.5 (ra_deg, dec_deg, mag, bv_colour, hr, name) | assets/sky/stars.json | 2,847 stars |
| Haze presets (clear, hazy, smoggy, maritime): horizon/zenith colours and fog at 0/3,000/10,000/40,000 ft | assets/sky/haze_presets.json | 4 presets |
| Index and integration notes | assets/sky/sky.json | 1 |
| METAR to sky mapping, cited | docs/research/metar-to-sky.md | 1 |

- Section 4 size: 4.74 MB in 16 files (cap 12 MB). Scripts: tools/assets2/sky_*.py, qa_sky.py (see README.md).
- Star check against the catalogue itself: Sirius (HR 2491) RA 101.2871, Dec -16.7161, V -1.46, B-V 0.00;
  Betelgeuse (HR 2061) RA 88.7929, Dec +7.4069, V 0.50, B-V 1.85; Rigel, Vega, Arcturus and Polaris also circled on the QA star map.
- Integration notes for Claude Code:
  - The PNGs hold premultiplied alpha. On Android decode with BitmapFactory.Options.inPremultiplied = false (or
    upload the raw bytes) so the alpha is not applied twice, and blend with GL_ONE, GL_ONE_MINUS_SRC_ALPHA.
    Unverified on device.
  - stars_equirect mapping: u = RA/360 (RA increases with u), v = (90 - Dec)/180. Rotate by local sidereal time
    and latitude.
- Full-size QA on the studio box (not in the repo): /workspace/vc-studio/previews/assets2/sky_composite.png,
  sky_clouds_sheet.png, sky_star_map.png.

Unverified / deviations:

- Cloud atlases and moon_phases.png are stored as 8-bit palette PNGs with a full alpha table (pngquant), which
  decode to RGBA. This took the clouds from 8.5 MB to 3.4 MB. The validator accepts RGBA or palette with tRNS for
  these files.
- No altocumulus atlas (not in the spec list); metar-to-sky.md suggests half-size stratocumulus sprites for it.
- Sprite world sizes, layer thicknesses, density rules and haze colours are art-directed design choices, labelled
  [design] in metar-to-sky.md. Haze visibility per altitude is representative, not measured.
- The moon surface is procedural, not a map of the real Moon. Sun limb darkening uses an approximate linear
  coefficient (0.6).
- The HEASARC table is the BSC 5th edition preliminary (BSC5P). Proper motion is not applied (J2000 positions).
- ICAO Annex 3 was not consulted; the METAR rules come from FAA AC 00-45H, FMH-1, AC 00-6B and WMO-No. 8.
- The star catalogue licence: HEASARC marks the table public and states no licence, so "public domain" here is an
  assumption (see the licence entry).
<!-- END section 4 -->

<!-- BEGIN section 6 -->
## Section 6: airport extras

Status: done (pushed to grok/assets2). Original CC0 work; inputs and the font licence in docs/licences/ASSETS2.md.

| Item | Location | Count |
|---|---|---|
| Jet bridge parts (rotunda, outer/inner tunnel, cab, bogie, column sleeve) with pivots and attach points | assets/kit/airport2/jb2_*.glb | 6 assets |
| Approach-light fixture and 5-light bar | assets/kit/airport2/als_*.glb | 2 assets |
| Stop-bar board, stand number sign blank | assets/kit/airport2/stand_*.glb | 2 assets |
| Taxiway sign boxes, 1-4 panels (face rectangles in manifest `sign_faces`) | assets/kit/airport2/twy_sign_[1-4].glb | 4 assets |
| Apron clutter (baggage cart, LD3 ULD, dolly, chocks, cone, GPU, belt loader, catering truck), all <= 300 tris | assets/kit/airport2/ | 8 assets |
| Day/night atlases, 2048x2048, 4 px padding | assets/kit/atlas/airport2.png, airport2_night.png, airport2.json | 41 regions |
| Sign font atlas (day/night) + glyph metrics, 3 colour schemes x 47 glyphs | assets/kit/atlas/sign_font*.png, sign_font.json | 141 glyphs |
| Approach-light layouts, cited per light group | data/approach_lights/*.json | 10 systems + index |
| QA sheet (small copy) | assets/kit/previews/airport2_sheet.png | 1 |

- 22 assets / 44 .glb (LOD0 + LOD1); manifest now lists 54 assets with OSM tags, budget class, attach points and parts.
- Section 6 size: 3.36 MB in 62 files (glb, atlases, data, preview). Scripts in tools/assets2/ (see README.md).
- Full-size QA: /workspace/vc-studio/previews/assets2/ (airport2_sheet.png, jet_bridge_assembled*.png,
  approach_lights_plan.png, sign_font_text.png) on the studio box, not in the repo.
- Validator: see tools/assets2/validate-report.txt.

Unverified / deviations:

- Approach lights: no system is marked verified as a whole. Threshold bars are generated for a 150 ft runway
  (100 ft for ODALS); ALSF-2 threshold bar extent is "approximately 45 ft"; ALSF-1 comes from a cancelled UFC edition
  (pre-threshold bar at 75 of 75-80 ft); ODALS strobe timing; ICAO crossbar spacing, barrette counts and CAT II/III
  side-row gauge are choices inside the Annex 14 ranges. Details: docs/research/assets2-approach-lights.md.
- LD3 contour knee height (0.80 m) is an estimate; other LD3 dimensions are from Wikipedia "Unit load device".
- Jet bridge bogie + sleeve covers tunnel underside heights 3.5-5.2 m.
- Kept as legacy (Mia's decision): tug (304 tris), stairs_truck (518), fuel_truck (632) and approach_light (426) are
  over the 300-tri prop cap. They are tagged budget_class "legacy" and show as validator warnings, not failures.
- assets/kit/previews/airside_sheet.png (legacy) was padded from 1024x768 to 1024x1024 so every preview is power-of-two.
- Claude Code: bundle data/approach_lights/ into the app (e.g. copy it into the APK assets at build time). It stays at
  that path in the repo; it sits outside assets/, so it is not packaged unless the build copies it.
<!-- END section 6 -->

<!-- BEGIN section 8a -->
## Section 8a: airport ground data

Status: done. Commit message "assets2: section 8a airport ground data". Scripts: tools/assets2/data/ (README.md, run_all.sh).

| Item | Location | Count / size |
|---|---|---|
| Index (committed) | data/ground/index.json | 6,357 airports, 3.69 MB |
| Per-airport gzipped GeoJSON (release only) | release assets2-data: ground_<c>.zip (34 zips: 0-9, a-z except j, q) holding ground/<C>/<KEY>.geojson.gz | 6,338 files, 72.0 MB of zips (largest ground_k.zip 13.4 MB) |
| Same index on the release | ground_index.json | 3.69 MB |

- Scope: 6,357 OurAirports rows (4,116 medium, 1,169 large, 869 small, 105 heliports, 89 seaplane bases, 9 closed with scheduled_service=yes).
- Key: icao_code (5,524), else gps_code (485), else ident (348); no collisions.
- OSM: planet dump 2026-12-07 (osm-pds planet-261207), streamed once and clipped; 1,428,132 features written (716,612 distinct aeroway features, 734,162 distinct buildings; a feature near two airports is in both files).
- Aerodrome polygon match: 5,296 by icao tag, 327 containing the point, 14 within 1 km; 720 airports have no polygon and use the radius fallback (3/2/1.5 km), flagged "aerodrome_polygon": false in index.json (701 of them still got features).
- 19 airports have no OSM features at all (index "features": 0, "file": null): CA-1292, AQ-0016, MN-0005, NZSP, CN-0506, EJT, KR-1113, MX-0687, SNL3, SNM6, AK62, 05AA, HYL, KMY, SYB, CYGN, SNBK, MX-0685, KR-1125.
- Validator: tools/assets2/validate.py PASS before push (2,276 checks, 0 failed, 4 warnings, all in Section 6 legacy items); data/ground/index.json parses.

Open / unverified:

- Some OSM aerodrome polygons enclose towns or former airfields, so a few files carry many unrelated buildings (largest: DNGU 31,299 features, AR-0768 29,563, RJTJ 21,256, ID-0340 18,144). Kept as mapped in OSM; the app may cap buildings per airport.
- Ways that cross the clip box edge (20 km large / 10 km medium / 6 km other) are dropped by the single-pass extract; this can only affect very large aerodromes or long features far from the reference point.
- ICAO keys stay upper case in file names (spec path pattern ground/<first letter of ICAO>/<ICAO>.geojson.gz); keys from ident/gps_code can contain "-" (e.g. AR-0768).
- Navigation aids: some airports map each approach light as aeroway=navigationaid (KJFK has 4,072).
<!-- END section 8a -->

<!-- BEGIN section 9 -->
## Section 9: night city lights

Status: done, from the public 2016 NASA Black Marble grayscale maps (Aditya's decision, 16 Dec 2026 12:00 IST).
Script: tools/assets2/data/s9_night_lights_2016.py.

| Item | Location | Count / size |
|---|---|---|
| 10x10 degree blocks, 1024x1024 8-bit greyscale PNG | assets/night/lights_<S\|N><lat>_<W\|E><lon>.png (committed to git) | 494 blocks, 13.39 MB (largest block well under 1 MB) |
| Index | assets/night/index.json (committed) | 0.19 MB |
| Section total | assets/night/ | 13.58 MB, under the 40 MB cap, so nothing went to the release |

- Source: NASA Earth Observatory "Earth at Night" Black Marble 2016, **Grayscale** maps, full resolution 500 m
  (15 arc-seconds, 86400x43200 global) in eight 90x90 degree GeoTIFF tiles A1-D2, from
  https://science.nasa.gov/earth/earth-observatory/earth-at-night/maps/ (files on assets.science.nasa.gov, no login).
- **Not radiance.** The source is a tone-mapped 8-bit display image (saved from Photoshop); NASA does not publish the
  tone curve. The PNGs carry display brightness. Do not read or convert them as radiance.
- Conversion: read band 1 (2400x2400 source px per block), area-average resample to 1024x1024 (Pillow BOX), round to
  integer, save 8-bit grey PNG. No log scaling, no gamma change, no inverse tone curve.
- 154 of 648 blocks skipped as "no lights" (maximum output value < 2). One kept block has max < 8.
- Resolution: source ~0.46 km/px, output ~0.98 km/px at the equator (102.4 px per degree).
- Validator: tools/assets2/validate.py PASS (4,576 checks, 0 failed, 4 warnings, all pre-existing Section 6 legacy items);
  section 9 = 495 files, 13.58 MB; assets/ + media/ = 47.55 MB of 60 MB.
- Earlier skip (VNP46A4 and EOG need sign-in) is superseded by this build.

Open / unverified:

- The tone curve of the NASA display image is unpublished, so brightness is relative only.
- Bright city cores are saturated at 255 in the source (0.07% of source pixels), so the brightest cores cannot be told apart.
- Gas flares and fishing fleets show as lights (e.g. Persian Gulf, offshore West Africa), as in the source.
- File names keep the upper-case hemisphere letters of the spec pattern (lights_N20_E070.png).
<!-- END section 9 -->

<!-- BEGIN section 8b -->
## Section 8b: cleaned OurAirports runways

Status: done. Script tools/assets2/data/s8b_runways_clean.py (rules in its docstring and the data README).

| File | Rows | Size |
|---|---|---|
| data/ourairports_clean/runways.csv (same columns as OurAirports) | 49,919 | 3.83 MB |
| data/ourairports_clean/changes.csv (row = OurAirports runway id, field, old, new, reason) | 13,353 | 1.13 MB |
| data/ourairports_clean/unresolved.csv (left unchanged) | 555 | 0.03 MB |

- Input: OurAirports runways.csv fetched 2026-12-16 04:32 UTC (49,955 rows).
- Duplicates removed: 36 rows (same airport and same unordered runway idents; the most complete row kept).
- Missing threshold coordinates filled from OSM runway lines: 754 runways (8a scope airports only).
- Headings: 4,945 runways got a missing heading computed from their thresholds; 677 had a heading more than 10 deg off the
  threshold bearing and were corrected (only where the bearing agrees with the ident); 32 reciprocal headings reversed
  where no coordinates exist; 7 runways had le/he thresholds swapped and were swapped back.
- Unresolved (unchanged, listed): 546 headings that disagree with the ident and have no coordinates to decide, mostly
  small US strips with only he_heading filled; 9 runways whose threshold coordinates disagree with their ident.
- Magnetic check uses WMM via pygeomag 1.1.0 at 2026.96; ident tolerance 25 deg (true or magnetic).
- Validator: tools/assets2/validate.py PASS before push (CSV rows rectangular).

Open / unverified:

- Runways that were renumbered recently, or that sit in areas numbered to true north, can still land in unresolved.csv.
- runways.csv now holds 754 OSM-derived coordinate pairs, so the file as a whole is distributed under ODbL 1.0 (see licences).
<!-- END section 8b -->

<!-- BEGIN section 8c -->
## Section 8c: runway threshold elevations

Status: done. Script tools/assets2/data/s8c_thresholds_dem.py.

| File | Rows | Size |
|---|---|---|
| data/thresholds.csv (icao, runway, lat, lon, elev_m, elev_ft, dem, note) | 39,036 thresholds | 2.08 MB |

- One row per runway end with coordinates in data/ourairports_clean/runways.csv (8b). "icao" is the same key rule as 8a.
- DEM: Copernicus DEM GLO-30 for 38,967 points, GLO-90 for 68 (GLO-30 tile not public), none for 1 (NZKJ H1, no tile offshore).
- 5,581 1x1 degree COG tiles opened through HTTP range reads on the public AWS buckets; no whole tiles downloaded.
- Nearest-pixel sample; heights are EGM2008 (about MSL) of the surface model (DSM).
- Notes column: closed runways, displaced thresholds (sampled at the runway end coordinate), and 110 points where the DEM
  differs from the OurAirports elevation by more than 100 ft (flagged, not changed).
- Validator: tools/assets2/validate.py PASS before push (CSV rows rectangular).

Licence:

- Copernicus DEM is not CC BY/ODbL. It is the "Copernicus WorldDEM-30 / GLO-90 Full, Free & Open Licence" (free,
  worldwide, allows reproduction, distribution, adaptation; requires the attribution notice and a liability disclaimer).
  **Aditya accepted the Copernicus DEM licence on 16 Dec 2026, with the required credit.** Notices:
  docs/licences/ASSETS2.md, Section 8c.

Open:
- DSM, not bare earth: thresholds next to tall structures or vegetation may read high; spot checks (EGLL, KDEN) are within ~3 m.
<!-- END section 8c -->
<!-- BEGIN section 5 -->
## Section 5: terrain detail

Status: done. Original CC0 procedural work; no satellite imagery. Class codes and names cited from the ESA WorldCover PUM (see docs/licences/ASSETS2.md).

| Item | Location | Count |
|---|---|---|
| Seamless 1024x1024 neutral-grey albedo maps (RGB, R=G=B) | assets/terrain/{rock, sand, snow, cropland, grassland, shrubland, forest_canopy, wetland, urban, bare_ground}_albedo.png | 10 |
| Matching tangent-space normal maps, OpenGL Y+, 8-bit RGB | assets/terrain/<material>_normal.png | 10 |
| Water ripple normal maps (2 variants for animation), no albedo | assets/terrain/water_normal_a.png, water_normal_b.png | 2 |
| ESA WorldCover 2021 class code -> texture, tint, tile size (m) | assets/terrain/terrain_classes.json | 11 classes |

- Section 5 size: 19.77 MB in 23 files (cap 20 MB), plain RGB PNG, no quantisation.
- Generation: tools/assets2/terrain_detail.py. Every map is built from periodic functions (Fourier-domain spectral
  noise, periodic Worley noise, integer-frequency waves, periodic stamps), so it tiles exactly. Normals come from the
  periodic height with wrapped central differences.
- Class mapping: 10 forest_canopy, 20 shrubland, 30 grassland, 40 cropland, 50 urban, 60 bare_ground (sand_desert
  variant: sand), 70 snow, 80 water (normals only), 90 wetland, 95 forest_canopy with a mangrove tint, 100 grassland
  with a pale tint. rock is not a WorldCover class; it is offered as a steep-slope override.
- Integration notes for Claude Code:
  - Suggested tint: out = tint * albedo / albedo_mean (albedo_mean is stored per texture in terrain_classes.json).
  - Normals are OpenGL Y+: green > 128 on the upper side of a bump. Flip green if the renderer expects DirectX.
  - Water: base colour = tint of class 80; blend or scroll water_normal_a and water_normal_b for ripples.
- QA sheet (studio box, not in the repo): /workspace/vc-studio/previews/assets2/terrain_sheet.png
  (tools/assets2/qa_terrain.py).

Unverified / deviations:

- Tints, tile sizes in metres, the class-to-texture choices for 95 and 100, the sand variant of 60 and the rock
  slope override are art-directed design choices, not data.
- urban_normal.png is only 45 KB because roofs, yards and streets are flat; 86 % of its pixels are exactly
  (128, 128, 255). The building walls carry the relief. It is intended, not broken.
- Snow, wetland and grassland normals are deliberately low-relief (soft surfaces).
- The seam metric compares the wrap join with interior neighbour differences. Where the wrap falls on a real edge
  (urban_normal x 2.65, rock_albedo y 1.70, cropland_normal y 1.70) the ratio is above 1 without a visible seam;
  the 2x2 views were checked by eye.
- The water normals have no albedo, so their Y+ orientation is not checked against an albedo cue; they use the same
  encoder as the others, which the synthetic-dome test covers.
<!-- END section 5 -->

<!-- BEGIN section 3 -->
## Section 3: landmark kit

Status: done. All original CC0 work: procedural geometry and textures. These are generic types, not copies of real buildings, and carry no brands or logos.

| Item | Location | Count |
|---|---|---|
| Landmark models, LOD0 + LOD1 strict .glb (one primitive, f32 POSITION/NORMAL/TEXCOORD_0, u16 indices, no extensions, Y up, +Z front, ground-centre origin, external ../atlas/landmark.png) | assets/kit/landmark/<id>_lod0.glb, _lod1.glb | 18 assets + 2 moving parts = 40 files |
| Day and night atlases, 2048², 4 px edge-replicated padding, pixel rects | assets/kit/atlas/landmark.png, landmark_night.png, landmark.json | 52 regions |
| Manifest entries (all v2 fields + keywords, OSM tags, parts, attach_points_m, osm_mapping), atlas entry, assemblies container_crane and wind_turbine | assets/kit/manifest.json | 20 entries |
| OSM tag → asset → scale rule → minimum footprint table, with wiki citations | docs/research/osm-landmark-mapping.md | 22 rows |
| QA sheet, repo copy (1024×2048) | assets/kit/previews/landmark_sheet.png | 1 |

Assets, with LOD0/LOD1 triangle counts:

- stadium_small 456/38 and stadium_large 924/88
- bridge_cable_stay_span 358/62: tileable along +Z every 120 m, deck top at 30 m
- bridge_truss_span 380/80: tileable along +Z every 60 m, deck top at 12 m
- dam_wall_segment 92/10: tileable along +X every 40 m, crest at 45 m
- worship_dome 729/106, worship_spire 212/28, worship_tiered_roof 418/94
- monument_tower 452/68 (205 m)
- container_crane 298/74, plus the part container_crane_boom 138/28
- container_stack 80/20
- power_plant_hall 148/28, cooling_tower 734/84, chimney 224/38
- wind_turbine_tower_nacelle 130/24, plus the part wind_turbine_rotor 112/28
- water_tower 318/54, oil_tank 214/24, lighthouse 328/52

Every asset is within LOD0 ≤ 1500 (rotor prop ≤ 300) and LOD1 ≤ 25 %.

- **Size.** Section 3 is 3.38 MB in 44 files (cap 12 MB).
- **Tileable spans.** Both end planes have the same vertex profile, and the span length equals segment_length_m. build_landmark.py asserts this at build time, and validate.py checks it (new check_tileable). The QA sheet shows three copies end to end plus a close-up of a joint.
- **Moving parts.** Each part is a separate file with its pivot at its origin, and the assembly steps are in manifest.assemblies.
  - The boom hinge is at the boom's origin. Raise the boom about local −X from 0° to 80°.
  - The rotor spins about local +Z through attach point hub_centre.
- **Night.** The night atlas lights the stadium glazing, pitch and floodlights, the arched worship windows, temple lattices, the tower pod glazing, machinery-house and cladding window strips, the lighthouse lantern, warm lamps, and red aviation obstruction lights on every tall asset. Obstruction lights also have attach points (obstruction_light*).
- **Generators.** tools/assets2/atlas_landmark.py, build_landmark.py (also writes the manifest), render_previews_landmark.py and compose_previews_landmark.py. The full-size QA sheet is on the studio box at /workspace/vc-studio/previews/assets2/landmark_sheet.png.
- **Integration notes for Claude Code:**
  - Load the landmark atlas like airport2: add the night atlas on top of the lit day colour at night.
  - For tileable spans, use attach next_segment_origin for spacing.
  - For the crane and turbine, follow manifest.assemblies.
  - Scale and placement rules are in docs/research/osm-landmark-mapping.md.

Unverified / deviations:

- **wind_turbine_rotor origin.** The origin is on the spin axis in X and Z, but at the lowest blade-tip height in Y (hub_centre = [0, 30.433, 0] in its own frame). This is because the app's GlbTest requires every LOD0 to have min y ≈ 0. Place the rotor so that hub_centre lands on the tower's rotor_hub point.
- **Double-sided LOD1 cards.** Two LOD1 meshes, the rotor blades and the cable-stay cable fans, use two one-sided faces 4 cm apart so that they show from both sides without coplanar z-fighting.
- **Untagged container stack.** container_stack has no established OSM tag. The doc places it inside industrial=port + cargo=container areas, and how consistently those terminals are tagged is unverified.
- **STS crane tag.** That ship-to-shore cranes are tagged crane:type=gantry_crane is unverified.
- **Our own rules, not OSM data.** All size thresholds, default heights and asset-choice rules in the mapping doc are marked "(VC rule)". These are our design choices.
- **Dimensions.** Dimensions are plausible generic values, not taken from any specific structure or standard: stadium sizes, the 120 m / 60 m spans, the 45 m dam, the 205 m tower, the 90 m cooling tower, the 120 m rotor, and so on.
<!-- END section 3 -->

<!-- BEGIN section 7 -->
## Section 7: store and brand media

Status: done (pushed to grok/assets2). Original CC0 work; fonts and inputs in docs/licences/ASSETS2.md.

| Item | Location | Count |
|---|---|---|
| Adaptive icon layers, 432x432: opaque dark background (gradient, faint cyan grid, magenta glow); RGBA foreground (generic attitude motif: cyan bank ring, sky/ground ball, magenta command chevron, white own-ship) inside the central 264 px | media/icon/ic_launcher_background.png, ic_launcher_foreground.png | 2 |
| Play icon, 512x512, full-bleed (Play applies its own mask) | media/icon/play_icon_512.png | 1 |
| Play feature graphic, 1024x500 ("VIRTUAL COCKPIT", "Glass-cockpit flight display") | media/feature_graphic.png | 1 |
| Generic device frames, RGBA with a fully transparent screen, plus JSON (outer_px, screen_px, screen_rect_px) | media/frames/{phone (screen 1080x2400), foldable_inner (2256x2504), cover (1080x2520)}.png/.json | 3 + 3 |
| Promo video 1920x1080, H.264 High + AAC 160k, 24 fps, 30.00 s | release assets2-data: https://github.com/BlitzBane/Virtual-Cockpit/releases/download/assets2-data/vc_promo_1920x1080.mp4 (11391704 bytes, sha256 c961c370fa8449248d097a7ab91533c2ace421c1e1dd02d1e4977cd2b34ddeae) | 1 |
| Promo video 1080x1920, H.264 High + AAC 160k, 24 fps, 30.00 s | release assets2-data: https://github.com/BlitzBane/Virtual-Cockpit/releases/download/assets2-data/vc_promo_1080x1920.mp4 (8909354 bytes, sha256 495a017a3f1167ccd02837d4305c86d996219023bf4669449b4d76f7dc4957fc) | 1 |
| Video index | media/promo/promo_videos.json | 1 |

- Section 7 size in git: 0.34 MB in 11 files (cap 12 MB). assets/ + media/ total: 51.30 MB (cap 60 MB).
- The two promo MP4s (20.30 MB together) do not fit in git under the 60 MB assets/+media/ cap, so they are uploaded to the existing GitHub release assets2-data (approved by Aditya); media/promo/promo_videos.json indexes them (name, url, bytes, sha256). Verified with gh release view assets2-data: both present with matching sizes.
- Promo: 30 s, five shots cross-faded 0.5 s: sunset airport (dolly along the terminal and stands), taxi onto the
  runway, take-off roll and rotation, climb through cumulus, cruise over a lit city at night. Rendered in Blender
  4.2.3 Eevee from kit assets only (terminal, jet bridges, airside lights, PAPI, ILS array, vehicles, trees, hangars,
  tower, sky clouds/sun/moon/stars, terrain class 30/40 textures, city facade sets, landmarks, assets/night glow) plus
  flat scene geometry (runway/taxiway paint, ground, river, street-light strips). Square 1600 px frames are centre-cropped
  per orientation and scaled to 1920x1080 / 1080x1920. Title, scene captions and end card are drawn with Pillow.
- Music: original, synthesised in numpy by tools/assets2/media_music.py (detuned-saw pad, sine sub-bass, plucked
  arpeggio, filtered-noise swells, synthetic reverb). No samples, no voice-over.
- Scripts: tools/assets2/media_images.py, media_promo.py, media_music.py, media_encode.py (rebuild order in README.md).
  validate.py now checks media/: icon safe zone and transparent corners, opaque background, frame JSON vs PNG size,
  screen rect inside the image, screen fully transparent and frame opaque around it, all three spec screens present,
  video index fields.
- QA (studio box, not in the repo): /workspace/vc-studio/previews/assets2/media_icon_masks.png (circle, squircle,
  rounded square, safe zone), media_frames.png, promo_sheet_1920x1080.jpg, promo_sheet_1080x1920.jpg (1 frame/s).
  Videos also kept at /workspace/vc-studio/assets2-media/.

Unverified / deviations:

- The kit has no aircraft model, so taxi, take-off, climb and cruise are cockpit-eye POV shots; no aircraft is seen.
- The sunset sky gradient is art-directed (sky.json has no sunset haze preset). The render's mist pass also tinted the
  sky flat; media_encode.py lays a dusk graduated filter over the four sunset shots instead of re-rendering.
- Airport shots show a lot of empty apron and the terminal facades read pale at this distance; the night city is a
  regular grid of facade-set boxes. Acceptable for a promo draft, not hero quality.
- Device frames are generic and square-cornered at the screen (screen_corner_radius_px 0); not checked against a real
  device's corner radius or cut-outs. Icon not yet seen on a real launcher; masks were only previewed.
- Eevee Next 4.2 gave inf pixels for mip-mapped atlas lookups on zero-area swatch UVs; all image nodes use Cubic
  filtering in media_promo.py.
<!-- END section 7 -->
