Offline data for Virtual Cockpit (assets2, data worker). Prerelease; files are referenced by the committed index files on branch grok/assets2.

## Section 8a: airport ground data
- `ground_<c>.zip`: one stored zip per first character of the airport key. Each holds `ground/<C>/<KEY>.geojson.gz` (gzipped GeoJSON, WGS84, 7 decimals). Unzip all of them at one root.
- `ground_index.json`: identical to `data/ground/index.json` on grok/assets2.
- Source: OpenStreetMap planet dump 2026-12-07 (OpenStreetMap on AWS, s3://osm-pds/2026/planet-261207.osm.pbf), and OurAirports airports.csv fetched 2026-12-16.
- Rebuild: `tools/assets2/data/run_all.sh` (see tools/assets2/data/README.md).

## Attribution and licence
The ground data contains information from OpenStreetMap, which is made available under the Open Database License (ODbL) 1.0: https://opendatacommons.org/licenses/odbl/1-0/

© OpenStreetMap contributors (https://www.openstreetmap.org/copyright)

These files are a Derivative Database of OpenStreetMap and are released under ODbL 1.0. Airport selection and identifiers come from OurAirports (public domain, https://ourairports.com/data/).
