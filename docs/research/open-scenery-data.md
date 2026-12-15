# Open scenery data for Virtual Cockpit: buildings, roads, land cover, canopy and airport 3D hints

Prepared by Skunkworks (asset studio) · 15 Dec 2026 (IST) · branch \`grok/assets\`
Companion to the procedural scenery kit in \`assets/kit/\`. See \`tools/assets/README.md\`.

**How to read this.** Licence and format facts were checked on 15 Dec 2026 against the primary pages linked in each row, and those pages are listed under Sources. Anything I could not confirm on a primary page is marked **(unverified)**. Sizes are as published, change with every release, and should be re-checked before you budget a download. Nothing here is legal advice. Before the Play Store release, a human should read each licence's legal code.

---

## 1. Summary: what to use for an "any airport, on the fly" pipeline

| Need | Primary source | Fallback | Licence in shipped data |
|---|---|---|---|
| Building footprints | **Overture buildings** (conflated: OSM + Microsoft + Google + Esri …) | OSM directly (Overpass, already used in \`Ground.kt\`) | ODbL |
| Building height | Overture \`height\` / \`num_floors\` | Google Open Buildings 2.5D (raster, 2016–2023) → Microsoft height → class default | ODbL / CC BY 4.0 |
| Roads | Overture transportation \`segment\` | OSM \`highway=*\` | ODbL |
| Land cover (what to scatter where) | **ESA WorldCover 10 m** (2020/2021) | Dynamic World (NRT, Earth Engine only) | CC BY 4.0 |
| Tree height / density | **Meta + WRI 1 m canopy height** (COG on S3) | ETH 10 m canopy height 2020, Hansen tree cover 2000 (30 m) | CC BY 4.0 |
| Airport structures | **OSM \`aeroway=*\`** (+ \`building=*\`, \`height\`) | Overture base \`infrastructure\` (from OSM) | ODbL |
| Runways / thresholds | AAI eAIP AD 2.12 (India), OurAirports (global) | OSM \`aeroway=runway\` | AIP terms / Public domain |

Recommended pipeline:

1. Pre-bake a small **scenery pack per airport** (for example a 10–15 km radius) off-device. Do this once per AIRAC cycle or Overture release.
2. Ship it as a compact binary alongside the existing GLO-90 terrain packs.
3. Have the renderer place kit assets from the pack:
   - extrude buildings with the city facade sets
   - instance kit models for aeroway features
   - scatter trees from land-cover and canopy data

This keeps on-device work to decoding and instancing, and means the app never needs a 1.6 GB OSM extract.

---

## 2. Building footprints and heights

| Source | Licence (verified) | Format and access | Size | India angle |
|---|---|---|---|---|
| **Overture Maps — buildings theme** (\`building\`, \`building_part\`) | **ODbL**, because the theme includes OSM data. Contributing sources listed by Overture: OSM, Esri Community Maps (CC BY 4.0), Microsoft Global ML Building Footprints, Google Open Buildings (CC BY 4.0), USGS 3DEP, and others | GeoParquet on S3 \`s3://overturemaps-us-west-2/release/<rel>/theme=buildings/type=building/*\` and on Azure. Monthly releases (latest seen: \`2026-11-18.0\`). **PMTiles** per theme at \`overturemaps-extras-us-west-2…/tiles/<rel>/buildings.pmtiles\`. \`pmtiles extract --bbox\` cuts a local archive. DuckDB can read the parquet in place by bbox | Global parquet runs to hundreds of GB **(unverified)**. A per-airport bbox extract is small | Overture conflates OSM with the ML datasets below, so Indian cities that are poorly mapped in OSM still get footprints. The schema has \`height\` and \`num_floors\`; features with height ≥ 900 m are excluded |
| **OpenStreetMap** \`building=*\` | **ODbL 1.0**. Credit "© OpenStreetMap contributors" and make clear the data is ODbL | Overpass API (live; VC already uses it in \`Ground.kt\`). Geofabrik \`.osm.pbf\` extracts | **India extract: 1.6 GB \`.osm.pbf\`** (Geofabrik, 15 Dec 2026) | Height tags follow the Simple 3D Buildings scheme: \`height\`, \`min_height\`, \`building:levels\`, \`roof:shape\`, \`building:part\`. Coverage in India is uneven; metros are better than tier-2/3 airports |
| **Microsoft Global ML Building Footprints** | The GitHub README (current, updated 2026-11-12) says **CDLA Permissive 2.0**. Overture's attribution page still lists it as "Licensed by Microsoft under the Open Database License". Treat it as CDLA-P-2.0 when downloaded directly, and as ODbL when taken via Overture | Line-delimited GeoJSON in \`.csv.gz\` files, partitioned by country plus Bing quadkey level 9. The index is \`dataset-links.csv\` | 1.4B buildings globally. Footprints carry a \`height\` in metres (−1 when unknown) and a confidence score | The 2024-03-26 release added **110M footprint edits for India** and 3.5M height estimates across India and Nepal. Height coverage in India is sparse, so don't count on it |
| **Google Open Buildings v3** (polygons) | **Dual licence: CC BY 4.0 or ODbL 1.0, user's choice**. Choose **CC BY 4.0** so the data doesn't carry share-alike | CSV per S2 level-4 cell (gzip) at \`gs://open-buildings-data/v3/…\`. Also available as an Earth Engine FeatureCollection | 1.8B buildings. **Polygons 178 GB, points 48 GB** in total. Single files up to 7.8 GB | Covers Africa, Latin America, the Caribbean, **South Asia** and Southeast Asia, so India is in scope. Every polygon has a confidence score, and recommended thresholds for 80 % and 90 % precision are published per tile |
| **Google Open Buildings 2.5D Temporal (v1)** | **CC BY 4.0 or ODbL v1.0, user's choice**. Built from Copernicus Sentinel-2 | Earth Engine ImageCollection \`GOOGLE/Research/open-buildings-temporal/v1\` with bands \`building_presence\`, \`building_fractional_count\`, \`building_height\` (0–100 m). Annual, 2016–2023. 4 m effective resolution, stored at 0.5 m, tiled by S2 cell | Raster; export only the bbox you need | This is the **best open height signal for India**. Sample its median \`building_height\` inside each footprint during the bake. Treat it as approximate: it's a 4 m model and heights are capped at 100 m |

**Height cascade for the bake:**

1. Overture or OSM \`height\`
2. \`building:levels\` × 3.0 m (+ roof)
3. Open Buildings 2.5D median within the footprint
4. Microsoft height, if it isn't −1
5. A default by class:
   - residential 7 m
   - commercial 12 m
   - industrial 9 m
   - in the airport boundary, \`aeroway=terminal\` 15 m, hangar 12 m

Record the source per building so QA can see which rule fired.

---

## 3. Roads

| Source | Licence | Format | Notes |
|---|---|---|---|
| **Overture transportation** (\`segment\`, \`connector\`) | **ODbL**. Sources: OSM and TomTom | GeoParquet, \`theme=transportation\`, and \`transportation.pmtiles\` | The schema is normalised: road class, subtype, and flags for bridge and tunnel. It is easier to bake than raw OSM tags |
| **OSM \`highway=*\`** | ODbL | Overpass or \`.osm.pbf\` | Use it when Overture lags a recent OSM edit, which happens around new Indian terminals. You can bake directly from the Geofabrik India pbf with osmium (bbox clip) |

For SpotView, roads only need to be low-contrast ribbons draped on the terrain. Use 2–3 width classes and bake them into the land-cover texture at about z15 instead of rendering them as geometry. That keeps the triangle budget for buildings.

---

## 4. Land cover

| Source | Licence | Format and access | Size | Notes |
|---|---|---|---|---|
| **ESA WorldCover 10 m (2020 v100, 2021 v200)** | **CC BY 4.0**, free of charge. ESA asks for its attribution line when the data is used as a map layer | **3×3° tiles as Cloud-Optimised GeoTIFF**, EPSG:4326, **2,651 tiles**. The Map layer has 11 classes. Download from the viewer, Terrascope or a public AWS S3 bucket | **≈117 GB** for the global Map layer | Already chosen for the S2 imagery in research 03. Classes map directly to scatter rules: tree cover → broadleaf/palm, shrubland → shrub, built-up → facades. India needs about 45 tiles **(unverified count)** |
| **Dynamic World V1** (Google, WRI, National Geographic Society) | **CC BY 4.0**. Required attribution: "This dataset is produced for the Dynamic World Project by Google in partnership with National Geographic Society and the World Resources Institute." | Earth Engine ImageCollection \`GOOGLE/DYNAMICWORLD/V1\`. Near-real-time, 10 m, 9 classes plus per-class probabilities | You export it per bbox; there's no bulk download **(unverified)** | Useful when WorldCover is out of date, for example around new airports like Navi Mumbai or Noida/Jewar. It needs an Earth Engine account for the bake, so it belongs in the off-device pipeline only |

---

## 5. Tree canopy (where and how tall the trees are)

| Source | Licence | Format | Resolution | Notes |
|---|---|---|---|---|
| **Meta + WRI High Resolution Canopy Height Maps** | **CC BY 4.0**. Required credit: "Meta and World Resources Institute (WRI) - 2024. High Resolution Canopy Height Maps (CHM). Source imagery for CHM © 2016 Maxar." | GeoTIFF (COG) plus observation-date GeoJSON at \`s3://dataforgood-fb-data/forests/v1/alsgedi_global_v6_float/\` (no-sign-request) | ~1 m | The best per-tree signal. The bake should run local-maxima detection, keep trees ≥ 3 m, and emit (x, z, height, crown radius). The renderer then instances \`tree_*\` and scales each one to its height |
| **ETH Global Canopy Height 10 m 2020** (Lang, Schindler, Wegner) | **CC BY 4.0** (ETH Research Collection) | GeoTIFF tiles | 10 m | A coarser fallback. Use it to set density and mean height per cell when the 1 m data is missing or noisy |
| **Hansen / UMD Global Forest Change (v1.12, 2000–2024)** | **CC BY 4.0** | **10×10° GeoTIFF granules**, 7 layers, uint8, 1 arc-second (≈30 m) | 30 m | Use \`treecover2000\` (% canopy > 5 m) with \`lossyear\` masking to get a cheap density field. It's old, but its global coverage is uniform |

**Species heuristic (renderer side, no data needed).** Below 20° N, near the coast, or on built-up and cropland edges, mix in \`tree_palm\`. That covers Chennai, Kochi, Goa and Mumbai. Above about 1,500 m elevation or 30° N, use \`tree_conifer\`. Everywhere else, use \`tree_broadleaf\` plus \`tree_shrub\`. This is a visual heuristic, not botany.

---

## 6. Airport 3D hints

| Source | Licence | What it gives the kit |
|---|---|---|
| **OSM \`aeroway=*\`** | ODbL | Values confirmed on the OSM wiki Key:aeroway page include \`terminal\`, \`hangar\`, \`jet_bridge\`, \`tower\` (also \`man_made=tower\` + \`service=aircraft_control\`), \`windsock\`, \`gate\`, \`parking_position\`, \`holding_position\`, \`taxiway\`, \`taxilane\`, \`apron\`, \`runway\`. Combine with \`building=*\`, \`height\`, \`building:levels\` and \`roof:shape\` |
| **Overture base → \`infrastructure\`** | ODbL (from OSM) | Airports, runways and related infrastructure, already normalised. It's convenient when you bake from Overture parquet, but the content is the same OSM data |
| **OurAirports** | **Public domain** ("no guarantee of accuracy") | \`airports.csv\` (12.8 MB) and \`runways.csv\` (4.1 MB) are already bundled in VC. They give runway ends, headings and displaced thresholds for placing edge, threshold, approach and PAPI lights, ILS antennas and windsocks |
| **AAI eAIP India** (AD 2) | Published by AAI under ICAO Annex 15 (per GEN 0.1, see research 04). **Redistribution terms are unverified**; the AAI site returned an empty page to the fetcher on 15 Dec 2026 | AD 2.12 gives runway THR coordinates and elevations, the authoritative source for light placement in India. AD 2.19 gives navaid positions (LOC, GP, DME) for \`ils_localizer_array\`. AAI does not publish AD 2.24 chart graphics publicly, so taxi geometry has to come from OSM |

**Kit mapping (renderer contract):**

| OSM / derived feature | Kit asset | Placement rule |
|---|---|---|
| \`aeroway=terminal\` polygon | \`terminal_straight\` / \`terminal_glass_facade\` / \`terminal_corner\` / \`terminal_pier_end\` | Walk the polygon edges. Tile the straights in 40 m modules, put corners at vertices, and use pier ends on narrow protrusions. Otherwise extrude with the \`commercial\` facade set |
| \`aeroway=jet_bridge\` way | \`jetbridge_rotunda\` + \`jetbridge_tunnel_a/b\` (scale Z) + \`jetbridge_cab\` | Put the rotunda at the terminal end and the cab at the stand end, then stretch the tunnels along the way |
| \`aeroway=hangar\` or \`building=hangar\` | \`hangar_small\` if the footprint is under 900 m², otherwise \`hangar_large\` | Scale X/Z to the footprint's oriented bounding box |
| \`aeroway=tower\` / \`control_tower\` | \`control_tower_a/b\` | Choose by hash of the OSM id |
| \`man_made=storage_tank\` inside the airport | \`fuel_farm_tank\` | |
| \`building=*\` + \`aeroway=*\` cargo / warehouse | \`cargo_shed\` | |
| \`aeroway=windsock\` node | \`windsock\` (anchor \`mast_base\`) | Rotate the sock to the METAR wind |
| Runway ends (OurAirports / AD 2.12) | edge, threshold, approach, PAPI and localizer assets | Use ICAO spacing. The PAPI lens colour is set by the renderer from the eye-height angle |
| \`parking_position\` / apron | \`tug\`, \`bus\`, \`fuel_truck\`, \`stairs_truck\` | Scatter a few per stand for ambience only |

---

## 7. Offline tiling and on-device budget

- **Bake off-device**, using Python with DuckDB, GDAL and osmium. For each airport bbox:
  1. Query the Overture buildings, transportation and base parquet. (Alternatively, run \`pmtiles extract\` on the Overture PMTiles.)
  2. Clip WorldCover and the canopy COGs with HTTP range reads.
  3. Write one \`<ICAO>.vcscn\` pack, for example FlatBuffers or a simple binary containing:
     - building rings (quantised to 0.1 m in a local ENU frame), with height and class
     - road polylines with a class
     - a land-cover grid at 10 m, RLE-compressed
     - tree instances (x, z, h, type)
- **Expected size (unverified estimate):** 0.5–3 MB per metro airport at 15 km radius. Hundreds of KB for regional fields.
- **Tile scheme:** use the same local ENU tangent plane that \`AirportGeometry.LocalProjection\` uses. Bucket into 1 km cells so the renderer can frustum-cull and switch LOD0 to LOD1 at about 1.5 km. Trees switch to impostors at about 600 m.
- **On the fly ("any airport"):** if a pack is missing, fall back to the live Overpass query VC already runs for aeroway features. Build a minimal pack on the phone from buildings, aeroway and landuse only, using OSM \`height\`/\`levels\` plus class defaults, with no canopy data. Cache it with the terrain pack.

---

## 8. Licence compatibility for a Play Store app

| Licence | Obligation when shipped in a commercial app | Practical rule for VC |
|---|---|---|
| **ODbL 1.0** (OSM, Overture base, buildings and transportation) | Attribution. If you publicly distribute a **Derivative Database** (the baked pack is one), you must offer that database under ODbL. Rendered images are **Produced Works** and may use any licence (OSMF Produced Work guideline) | Show "© OpenStreetMap contributors, Overture Maps Foundation" on the map and scenery screens, and link to openstreetmap.org/copyright. Make the baked \`.vcscn\` packs, not the app code, available under ODbL, for example via a download link or the GitHub releases page. The app code and the CC0 kit are unaffected |
| **CC BY 4.0** (WorldCover, Dynamic World, Meta/WRI CHM, ETH, Hansen, Google Open Buildings if you choose CC BY) | Attribution, a link to the licence, and an indication of changes. No share-alike | Add each required credit line to an in-app "Data sources" screen. Fine for commercial use |
| **CDLA Permissive 2.0** (Microsoft footprints when downloaded directly; some Overture places) | No restrictions on Results. When sharing the **data** itself, include the licence text | Fine for commercial use. Keep the text in the data-sources screen if any raw MS data ships |
| **Public domain** (OurAirports) | None | Credit as a courtesy |
| **CC BY-NC** (OpenAIP; some EOX Sentinel-2 cloudless vintages, see research 03/04) | Non-commercial only | **Keep these out of the Play build** |

**India-specific notes:**

- The Department of Science & Technology's **Guidelines for acquiring and producing Geospatial Data and Geospatial Data Services including Maps (15 Feb 2021)** liberalised geospatial data for Indian entities. They state that "what is readily available globally does not need to be regulated", and keep a *negative list* of sensitive attributes. Generic 3D scenery built from globally published open datasets is consistent with that liberalised regime. However, the exact content of the negative list and how it applies to airports that share military facilities is **unverified**. Several Indian airports are joint civil–military (Pune, Goa-Dabolim, Srinagar and others **(unverified list)**), so **don't model military areas beyond what OSM shows, and keep it generic**.
- Maps of India shown in the app should use boundaries consistent with the Survey of India **(unverified requirement for this app type)**. This affects the 2D basemap, not the 3D kit.

---

## 9. Sources (fetched 15 Dec 2026 unless noted)

- Overture attribution and licences per theme: https://docs.overturemaps.org/attribution/
- Overture buildings guide (ODbL, S3 paths, height rules): https://docs.overturemaps.org/guides/buildings/
- Overture base theme (infrastructure from OSM, land cover from WorldCover): https://docs.overturemaps.org/guides/base/
- Overture cloud sources (GeoParquet, STAC, Azure/S3): https://docs.overturemaps.org/getting-data/cloud-sources/
- Overture PMTiles: https://docs.overturemaps.org/examples/overture-tiles/
- OSM copyright and licence: https://www.openstreetmap.org/copyright
- OSMF Produced Work guideline: https://osmfoundation.org/wiki/Licence/Community_Guidelines/Produced_Work_-_Guideline
- OSM Key:aeroway: https://wiki.openstreetmap.org/wiki/Key:aeroway
- OSM Simple 3D Buildings: https://wiki.openstreetmap.org/wiki/Simple_3D_Buildings
- Geofabrik India extract: https://download.geofabrik.de/asia/india.html
- Microsoft Global ML Building Footprints: https://github.com/microsoft/GlobalMLBuildingFootprints
- Google Open Buildings (licence, sizes): https://sites.research.google/gr/open-buildings/
- Open Buildings v3 on Earth Engine: https://developers.google.com/earth-engine/datasets/catalog/GOOGLE_Research_open-buildings_v3_polygons
- Open Buildings 2.5D Temporal: https://developers.google.com/earth-engine/datasets/catalog/GOOGLE_Research_open-buildings-temporal_v1
- ESA WorldCover data access: https://esa-worldcover.org/en/data-access
- Dynamic World V1: https://developers.google.com/earth-engine/datasets/catalog/GOOGLE_DYNAMICWORLD_V1 · https://datasets.wri.org/datasets/dynamic-world
- Meta/WRI canopy height (AWS registry): https://registry.opendata.aws/dataforgood-fb-forests/
- ETH Global Canopy Height 10 m 2020: https://doi.org/10.3929/ethz-b-000609802
- Hansen GFC v1.12 download and licence: https://storage.googleapis.com/earthenginepartners-hansen/GFC-2024-v1.12/download.html
- OurAirports data: https://ourairports.com/data/
- CDLA Permissive 2.0: https://cdla.dev/permissive-2-0/
- DST geospatial guidelines (India): https://geospatial.dst.gov.in/Guidelines.aspx
- AAI eAIP India: https://aim-india.aai.aero/ (the fetch returned an empty page; content reused from \`vc-studio/research/04\`, verified 11 Dec 2026)
