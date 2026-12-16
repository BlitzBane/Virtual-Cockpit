# ASSETS2 summary

Each assets2 worker edits only its own section block below.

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
- Legacy kit entries approach_light, fuel_truck, stairs_truck and tug exceed 300 tris; they are kept and tagged
  budget_class "legacy" (validator warnings, not failures).
- assets/kit/previews/airside_sheet.png (legacy) was padded from 1024x768 to 1024x1024 so every preview is power-of-two.
- data/approach_lights/ sits outside assets/, so it is not packaged into the APK unless the app copies it.
<!-- END section 6 -->
