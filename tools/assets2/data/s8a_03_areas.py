#!/usr/bin/env python3
"""8a step 3: match every scope airport to its aeroway=aerodrome polygon.

Matching rule (documented in README):
  1. aerodrome polygons whose icao/ref:icao tag equals the airport key and that lie within 10 km of
     the OurAirports point win outright (largest if several);
  2. else polygons that contain the OurAirports point, ignoring ones whose icao tag names a
     different airport; the largest such polygon wins;
  3. else the nearest polygon within 1 km of the point whose icao tag is empty or equals the key;
  4. else no polygon: a circle of FALLBACK_RADIUS_M (by airport type) around the OurAirports point is
     used instead and the airport is flagged (aerodrome_polygon=false) in index.json.
Outputs: out/areas.json (key -> match info + area WKT), osm/area_clip.geojson (union of areas
buffered by 300 m, used to cut buildings and aeroway features), osm/aeroway.geojsonseq.
"""
import json
import math
import os
import subprocess

from shapely import wkt
from shapely.geometry import Point, box, shape, mapping
from shapely.ops import unary_union
from shapely.strtree import STRtree

from common import WORK, HERE, get_logger

log = get_logger("s8a_03_areas")
OSM = os.path.join(WORK, "osm")
FALLBACK_RADIUS_M = {"large_airport": 3000, "medium_airport": 2000}
FALLBACK_DEFAULT_M = 1500
BUFFER_M = 300


def deg_buffer(geom, metres, lat):
    """Approximate metric buffer in degrees (equirectangular scale at lat)."""
    from shapely import affinity
    k = max(math.cos(math.radians(lat)), 0.05)
    g = affinity.scale(geom, xfact=k, yfact=1.0, origin=(0, lat))
    g = g.buffer(metres / 111320.0, 16)
    return affinity.scale(g, xfact=1 / k, yfact=1.0, origin=(0, lat))


def dist_m(p, geom, lat):
    k = max(math.cos(math.radians(lat)), 0.05)
    from shapely import affinity
    return affinity.scale(geom, xfact=k, yfact=1, origin=(0, lat)).distance(
        affinity.scale(p, xfact=k, yfact=1, origin=(0, lat))) * 111320.0


def main():
    seq = os.path.join(OSM, "aeroway.geojsonseq")
    subprocess.run(["osmium", "export", "-O", "-c", os.path.join(HERE, "osmium_export.json"),
                    "--add-unique-id=type_id", "-f", "geojsonseq", os.path.join(OSM, "aeroway.osm.pbf"),
                    "-o", seq], check=True)
    aeros = []
    with open(seq) as f:
        for line in f:
            ft = json.loads(line)
            p = ft.get("properties", {})
            if p.get("aeroway") == "aerodrome" and ft["geometry"]["type"] in ("Polygon", "MultiPolygon"):
                g = shape(ft["geometry"])
                if not g.is_valid:
                    g = g.buffer(0)
                aeros.append((ft.get("id"), p, g))
    log.info("aerodrome polygons in clip: %d", len(aeros))
    tree = STRtree([a[2] for a in aeros])
    scope = json.load(open(os.path.join(WORK, "out", "scope.json")))
    areas, nmatch = {}, {"icao_tag": 0, "contains": 0, "near": 0, "fallback": 0}
    for a in scope:
        key, lat, lon = a["key"], a["lat"], a["lon"]
        pt = Point(lon, lat)
        cand = [aeros[i] for i in tree.query(deg_buffer(pt, 10000, lat))]
        def icao_of(p):
            return (p.get("icao") or p.get("ref:icao") or "").strip().upper()
        pick, how = None, None
        tagged = [c for c in cand if icao_of(c[1]) == key]
        if tagged:
            pick, how = max(tagged, key=lambda c: c[2].area), "icao_tag"
        if pick is None:
            cont = [c for c in cand if c[2].contains(pt) and icao_of(c[1]) in ("", key)]
            if cont:
                pick, how = max(cont, key=lambda c: c[2].area), "contains"
        if pick is None:
            near = [(dist_m(pt, c[2], lat), c) for c in cand if icao_of(c[1]) in ("", key)]
            near = [x for x in near if x[0] <= 1000]
            if near:
                pick, how = min(near, key=lambda x: x[0])[1], "near"
        if pick is not None:
            area, osm_id = pick[2], pick[0]
            radius = None
        else:
            radius = FALLBACK_RADIUS_M.get(a["type"], FALLBACK_DEFAULT_M)
            area, osm_id, how = deg_buffer(pt, radius, lat), None, "fallback"
        nmatch[how] += 1
        areas[key] = {"match": how, "aerodrome_osm_id": osm_id, "fallback_radius_m": radius,
                      "area_wkt": wkt.dumps(area, rounding_precision=7),
                      "aerodrome_tags": {k: v for k, v in (pick[1].items() if pick else []) if k in
                                         ("name", "icao", "iata", "ref", "aeroway", "aerodrome:type")}}
    log.info("match counts: %s", nmatch)
    json.dump(areas, open(os.path.join(WORK, "out", "areas.json"), "w"))
    clip = unary_union([deg_buffer(wkt.loads(v["area_wkt"]), BUFFER_M, a["lat"])
                        for a, v in ((a, areas[a["key"]]) for a in scope)])
    clip = clip.intersection(box(-180.0, -89.9999, 180.0, 89.9999))  # buffers near the poles/antimeridian
    json.dump({"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {},
               "geometry": mapping(clip)}]}, open(os.path.join(OSM, "area_clip.geojson"), "w"))
    log.info("area clip: %d parts", len(getattr(clip, "geoms", [clip])))
    # Envelope version (few vertices) for the fast osmium building cut; exact tests happen in Python.
    env = unary_union([g.envelope for g in getattr(clip, "geoms", [clip])])
    json.dump({"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {},
               "geometry": mapping(env)}]}, open(os.path.join(OSM, "area_bbox_clip.geojson"), "w"))
    log.info("area envelope clip: %d parts", len(getattr(env, "geoms", [env])))


if __name__ == "__main__":
    main()
