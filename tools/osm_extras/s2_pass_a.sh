#!/usr/bin/env bash
# Pass A: stream the planet once (never stored) and keep only tagged objects.
#  - extras: every object matching filters_extras.txt, worldwide (ways keep full node-ref lists, no node coords yet)
#  - woods:  objects matching filters_woods.txt that touch the airport boxes (s1_boxes.py)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
W="${OSMX_WORK:-/workspace/osm-extras-work}"
URL="${PLANET_URL:-https://osm-pds.s3.amazonaws.com/2026/planet-261207.osm.pbf}"
cd "$W/osm"
curl -sSfL --retry 3 "$URL" \
 | tee >(osmium extract -s simple -p boxes.geojson -F pbf - -f pbf,pbf_compression=none -o - \
          | osmium tags-filter -R -F pbf - -e "$HERE/filters_woods.txt" -f pbf -O -o woodsA.pbf.part \
          && mv woodsA.pbf.part woodsA.pbf) \
 | osmium tags-filter -R -F pbf - -e "$HERE/filters_extras.txt" -f pbf -O -o extrasA.pbf.part
mv extrasA.pbf.part extrasA.pbf
for i in $(seq 1 600); do [ -f woodsA.pbf ] && break; sleep 2; done
ls -la extrasA.pbf woodsA.pbf
echo PASS_A_DONE
