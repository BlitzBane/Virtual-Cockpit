#!/usr/bin/env bash
# Upload the 8a per-letter zips (+ index.json) to the GitHub prerelease "assets2-data" on
# BlitzBane/Virtual-Cockpit. Creates the release if missing; re-uploads with --clobber.
set -euo pipefail
REPO_SLUG="${REPO_SLUG:-BlitzBane/Virtual-Cockpit}"
WORK="${VC_DATA_WORK:-/workspace/vc-data-work}"
REL="$WORK/out/release"
NOTES="$(dirname "$0")/release_notes.md"
if ! gh release view assets2-data -R "$REPO_SLUG" >/dev/null 2>&1; then
  gh release create assets2-data -R "$REPO_SLUG" --prerelease --target grok/assets2 \
    --title "assets2-data (offline data for Virtual Cockpit)" --notes-file "$NOTES"
else
  gh release edit assets2-data -R "$REPO_SLUG" --notes-file "$NOTES"
fi
cp "$WORK/out/ground/index.json" "$REL/ground_index.json"
for f in "$REL"/ground_*.zip "$REL/ground_index.json"; do
  for i in 1 2 3 4 5; do
    gh release upload assets2-data "$f" -R "$REPO_SLUG" --clobber && break
    echo "retry $i for $f"; sleep $((i * 20))
  done
done
gh release view assets2-data -R "$REPO_SLUG" --json assets -q '.assets[] | [.name, .size] | @tsv'
