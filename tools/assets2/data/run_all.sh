#!/usr/bin/env bash
# Rebuild every data-worker output of assets2 (sections 8a, 8b, 8c) end to end.
#   tools/assets2/data/run_all.sh            # build
#   tools/assets2/data/run_all.sh --upload   # build and upload the 8a zips to the "assets2-data" release
# Needs ~15 GB free disk in $VC_DATA_WORK (default /workspace/vc-data-work), ~6 GB RAM, and
# bandwidth to stream the ~96 GB planet once (it is never stored). Logs: $VC_DATA_WORK/logs/.
set -euo pipefail
cd "$(dirname "$0")"
WORK="${VC_DATA_WORK:-/workspace/vc-data-work}"
mkdir -p "$WORK"
if [ ! -x "$WORK/venv/bin/python" ]; then
  python3 -m venv "$WORK/venv"
  "$WORK/venv/bin/pip" install -q -r requirements.txt
fi
command -v osmium >/dev/null || { echo "install osmium-tool (apt-get install osmium-tool)"; exit 1; }
PY="$WORK/venv/bin/python"
$PY s8a_01_scope.py
$PY s8a_02_planet_extract.py
$PY s8a_03_areas.py
$PY s8a_04_build.py
$PY s8b_runways_clean.py
$PY s8c_thresholds_dem.py
$PY s9_night_lights_check.py || true
if [ "${1:-}" = "--upload" ]; then
  bash s8a_05_release_upload.sh
fi
