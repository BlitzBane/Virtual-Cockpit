# Synthetic vision scenery plan

Goal: sharper 3D scenery than 10 m Sentinel-2 allows, offline, worldwide, free. Approach: synthetic
vision (draw the world from vector data) instead of photo imagery. Approved by Aditya 15 Dec 2026.

## Why not better photo imagery
Google, Esri and Mapbox imagery may not be cached or used offline under their terms, and Google
Photorealistic 3D Tiles is a paid API. Open worldwide imagery stops at Sentinel-2 (10 m). Sharper open
imagery exists only nationally (e.g. US NAIP 1 m); India has none. So detail must come from vector data.

## Data (all open, worldwide)
| Layer | Source | Licence | Delivery |
|---|---|---|---|
| Runways, taxiways, aprons, terminals, hangars | OpenStreetMap (Overpass, already saved as files/ground/ICAO.json) | ODbL | per airport, on device (exists) |
| Buildings with heights | Overture Maps `buildings` (OSM + Microsoft + Google Open Buildings merged) | ODbL / CDLA-P 2.0 | offline pack per 1x1 deg cell, built by a GitHub Actions workflow (DuckDB over the Overture S3 GeoParquet), published as release assets like the sat/terrain packs |
| Roads, water, land use | Overture `transportation` + `base` themes | ODbL | same pack |
| Land cover / forest mask | ESA WorldCover 10 m | CC BY 4.0 | same pack, as a small raster per cell |
| Terrain | Copernicus GLO-90 (existing) | Copernicus licence | existing |
| Base colour | Sentinel-2 (existing) | CC BY 4.0 | existing, blended under vectors |
| 3D props (terminal modules, trees, lights, vehicles) | Grok asset kit (CC0, glTF), branch grok/assets | CC0 | bundled in APK (< 8 MB) |

Grok research notes (docs/research/*.md on grok/assets) will confirm licences, attribution text and the
exact Overture queries before the pack workflow is written.

## Phases
1. **3D airports from existing OSM data** (no new downloads). Runways with ICAO markings (designators,
   threshold keys, aiming point, TDZ, centre line, edges), taxiways with centre lines, aprons, extruded
   terminals/hangars/buildings mapped inside the airport, runway/taxiway lights at night. Drawn in the spot
   view in a near pass over a terrain depth pre-pass. Status: built on this branch (CI 228).
   **1b (kit, merged from grok/assets a4a99f7):** own GLB parser (navmath/Glb.kt, all 68 kit files parse in
   tests), facades from the kit atlases on terminals / hangars / other buildings with night atlases for lit
   windows, kit control towers (OSM tower outlines), windsocks (OSM nodes; stream along the main runway
   until live wind is wired) and PAPI (4 units left of each landing direction abeam the aiming point,
   red/white from the camera's elevation angle). Kit ships from assets/kit (previews excluded).
   Not yet: jet bridges (need gate orientation), approach lights (OSM rarely says which ends have ALS),
   trees (need land cover, phase 2).
2. **Scenery pack workflow** (`.github/workflows/scenery.yml`, `tools/scenery/build_cell.py`): per 1x1 deg
   cell, Overture buildings (footprint + height/levels), major roads, water polygons, WorldCover forest
   mask, quantised to int16 local coordinates, gzip. Budget about 1-4 MB per urban cell. Fetched by the
   Flight Pack along the route and around both airports, like sat/terrain cells.
3. **City renderer**: extruded buildings (LOD by distance, roofs, facade texture from the kit atlas, lit
   windows at night), roads as draped ribbons, water flat and reflective, forest as instanced trees from
   the kit (LOD1 crossed quads past 2 km), all fogged like the terrain.
4. **glTF kit loader** (`GlbLoader.kt`, own parser, no library): GLB header + JSON chunk + BIN chunk,
   accessors for POSITION/NORMAL/TEXCOORD_0/uint16 indices, PNG atlas via BitmapFactory. Instanced draws
   (`glDrawElementsInstanced`) for trees, lights and terminal modules placed along OSM terminal outlines.
5. **SVT on the PFD/HUD**: the same scene from the cockpit eye point with SVT colouring (terrain tinted
   by height relative to the aircraft, runways highlighted, zero-pitch line, flight path marker from GPS
   track/FPA). Behind a capability check (GLES 3 + terrain present), falls back to today's blue/brown.

## Rules
- Capability detection: each layer hides when its data is absent; nothing route-specific.
- Battery: scene meshes are built once per terrain window on a worker; draw only within 30 km; LOD by
  distance; frame rate already capped by the spot view.
- Attribution line lists OSM / Overture / ESA as used.
