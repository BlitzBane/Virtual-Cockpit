#!/usr/bin/env bash
# Build the id list for the next streaming pass: every node referenced by a way and every
# way/node member of a relation in the given input files that is not already present.
#   s3_ids.sh OUT_IDS INPUT.pbf [INPUT.pbf ...]
set -euo pipefail
OUT="$1"; shift
export LC_ALL=C
T="$(mktemp -d "${OSMX_WORK:-/workspace/osm-extras-work}/tmp_ids.XXXX")"
for f in "$@"; do osmium cat "$f" -f opl; done > "$T/all.opl"
# objects already present
cut -d' ' -f1 "$T/all.opl" | sort -u -S 2G -T "$T" > "$T/present"
# way node refs (OPL field "Nn1,n2,...") and relation members (field "Mw1@outer,n2@,...")
awk '{ for (i = 2; i <= NF; i++) {
         c = substr($i, 1, 1)
         if (c == "N" && substr($1,1,1) == "w") { n = split(substr($i, 2), a, ","); for (j = 1; j <= n; j++) if (a[j] != "") print a[j] }
         else if (c == "M" && substr($1,1,1) == "r") { n = split(substr($i, 2), a, ","); for (j = 1; j <= n; j++) { split(a[j], b, "@"); t = substr(b[1],1,1); if (t == "n" || t == "w") print b[1] } }
       } }' "$T/all.opl" | sort -u -S 2G -T "$T" > "$T/wanted"
comm -23 "$T/wanted" "$T/present" > "$OUT"
echo "present $(wc -l < "$T/present") wanted $(wc -l < "$T/wanted") missing $(wc -l < "$OUT")"
grep -c '^w' "$OUT" | sed 's/^/missing ways: /' || true
rm -rf "$T"
