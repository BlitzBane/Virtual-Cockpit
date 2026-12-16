# ASSETS2 licences and inputs

All generated meshes, textures, atlases and data in the assets2 sections are original work released under CC0 1.0
unless a section below says otherwise. Each worker edits only its own section.

## Section 4

Own work, CC0 1.0: assets/sky/clouds/*, sun.png, moon.png, moon_phases.png (procedural; the moon is not a real
lunar map), haze_presets.json, sky.json, and the rendering of stars_equirect.png. The star positions, magnitudes and
colours in stars_equirect.png and stars.json are facts taken from the catalogue below.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| Bright Star Catalogue, 5th Revised Ed. (preliminary), HEASARC table BSC5P (heasarc_bsc5p.tdat.gz, 9,110 rows, sha256 122628cd...073931) | https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_bsc5p.tdat.gz (doc: https://heasarc.gsfc.nasa.gov/W3Browse/star-catalog/bsc5p.html) | Public domain (assumed): NASA HEASARC marks the table "table_security = public" and states no licence or restriction; the data are catalogue facts | Hoffleit, D. and Warren, W. H. Jr., 1991, The Bright Star Catalogue, 5th Revised Ed. (preliminary); data via NASA HEASARC | 2026-12-16 |
| B-V to temperature relation (formula only) | https://arxiv.org/abs/1201.1809 | Facts / formula, no text copied | Ballesteros, F. J., 2012, "New insights into black bodies", EPL 97, 34008 | 2026-12-16 |
| FAA AC 00-45H Change 2, Aviation Weather Services (METAR rules for metar-to-sky.md) | https://www.faa.gov/documentLibrary/media/Advisory_Circular/AC_00-45H_Chg_2.pdf | US Government work, public domain | Federal Aviation Administration | 2026-12-16 |
| FAA AC 00-6B, Aviation Weather (cloud types, height bands, standard atmosphere) | https://www.faa.gov/documentLibrary/media/Advisory_Circular/AC_00-6B.pdf | US Government work, public domain | Federal Aviation Administration | 2026-12-16 |
| Federal Meteorological Handbook No. 1, FCM-H1-2019 (BR, FG, HZ definitions) | https://www.icams-portal.gov/resources/ofcm/fmh/FMH1/fmh1_2019.pdf | US Government work, public domain | NOAA Office of the Federal Coordinator for Meteorology | 2026-12-16 |
| WMO-No. 8, Part I chapter 9, Measurement of visibility (2018 preliminary edition; MOR definition) | https://old.wmo.int/extranet/pages/prog/www/IMOP/publications/CIMO-Guide/Prelim_2018_ed/8_I_9_en_MR_clean.pdf | Copyright WMO; definition (facts) only, no text copied | World Meteorological Organization | 2026-12-16 |
| pngquant 2.18.0 (tool used to quantise PNGs; not redistributed) | https://pngquant.org | GPL v3 (tool only; output images are not covered) | pngquant authors | 2026-12-16 |

## Section 6

Own work, CC0 1.0: every .glb in assets/kit/airport2/, assets/kit/atlas/airport2*.png/json (procedural textures),
the arrow glyphs in sign_font*.png, data/approach_lights/*.json (positions computed from the public standards below)
and the QA preview. No brands, logos, liveries, real buildings or proprietary chart styling.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| Barlow SemiBold 1.408 (letters and digits in sign_font*.png) | https://github.com/jpt/barlow | SIL Open Font License 1.1 (https://openfontlicense.org) | Copyright 2017 The Barlow Project Authors (https://github.com/jpt/barlow) | 2026-12-16 (system font copy, sha256 07ea3ff2...caef9b) |
| FAA Order JO 6850.2C, Visual Guidance Lighting Systems (08/30/2022) | https://www.faa.gov/documentLibrary/media/Order/FAA_Order_6850.2C.pdf | US Government work, public domain | Federal Aviation Administration | 2026-12-16 |
| FAA Order JO 6850.2B (8/20/2010), cross-check only | https://www.faa.gov/documentLibrary/media/Order/FINAL%20FAA%20Order%206850.2B.pdf | US Government work, public domain | Federal Aviation Administration | 2026-12-16 |
| FAA AC 150/5340-30J, Design and Installation Details for Airport Visual Aids (2/12/2018) | https://www.faa.gov/documentLibrary/media/Advisory_Circular/150-5340-30J.pdf | US Government work, public domain | Federal Aviation Administration | 2026-12-16 |
| UFC 3-535-01, Visual Air Navigation Facilities (2017, archive copy marked cancelled) | https://www.wbdg.org/FFC/DOD/UFC/ARCHIVES/ufc_3_535_01_2017.pdf | US Government work, public domain | US Department of Defense | 2026-12-16 |
| ICAO Annex 14 Vol I, 9th ed. (July 2022), Swiss FOCA copy | https://www.bazl.admin.ch/dam/en/sd-web/PzvzqQpFptul/%5B722611283%5D%20an14_v1_cons%20corr3.pdf | Copyright ICAO; facts (dimensions) only, no text or figures copied | International Civil Aviation Organization | 2026-12-16 |
| CS-ADR-DSN ed. 02 (March 2026), CAA Moldova copy, cross-check | https://caa.md/sites/default/files/users-media/media-12/2026/CS-ADR-DSN_ed.02.pdf | Facts only, no text or figures copied | EASA / CAA Moldova | 2026-12-16 |
| Wikipedia "Unit load device" (LD3 dimensions) | https://en.wikipedia.org/wiki/Unit_load_device | CC BY-SA 4.0; dimensions (facts) only | Wikipedia contributors | 2026-12-16 |
| OSM tag usage (taginfo API) for manifest osm_tags | https://taginfo.openstreetmap.org | ODbL 1.0 (tag names only) | OpenStreetMap contributors | 2026-12-16 |

The sign font atlas contains rendered Barlow glyph bitmaps, not the font software. The OFL allows this; the
copyright notice above and in sign_font.json is kept for attribution.

## Section 8a

Derived database, ODbL 1.0 (not CC0): the per-airport GeoJSON files in the "assets2-data" release and data/ground/index.json
contain OpenStreetMap data. Scripts in tools/assets2/data/ are own work, CC0 1.0.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| OpenStreetMap planet dump 2026-12-07 (OpenStreetMap on AWS, planet-latest.osm.pbf = 2026/planet-261207.osm.pbf, ETag 78aa6263db98168d51a861db921313cd-5743) | https://osm-pds.s3.amazonaws.com/planet-latest.osm.pbf | Open Database License 1.0 (https://opendatacommons.org/licenses/odbl/1-0/) | © OpenStreetMap contributors (https://www.openstreetmap.org/copyright) | 2026-12-16 (streamed 04:33-05:08 UTC) |
| OurAirports airports.csv (sha256 59d6dd5e...b262e, Last-Modified 16 Dec 2026 02:53:57 GMT) | https://davidmegginson.github.io/ourairports-data/airports.csv | Public domain (https://ourairports.com/data/) | OurAirports (attribution not required; given as courtesy) | 2026-12-16 |

Required notice, also in the release notes: "Contains information from OpenStreetMap, which is made available here under the
Open Database License (ODbL). © OpenStreetMap contributors." Anyone redistributing the ground files must keep them under ODbL
and keep this attribution (the app should show "© OpenStreetMap contributors" where it displays this data).

## Section 9

assets/night/*.png and index.json are derived from NASA imagery (resampled and cut into blocks), public domain in the
United States as NASA content. Processing script: own work, CC0 1.0.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| NASA Earth Observatory "Earth at Night" Black Marble 2016 Grayscale, 500 m, tiles BlackMarble_2016_A1..D2_geo_gray.tif | https://science.nasa.gov/earth/earth-observatory/earth-at-night/maps/ and https://assets.science.nasa.gov/content/dam/science/esd/eo/images/imagerecords/144000/144897/ | NASA imagery: "generally not subject to copyright in the United States"; NASA should be acknowledged as the source (https://www.nasa.gov/nasa-brand-center/images-and-media/) | NASA Earth Observatory / Black Marble (Suomi NPP VIIRS), 2016 | 2026-12-16 |

The source is a tone-mapped display image, not radiance (stated in index.json). Not used: NASA Black Marble VNP46A4
(needs Earthdata Login) and EOG VNL (needs an EOG account).

## Section 8b

data/ourairports_clean/*.csv: derived from OurAirports (public domain) plus threshold coordinates taken from OpenStreetMap
for 754 runways, so the cleaned runways.csv and changes.csv are distributed under ODbL 1.0 with the OSM attribution below.
Script: own work, CC0 1.0.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| OurAirports runways.csv (sha256 7bac23af...dff687, Last-Modified 16 Dec 2026 02:53:57 GMT) | https://davidmegginson.github.io/ourairports-data/runways.csv | Public domain (https://ourairports.com/data/) | OurAirports (courtesy credit) | 2026-12-16 |
| OpenStreetMap aeroway=runway lines (from the Section 8a extract, planet 2026-12-07) | https://osm-pds.s3.amazonaws.com/planet-latest.osm.pbf | ODbL 1.0 | © OpenStreetMap contributors (https://www.openstreetmap.org/copyright) | 2026-12-16 |
| World Magnetic Model 2025 coefficients, as bundled in pygeomag 1.1.0 (declination check only, nothing redistributed) | https://www.ncei.noaa.gov/products/world-magnetic-model | US Government work, public domain | NOAA NCEI / British Geological Survey | 2026-12-16 |

## Section 8c

data/thresholds.csv: values sampled from Copernicus DEM (adapted), plus OurAirports/OSM coordinates from 8b. The Copernicus DEM licence is not one of the spec's listed licences (public domain, CC0, CC BY, ODbL).
**Aditya accepted the Copernicus DEM licence on 16 Dec 2026, with the required credit** (the notices and the liability
sentence below).

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| Copernicus DEM GLO-30 Public (2021 release), COGs | https://copernicus-dem-30m.s3.amazonaws.com/ (registry: https://registry.opendata.aws/copernicus-dem/) | Licence for Copernicus DEM instance COP-DEM-GLO-30-F "Full, Free & Open Licence for the use of the Copernicus WorldDEM-30": https://docs.sentinel-hub.com/api/latest/static/files/data/dem/resources/license/License-COPDEM-30.pdf (also linked from https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM) | produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved | 2026-12-16 |
| Copernicus DEM GLO-90 (68 points where no public GLO-30 tile exists) | https://copernicus-dem-90m.s3.amazonaws.com/ | Copernicus DEM GLO-90 licence (same terms, WorldDEM-90), per the AWS registry entry above | produced using Copernicus WorldDEM-90 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved | 2026-12-16 |

Licence terms quoted from the GLO-30 licence (Articles 4-6): rights granted are "(a) reproduction; (b) distribution;
(c) communication to the General Public; (d) adaptation, modification and combination with other data and information",
"free of charge", "worldwide and without limitation in time". Obligations: show the notice above when distributing;
for modified data use the "produced using Copernicus WorldDEM-30 ..." notice; add this sentence to any licence or legal
notice: "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for
any use of the Copernicus WorldDEM-30"; do not imply endorsement; pass the same obligations on to subsequent users.
The app's credits screen should carry both sentences if thresholds.csv ships.


## Section 5

Own work, CC0 1.0: assets/terrain/*.png (procedural, no imagery) and the generator, QA and validator code in
tools/assets2/. terrain_classes.json uses only the class codes, class names and legend colours (facts) from the
manual below; no WorldCover raster data is included or redistributed.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| ESA WorldCover Product User Manual V2.0 (WorldCover_PUM_v2.0, issue 2.0, 2022-10-24), Table 3 "Coding of the Map layer and definition of the classes", pp. 15-16 (sha256 4301a3d9...d8490107) | https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/docs/WorldCover_PUM_V2.0.pdf | CC BY 4.0 (manual section 5.1); facts only, no text copied | © ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium | 2026-12-16 |

## Section 3

Own work, CC0 1.0: every .glb in assets/kit/landmark/, assets/kit/atlas/landmark*.png/json (procedural textures made with numpy noise and simple shapes, no photographs), assets/kit/previews/landmark_sheet.png, docs/research/osm-landmark-mapping.md and the generator, QA and validator code in tools/assets2/. The assets are generic building types. None of them copies a real building, and they contain no brands or logos.

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| OpenStreetMap wiki tag pages (tag names, definitions and status values only; no text copied beyond short quoted definitions), as listed in docs/research/osm-landmark-mapping.md | https://wiki.openstreetmap.org/wiki/Map_features | CC BY-SA 2.0 (wiki text); tag names are facts | OpenStreetMap wiki contributors | 2026-12-16 |
| Blender 4.2.3 LTS (QA renders only; nothing from Blender is shipped) | https://www.blender.org | GPL-2.0-or-later (software); render output is ours | Blender Foundation | 2026-12-16 (installed copy) |

## Section 7

Own work, CC0 1.0: everything in media/ (icon layers, Play icon, feature graphic, device frames and JSON, video index),
the promo videos (GitHub release assets2-data), the soundtrack (synthesised in numpy, no samples) and tools/assets2/media_*.py. Artwork is an
original generic attitude-indicator motif; no real avionics artwork, logos or brands. The videos render only assets2
kit content, whose own licences are listed in the sections above (NASA Black Marble for the assets/night glow, see
Section 9).

| Input | URL | Licence | Attribution | Fetched |
|---|---|---|---|---|
| Barlow Semi Condensed (Bold, Light), title and caption type rendered into the PNGs and videos | https://fonts.google.com/specimen/Barlow+Semi+Condensed | SIL Open Font License 1.1 | Jeremy Tribby | 2026-12-16 (installed copy) |
| Inter (variable), tagline type | https://fonts.google.com/specimen/Inter | SIL Open Font License 1.1 | Rasmus Andersson | 2026-12-16 (installed copy) |
| Blender 4.2.3 LTS (renders the promo frames; nothing from Blender is shipped) | https://www.blender.org | GPL-2.0-or-later (software); render output is ours | Blender Foundation | 2026-12-16 (installed copy) |
| FFmpeg with libx264 (encoding only) | https://ffmpeg.org | LGPL/GPL (software); output is ours | FFmpeg developers, x264 project | 2026-12-16 (installed copy) |
