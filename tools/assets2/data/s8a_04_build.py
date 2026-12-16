#!/usr/bin/env python3
"""8a step 4: build one gzipped GeoJSON per airport, ground/index.json and the per-letter zips.

Per airport file  out/ground/<first char of key>/<KEY>.geojson.gz  (WGS84, 7 decimals):
  - the matched aeroway=aerodrome polygon (if any),
  - every aeroway=runway/taxiway/taxilane/apron/terminal/hangar/gate/parking_position/
    holding_position/stopway/windsock/navigationaid feature intersecting the aerodrome area
    buffered by 300 m,
  - every building=* whose representative point lies inside the aerodrome area.
  Properties kept: id (OSM type+id, e.g. w123), aeroway, building, ref, name, width, surface,
  height, building:levels.
Zips  out/release/ground_<char>.zip  hold ground/<CHAR>/<KEY>.geojson.gz.
Index out/ground/index.json, copied to REPO/data/ground/index.json.
"""
import gzip
import json
import os
import shutil
import subprocess
import zipfile
from collections import defaultdict

from shapely import wkt
from shapely.geometry import shape
from shapely.strtree import STRtree

from common import WORK, HERE, REPO, get_logger
from s8a_03_areas import deg_buffer, BUFFER_M

log = get_logger("s8a_04_build")
OSM = os.path.join(WORK, "osm")
OUT = os.path.join(WORK, "out")
AEROWAY_TYPES = {"runway", "taxiway", "taxilane", "apron", "terminal", "hangar", "gate", "parking_position",
                 "holding_position", "stopway", "windsock", "navigationaid"}
KEEP = ("aeroway", "building", "ref", "name", "width", "surface", "height", "building:levels")
ATTRIBUTION = "\u00a9 OpenStreetMap contributors, ODbL 1.0 (https://www.openstreetmap.org/copyright)"


def rnd(c):
    if isinstance(c, (list, tuple)):
        if c and isinstance(c[0], (int, float)):
            return [round(c[0], 7), round(c[1], 7)]
        return [rnd(x) for x in c]
    return c


def slim(ft):
    p = ft.get("properties") or {}
    props = {"id": ft.get("id")}
    props.update({k: p[k] for k in KEEP if k in p})
    return {"type": "Feature", "properties": props,
            "geometry": {"type": ft["geometry"]["type"], "coordinates": rnd(ft["geometry"]["coordinates"])}}


def bbox_update(bb, coords):
    if coords and isinstance(coords[0], (int, float)):
        x, y = coords[0], coords[1]
        bb[0], bb[1], bb[2], bb[3] = min(bb[0], x), min(bb[1], y), max(bb[2], x), max(bb[3], y)
    else:
        for c in coords:
            bbox_update(bb, c)


def main():
    planet = json.load(open(os.path.join(OSM, "planet_info.json")))
    osm_date = planet.get("osm_date") or planet.get("last_modified")
    scope = json.load(open(os.path.join(OUT, "scope.json")))
    areas = json.load(open(os.path.join(OUT, "areas.json")))
    keys = [a["key"] for a in scope]
    lat = {a["key"]: a["lat"] for a in scope}
    area_g = [wkt.loads(areas[k]["area_wkt"]) for k in keys]
    buf_g = [deg_buffer(g, BUFFER_M, lat[k]) for g, k in zip(area_g, keys)]
    t_area, t_buf = STRtree(area_g), STRtree(buf_g)
    feats = defaultdict(dict)  # key -> osm id -> feature

    # buildings: cut to the aerodrome areas first (small), then export
    bpbf = os.path.join(OSM, "building_in_areas.osm.pbf")
    subprocess.run(["osmium", "extract", "-O", "-s", "smart", "-p", os.path.join(OSM, "area_bbox_clip.geojson"),
                    os.path.join(OSM, "building.osm.pbf"), "-o", bpbf], check=True)
    bseq = os.path.join(OSM, "building.geojsonseq")
    subprocess.run(["osmium", "export", "-O", "-c", os.path.join(HERE, "osmium_export.json"),
                    "--add-unique-id=type_id", "-f", "geojsonseq", bpbf, "-o", bseq], check=True)

    aero_ids = {areas[k]["aerodrome_osm_id"]: k for k in keys if areas[k]["aerodrome_osm_id"]}
    n_aw = 0
    with open(os.path.join(OSM, "aeroway.geojsonseq")) as f:
        for line in f:
            ft = json.loads(line)
            p = ft.get("properties") or {}
            aw = p.get("aeroway")
            if aw == "aerodrome" and ft.get("id") in aero_ids:
                feats[aero_ids[ft["id"]]][ft["id"]] = slim(ft)
                for k2, v in areas.items():  # an aerodrome can serve two scope keys
                    if v["aerodrome_osm_id"] == ft["id"]:
                        feats[k2][ft["id"]] = slim(ft)
                continue
            if aw not in AEROWAY_TYPES:
                continue
            g = shape(ft["geometry"])
            hits = [i for i in t_buf.query(g) if buf_g[i].intersects(g)]
            if hits:
                n_aw += 1
                s = slim(ft)
                for i in hits:
                    feats[keys[i]][ft["id"]] = s
    log.info("aeroway features assigned: %d", n_aw)
    n_b = 0
    with open(bseq) as f:
        for line in f:
            ft = json.loads(line)
            if "building" not in (ft.get("properties") or {}):
                continue
            g = shape(ft["geometry"])
            rp = g.representative_point() if not g.is_empty else None
            if rp is None:
                continue
            hits = [i for i in t_area.query(rp) if area_g[i].contains(rp)]
            if hits:
                n_b += 1
                s = slim(ft)
                for i in hits:
                    feats[keys[i]].setdefault(ft["id"], s)
    log.info("buildings assigned: %d", n_b)

    gdir = os.path.join(OUT, "ground")
    shutil.rmtree(gdir, ignore_errors=True)
    os.makedirs(gdir)
    index = []
    by_letter = defaultdict(list)
    for a in scope:
        k = a["key"]
        fl = list(feats.get(k, {}).values())
        ar = areas[k]
        entry = {"icao": k, "key_source": a["key_source"], "ident": a["ident"], "name": a["name"],
                 "type": a["type"], "lat": a["lat"], "lon": a["lon"],
                 "aerodrome_polygon": ar["match"] != "fallback", "match": ar["match"],
                 "aerodrome_osm_id": ar["aerodrome_osm_id"], "fallback_radius_m": ar["fallback_radius_m"],
                 "features": len(fl),
                 "counts": {}, "bbox": None, "bytes": 0, "file": None, "zip": None, "osm_date": osm_date}
        for x in fl:
            t = x["properties"].get("aeroway") or "building"
            if t != "aerodrome" and "building" in x["properties"] and not x["properties"].get("aeroway"):
                t = "building"
            entry["counts"][t] = entry["counts"].get(t, 0) + 1
        if fl:
            bb = [180.0, 90.0, -180.0, -90.0]
            for x in fl:
                bbox_update(bb, x["geometry"]["coordinates"])
            entry["bbox"] = [round(v, 7) for v in bb]
            letter = k[0]
            os.makedirs(os.path.join(gdir, letter), exist_ok=True)
            rel = f"ground/{letter}/{k}.geojson.gz"
            fc = {"type": "FeatureCollection", "icao": k, "osm_date": osm_date, "attribution": ATTRIBUTION,
                  "licence": "ODbL-1.0", "features": fl}
            data = json.dumps(fc, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
            with open(os.path.join(OUT, rel), "wb") as fo:
                fo.write(gzip.compress(data, 9, mtime=0))
            entry["bytes"] = os.path.getsize(os.path.join(OUT, rel))
            entry["file"] = rel
            entry["zip"] = f"ground_{letter.lower()}.zip"
            by_letter[letter].append(rel)
        index.append(entry)
    rdir = os.path.join(OUT, "release")
    os.makedirs(rdir, exist_ok=True)
    for f in os.listdir(rdir):
        if f.startswith("ground_") and f.endswith(".zip"):
            os.remove(os.path.join(rdir, f))
    for letter, rels in sorted(by_letter.items()):
        with zipfile.ZipFile(os.path.join(rdir, f"ground_{letter.lower()}.zip"), "w", zipfile.ZIP_STORED) as z:
            for rel in sorted(rels):
                z.write(os.path.join(OUT, rel), rel)
    doc = {"version": 1, "generated_utc": __import__("common").utcnow(), "osm_date": osm_date,
           "osm_source": planet["url"], "attribution": ATTRIBUTION, "licence": "ODbL-1.0",
           "release": "assets2-data", "key_rule": "icao_code, else gps_code, else ident (upper-case)",
           "airports": index}
    json.dump(doc, open(os.path.join(gdir, "index.json"), "w"), indent=0, ensure_ascii=False)
    os.makedirs(os.path.join(REPO, "data", "ground"), exist_ok=True)
    shutil.copy(os.path.join(gdir, "index.json"), os.path.join(REPO, "data", "ground", "index.json"))
    n0 = sum(1 for e in index if e["features"] == 0)
    nf = sum(1 for e in index if not e["aerodrome_polygon"])
    log.info("airports %d, with features %d, empty %d, fallback %d, total features %d",
             len(index), len(index) - n0, n0, nf, sum(e["features"] for e in index))


if __name__ == "__main__":
    main()
