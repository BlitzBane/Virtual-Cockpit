#!/usr/bin/env python3
"""8a step 1: fetch OurAirports, select scope, assign keys, write the clip polygon for the planet extract.

Outputs (WORK):
  in/airports.csv, in/runways.csv (+ .meta.json provenance)
  out/scope.json        [{key, key_source, ident, type, name, lat, lon, iso_country, scheduled_service}]
  osm/clip.geojson      union of generous boxes around every scope airport (for osmium extract)
"""
import csv
import json
import math
import os

from shapely.geometry import box, mapping
from shapely.ops import unary_union

from common import WORK, OURAIRPORTS_BASE, fetch, get_logger, airport_key, in_scope

log = get_logger("s8a_01_scope")

# Half-size of the clip box around the OurAirports reference point, km. Generous so that whole
# aerodrome polygons (largest ~ 35 km across) survive the single-pass "simple" extract.
HALF_KM = {"large_airport": 20.0, "medium_airport": 10.0}
HALF_KM_DEFAULT = 6.0
TYPE_RANK = {"large_airport": 0, "medium_airport": 1, "small_airport": 2, "seaplane_base": 3,
             "heliport": 4, "balloonport": 5, "closed": 6}


def main():
    for name in ("airports", "runways"):
        fetch(OURAIRPORTS_BASE + name + ".csv", os.path.join(WORK, "in", name + ".csv"), log)
    rows = list(csv.DictReader(open(os.path.join(WORK, "in", "airports.csv"), encoding="utf-8")))
    scope = [r for r in rows if in_scope(r)]
    log.info("airports.csv rows=%d in scope=%d", len(rows), len(scope))
    # Resolve key collisions: best type wins the plain key, the loser gets KEY_<ident>.
    scope.sort(key=lambda r: (TYPE_RANK.get(r["type"], 9), r["ident"]))
    out, seen = [], set()
    for r in scope:
        key, src = airport_key(r)
        if key in seen:
            key, src = (key + "_" + r["ident"].upper()), src + "+ident_dedup"
            log.warning("key collision for ident %s -> %s", r["ident"], key)
        seen.add(key)
        out.append({"key": key, "key_source": src, "ident": r["ident"], "icao_code": r["icao_code"],
                    "iata_code": r["iata_code"], "type": r["type"], "name": r["name"],
                    "lat": float(r["latitude_deg"]), "lon": float(r["longitude_deg"]),
                    "iso_country": r["iso_country"], "scheduled_service": r["scheduled_service"]})
    json.dump(out, open(os.path.join(WORK, "out", "scope.json"), "w"), indent=0)
    boxes = []
    for a in out:
        h = HALF_KM.get(a["type"], HALF_KM_DEFAULT)
        dlat = h / 111.32
        dlon = min(h / (111.32 * max(math.cos(math.radians(a["lat"])), 0.05)), 179.0)
        s, n = max(a["lat"] - dlat, -89.999), min(a["lat"] + dlat, 89.999)
        w, e = a["lon"] - dlon, a["lon"] + dlon
        if w < -180:
            boxes += [box(-180, s, e, n), box(w + 360, s, 180, n)]
        elif e > 180:
            boxes += [box(w, s, 180, n), box(-180, s, e - 360, n)]
        else:
            boxes.append(box(w, s, e, n))
    u = unary_union(boxes).simplify(0.0)
    gj = {"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {}, "geometry": mapping(u)}]}
    json.dump(gj, open(os.path.join(WORK, "osm", "clip.geojson"), "w"))
    log.info("clip polygon: %d boxes -> %s with %d parts, area %.1f sq deg", len(boxes), u.geom_type,
             len(getattr(u, "geoms", [u])), u.area)


if __name__ == "__main__":
    main()
