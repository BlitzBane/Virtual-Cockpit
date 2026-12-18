# Licence: OSM scenery extras

The OSM scenery extras (release `osm-extras` on BlitzBane/Virtual-Cockpit, and the committed indexes
`data/extras/index.json` and `data/woods/index.json`) are derived from OpenStreetMap data.

| Input | Source | Licence | Date |
|---|---|---|---|
| OpenStreetMap planet dump `planet-261207.osm.pbf` (same dump as assets2 section 8a; S3 ETag `78aa6263db98168d51a861db921313cd-5743`) | https://osm-pds.s3.amazonaws.com/2026/planet-261207.osm.pbf (AWS Open Data mirror of https://planet.openstreetmap.org) | Open Database License (ODbL) 1.0 | data as of 2026-12-07; streamed 16 Dec 2026 |
| Airport list and keys | `data/ground/index.json` (assets2 8a, branch `grok/assets2`), from OurAirports airports.csv | OurAirports data: public domain | fetched for 8a on 16 Dec 2026 |

**Required attribution** (show it wherever the extras or woods are rendered, for example in the app's about/credits screen next to the other OSM credit):

> © OpenStreetMap contributors

Full form: "© OpenStreetMap contributors, data available under the Open Database License (ODbL) 1.0, https://www.openstreetmap.org/copyright".

## What ODbL means for this data

- `extras/*.json.gz`, `woods/*.json.gz` and both index files are a *Derivative Database* of OpenStreetMap and are released under ODbL 1.0. Every FeatureCollection carries `"attribution"` and `"licence": "ODbL-1.0"` members.
- Rendered scenery in the app (3D models placed from these points, tree meshes) is a *Produced Work*: it needs the attribution above but the app itself does not have to be ODbL.
- If the app redistributes the database files themselves (it does, by downloading them from the release), they must stay under ODbL and anyone receiving them may re-use them under ODbL. The scripts in `tools/osm_extras/` that rebuild the data from the planet are in this repository, which satisfies the "offer the derivative database or the means to create it" requirement.
- The tools in `tools/osm_extras/` are our own code (CC0, like the rest of the assets2 tooling).
