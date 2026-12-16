#!/usr/bin/env bash
# Rebuild the OSM scenery extras end to end (OUTPUT 1 extras tiles, OUTPUT 2 woods per airport).
#   tools/osm_extras/run_all.sh [--skip-pass-a]
# Needs osmium-tool, curl, python3 with shapely, pyproj, osmium (pyosmium), numpy; ~60 GB free disk in
# $OSMX_WORK (default /workspace/osm-extras-work) and bandwidth to stream the ~96 GB planet three times
# (it is never stored). GROUND_INDEX defaults to data/ground/index.json from grok/assets2 (8a).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
W="${OSMX_WORK:-/workspace/osm-extras-work}"
export OSMX_WORK="$W"
PY="${PYTHON:-$W/venv/bin/python}"
GIDX="${GROUND_INDEX:-$W/ground_index.json}"
mkdir -p "$W/osm" "$W/out" "$W/release"
cd "$W/osm"
log() { echo "[$(date -u +%FT%TZ)] $*"; }
if [ "${1:-}" != "--skip-pass-a" ]; then
  "$PY" "$HERE/s1_boxes.py" "$GIDX" boxes.geojson
  log "pass A"; bash "$HERE/s2_pass_a.sh"
fi
log "ids for pass B"; bash "$HERE/s3_ids.sh" idsB.txt extrasA.pbf woodsA.pbf
log "pass B"; bash "$HERE/s4_pass_getid.sh" idsB.txt B.pbf
osmium cat B.pbf -t way -O -o B_ways.pbf
log "ids for pass C"; bash "$HERE/s3_ids.sh" idsC.txt extrasA.pbf woodsA.pbf B.pbf
if [ -s idsC.txt ]; then log "pass C"; bash "$HERE/s4_pass_getid.sh" idsC.txt C.pbf; else osmium cat B_ways.pbf -t node -O -o C.pbf; fi
log "merge"; osmium merge extrasA.pbf woodsA.pbf B.pbf C.pbf -O -o all.pbf
osmium fileinfo -e all.pbf | grep -E 'Number of (nodes|ways|relations)'
bash "$HERE/s3_ids.sh" idsD.txt all.pbf || true
log "build"; rm -rf "$W/out" && mkdir -p "$W/out"; "$PY" "$HERE/s5_build.py" all.pbf "$GIDX" "$W/out" "$W/osm/nodes.idx"
"$PY" "$HERE/s5b_fix_tiles.py" "$W/out"
log "package"; rm -rf "$W/release" && mkdir -p "$W/release"; "$PY" "$HERE/s6_package.py" "$W/out" "$GIDX" "$W/release"
log "validate"; "$PY" "$HERE/validate.py" "$W/out" --release "$W/release" --ground "$GIDX" --report "$W/validate-report.txt"
log "ALL_DONE"
