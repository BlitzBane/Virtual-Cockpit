#!/usr/bin/env bash
# Stream the same planet again and keep only the objects listed in an id file (no references added).
#   s4_pass_getid.sh IDS.txt OUT.pbf
set -euo pipefail
URL="${PLANET_URL:-https://osm-pds.s3.amazonaws.com/2026/planet-261207.osm.pbf}"
curl -sSfL --retry 3 "$URL" | osmium getid -F pbf - -i "$1" -f pbf -O -o "$2.part"
mv "$2.part" "$2"
ls -la "$2"
echo GETID_DONE
