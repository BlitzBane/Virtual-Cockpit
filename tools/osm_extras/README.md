# tools/osm_extras: OSM scenery extras pipeline

Builds the two offline datasets in release `osm-extras` from one OpenStreetMap planet dump
(`planet-261207.osm.pbf`, the same dump as assets2 section 8a). See `OSM-EXTRAS-SUMMARY.md` at the
repo root for the file formats and results.

| Script | What it does |
|---|---|
| `run_all.sh` | Runs every step below. `--skip-pass-a` reuses an existing pass A. |
| `s1_boxes.py` | Region for woods: ±20 km squares around every airport in `data/ground/index.json` (8a), unioned. |
| `s2_pass_a.sh` | Streams the planet once: `osmium tags-filter -R` with `filters_extras.txt` worldwide, and `osmium extract -s simple` (boxes) → `tags-filter -R` with `filters_woods.txt`. |
| `s3_ids.sh` | Lists node refs of ways and way/node members of relations that are not yet present. |
| `s4_pass_getid.sh` | Streams the planet again and keeps only those ids (`osmium getid`). Run twice: pass B (way nodes + relation member ways) and pass C (nodes of those member ways). |
| `s5_build.py` | pyosmium + shapely: assigns kinds (`common.py`), builds points, footprints, lines, multipolygons; clips woods to 10 km; writes the .json.gz files. |
| `s6_package.py` | Writes `extras/index.json`, `woods/index.json` and the stored (uncompressed) zips. |
| `validate.py` | Validator; exit 1 on any failure. Standard library only. |
| `common.py` | Tag → kind rules, height parsing, 6-decimal GeoJSON output, OSM date/source constants. |

The planet (~96 GB) is never stored: it is streamed three times (pass A, B, C), which keeps the disk
need around 60 GB. Requirements: osmium-tool ≥ 1.16, curl, `pip install -r requirements.txt`.

```
OSMX_WORK=/workspace/osm-extras-work GROUND_INDEX=data/ground/index.json tools/osm_extras/run_all.sh
python3 tools/osm_extras/validate.py $OSMX_WORK/out --release $OSMX_WORK/release --ground data/ground/index.json
```
