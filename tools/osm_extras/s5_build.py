"""Build OUTPUT 1 (extras tiles) and OUTPUT 2 (woods per airport) from the merged pass A/B/C file.

    s5_build.py ALL.pbf GROUND_INDEX.json OUT_DIR [NODE_INDEX_FILE]

Writes OUT_DIR/extras/<key>.json.gz, OUT_DIR/woods/<KEY>.json.gz and OUT_DIR/build_stats.json.
Index files (with zip names) are written by s6_package.py.
"""
import collections
import gzip
import hashlib
import json
import math
import os
import sys
import time

import numpy as np
import osmium
import pyproj
import shapely
from shapely import wkb as swkb
from shapely.geometry import LineString, MultiLineString, MultiPolygon, Point, Polygon

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import (ATTRIBUTION, LICENCE, LINEAR_KINDS, OSM_DATE, OSM_SOURCE, extras_kind, geom_json,
                    m_per_deg, parse_height, tile_key, woods_kind)

SRC, GIDX, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
NIDX = sys.argv[4] if len(sys.argv) > 4 else os.path.join(OUT, "nodes.idx")
RADIUS_M = 10000.0
EXTRAS_SIMPLIFY_M = 1.0
WOODS_SIMPLIFY_M = 5.0
t0 = time.time()
log = lambda *a: print(f"[{time.time() - t0:7.0f}s]", *a, flush=True)

# ---------------------------------------------------------------- airports
aps = json.load(open(GIDX))["airports"]
AP = []
cells = collections.defaultdict(list)
for i, a in enumerate(aps):
    lat, lon = a["lat"], a["lon"]
    dlat = RADIUS_M / 110574.0 * 1.02
    dlon = min(180.0, RADIUS_M / (111320.0 * max(1e-6, math.cos(math.radians(lat)))) * 1.02)
    bb = (lon - dlon, max(-90, lat - dlat), lon + dlon, min(90, lat + dlat))
    AP.append({"key": a["icao"], "lat": lat, "lon": lon, "bbox": bb, "tr": None})
    for ci in range(math.floor(bb[1]), math.floor(bb[3]) + 1):
        for cj in range(math.floor(bb[0]), math.floor(bb[2]) + 1):
            cells[(ci, (cj + 180) % 360 - 180)].append(i)
CIRCLE = Point(0, 0).buffer(RADIUS_M, quad_segs=64)


def ap_tr(i):
    a = AP[i]
    if a["tr"] is None:
        crs = f"+proj=aeqd +lat_0={a['lat']} +lon_0={a['lon']} +datum=WGS84 +units=m +no_defs"
        fwd = pyproj.Transformer.from_crs("EPSG:4326", crs, always_xy=True)
        inv = pyproj.Transformer.from_crs(crs, "EPSG:4326", always_xy=True)
        a["tr"] = (lambda c, t=fwd: np.column_stack(t.transform(c[:, 0], c[:, 1])),
                   lambda c, t=inv: np.column_stack(t.transform(c[:, 0], c[:, 1])))
    return a["tr"]


def candidates(b):
    seen = set()
    if b[2] - b[0] > 300:  # degenerate / antimeridian
        return []
    for ci in range(math.floor(b[1]), math.floor(b[3]) + 1):
        for cj in range(math.floor(b[0]), math.floor(b[2]) + 1):
            for i in cells.get((ci, cj), ()):
                if i in seen:
                    continue
                ab = AP[i]["bbox"]
                if ab[0] <= b[2] and b[0] <= ab[2] and ab[1] <= b[3] and b[1] <= ab[3]:
                    seen.add(i)
    return seen


# ---------------------------------------------------------------- helpers
def to_metric(g, lon0, lat0):
    kx, ky = m_per_deg(lat0)
    return shapely.transform(g, lambda c: np.column_stack(((c[:, 0] - lon0) * kx, (c[:, 1] - lat0) * ky)))


def from_metric(g, lon0, lat0):
    kx, ky = m_per_deg(lat0)
    return shapely.transform(g, lambda c: np.column_stack((c[:, 0] / kx + lon0, c[:, 1] / ky + lat0)))


def polys_only(g):
    if g.is_empty:
        return None
    if g.geom_type in ("Polygon", "MultiPolygon"):
        return g
    ps = [p for p in getattr(g, "geoms", []) if p.geom_type in ("Polygon", "MultiPolygon")]
    if not ps:
        return None
    return shapely.union_all(ps)


def lines_only(g):
    if g.is_empty:
        return None
    if g.geom_type in ("LineString", "MultiLineString"):
        return g
    ls = [p for p in getattr(g, "geoms", []) if p.geom_type in ("LineString", "MultiLineString")]
    return shapely.line_merge(shapely.union_all(ls)) if ls else None


def gj(g):
    """shapely geometry -> GeoJSON text (6 decimals)."""
    t = g.geom_type
    if t == "Point":
        return geom_json("Point", (g.x, g.y))
    if t == "LineString":
        return geom_json("LineString", list(g.coords))
    if t == "MultiLineString":
        return geom_json("MultiLineString", [list(x.coords) for x in g.geoms])
    if t == "Polygon":
        return geom_json("Polygon", [list(g.exterior.coords)] + [list(r.coords) for r in g.interiors])
    if t == "MultiPolygon":
        return geom_json("MultiPolygon", [[list(p.exterior.coords)] + [list(r.coords) for r in p.interiors] for p in g.geoms])
    raise ValueError(t)


def obb_long_side(metric):
    r = shapely.minimum_rotated_rectangle(metric)
    if r.geom_type != "Polygon":
        return 0.0
    c = list(r.exterior.coords)
    return max(math.dist(c[0], c[1]), math.dist(c[1], c[2]))


extras = collections.defaultdict(list)
woods = collections.defaultdict(list)
ex_counts = collections.Counter()
ex_skip = collections.Counter()
wd_counts = collections.Counter()
errors = collections.Counter()


def props_json(d, footprint=None):
    s = json.dumps(d, ensure_ascii=False, separators=(",", ":"))
    if footprint is not None:
        s = s[:-1] + ',"footprint":' + footprint + "}"
    return s


def base_props(kind, oid, tags):
    p = {"kind": kind, "osm_id": oid}
    h = parse_height(tags.get("height"))
    if h is not None:
        p["height_m"] = h
    if tags.get("name"):
        p["name"] = tags["name"]
    return p


def emit_extra_point(kind, oid, tags, lon, lat, footprint=None):
    extras[tile_key(lat, lon)].append(
        '{"type":"Feature","geometry":' + geom_json("Point", (lon, lat)) + ',"properties":' +
        props_json(base_props(kind, oid, tags), footprint) + "}")
    ex_counts[kind] += 1


def emit_extra_line(kind, oid, tags, g):
    b = g.bounds
    extras[tile_key((b[1] + b[3]) / 2, (b[0] + b[2]) / 2)].append(
        '{"type":"Feature","geometry":' + gj(g) + ',"properties":' + props_json(base_props(kind, oid, tags)) + "}")
    ex_counts[kind] += 1


def handle_extra_polygon(oid, tags, geom):
    try:
        _handle_extra_polygon(oid, tags, geom)
    except Exception as e:
        errors["extras_exception:" + type(e).__name__] += 1
        bad_extras.append(oid)


bad_extras = []


def _handle_extra_polygon(oid, tags, geom):
    kind, why = extras_kind(tags)
    if kind is None:
        ex_skip[why] += 1
        return
    if not geom.is_valid:
        geom = polys_only(shapely.make_valid(geom))
        if geom is None:
            errors["extras_invalid_polygon"] += 1
            return
    c = geom.centroid
    m = to_metric(geom, c.x, c.y)
    if kind.startswith("hangar") or kind.startswith("stadium"):
        kind, why = extras_kind(tags, obb_long_side(m))
    if kind in LINEAR_KINDS:  # area dam / bridge relation: outline as lines
        rings = [LineString(p.exterior.coords) for p in getattr(geom, "geoms", [geom])]
        emit_extra_line(kind, oid, tags, rings[0] if len(rings) == 1 else MultiLineString(rings))
        return
    s = m.simplify(EXTRAS_SIMPLIFY_M, preserve_topology=True)
    s = from_metric(s, c.x, c.y)
    if s.geom_type == "MultiPolygon" and len(s.geoms) == 1:
        s = s.geoms[0]
    emit_extra_point(kind, oid, tags, c.x, c.y, gj(s))


def handle_woods(oid, tags, kind, geom):
    try:
        _handle_woods(oid, tags, kind, geom)
    except Exception as e:  # never lose the whole run to one bad geometry
        errors["woods_exception:" + type(e).__name__] += 1


def _handle_woods(oid, tags, kind, geom):
    for i in candidates(geom.bounds):
        a = AP[i]
        fwd, inv = ap_tr(i)
        if kind == "tree":
            p = shapely.transform(geom, fwd)
            if p.x * p.x + p.y * p.y > RADIUS_M * RADIUS_M:
                continue
            out = geom
        else:
            part = shapely.clip_by_rect(geom, *a["bbox"]) if kind != "tree_row" else geom
            if part.is_empty:
                continue
            pm = shapely.transform(part, fwd)
            try:
                if not pm.intersects(CIRCLE):
                    continue
                ix = pm.intersection(CIRCLE)
            except shapely.errors.GEOSException:
                try:  # projection/clip can make a valid lon/lat ring self-touch: repair and retry
                    pm = shapely.make_valid(pm)
                    ix = pm.intersection(CIRCLE)
                    errors["woods_repaired_after_projection"] += 1
                except shapely.errors.GEOSException:
                    errors["woods_geos_error_skipped"] += 1
                    continue
            if kind == "tree_row":
                x = lines_only(ix)
            else:
                x = polys_only(ix)
            if x is None:
                continue
            x = x.simplify(WOODS_SIMPLIFY_M, preserve_topology=True)
            if x.is_empty:
                continue
            out = shapely.transform(x, inv)
            if kind != "tree_row":
                out = polys_only(out) if out.geom_type not in ("Polygon", "MultiPolygon") else out
                if out is None:
                    continue
                if out.geom_type == "MultiPolygon" and len(out.geoms) == 1:
                    out = out.geoms[0]
        p = {"kind": kind, "osm_id": oid}
        if tags.get("leaf_type"):
            p["leaf_type"] = tags["leaf_type"]
        woods[a["key"]].append('{"type":"Feature","geometry":' + gj(out) + ',"properties":' + props_json(p) + "}")
        wd_counts[kind] += 1


def way_coords(w):
    try:
        return [(n.lon, n.lat) for n in w.nodes]
    except osmium.InvalidLocationError:
        return None


# ---------------------------------------------------------------- main pass
if os.path.exists(NIDX):
    os.remove(NIDX)
wkbf = osmium.geom.WKBFactory()
fp = (osmium.FileProcessor(SRC)
      .with_locations("sparse_file_array," + NIDX)
      .with_areas()
      .with_filter(osmium.filter.EmptyTagFilter()))
n = 0
for o in fp:
    n += 1
    if n % 1000000 == 0:
        log(f"{n:,} objects, extras {sum(ex_counts.values()):,}, woods {sum(wd_counts.values()):,}")
    tags = dict(o.tags)
    if o.is_node():
        k, why = extras_kind(tags)
        if k:
            emit_extra_point(k, f"n{o.id}", tags, o.location.lon, o.location.lat)
        wk = woods_kind(tags)
        if wk == "tree":
            handle_woods(f"n{o.id}", tags, "tree", Point(o.location.lon, o.location.lat))
    elif o.is_way():
        k, why = extras_kind(tags)
        wk = woods_kind(tags)
        if not k and not wk:
            continue
        cs = way_coords(o)
        if cs is None or len(cs) < 2:
            errors["way_missing_nodes"] += 1
            continue
        closed = o.is_closed() and len(cs) >= 4
        oid = f"w{o.id}"
        if k in LINEAR_KINDS:
            emit_extra_line(k, oid, tags, LineString(cs))
        elif k:
            if closed:
                handle_extra_polygon(oid, tags, Polygon(cs))
            else:  # open way for an area-type object: centroid point only
                c = LineString(cs).centroid
                emit_extra_point(k, oid, tags, c.x, c.y)
                errors["extras_open_way_as_point"] += 1
        elif why != "no mapping":
            ex_skip[why] += 1
        if wk == "tree_row":
            handle_woods(oid, tags, wk, LineString(cs))
        elif wk in ("wood", "forest") and closed:
            g = Polygon(cs)
            if not g.is_valid:
                g = polys_only(shapely.make_valid(g))
            if g is not None:
                handle_woods(oid, tags, wk, g)
    elif o.is_area():
        if o.from_way():
            continue  # closed ways handled above from the way itself
        oid = f"r{o.orig_id()}"
        k, why = extras_kind(tags)
        wk = woods_kind(tags)
        if not k and not wk:
            if why != "no mapping":
                ex_skip[why] += 1
            continue
        try:
            g = swkb.loads(wkbf.create_multipolygon(o), hex=True)
        except Exception:
            errors["relation_area_build_failed"] += 1
            continue
        if k:
            handle_extra_polygon(oid, tags, g)
        if wk in ("wood", "forest"):
            if not g.is_valid:
                g = polys_only(shapely.make_valid(g))
            if g is not None:
                handle_woods(oid, tags, wk, g)
    elif o.is_relation():
        k, why = extras_kind(tags)
        if k and tags.get("type") != "multipolygon":
            errors["non_multipolygon_relation_skipped:" + k] += 1
log("pass done", n)

# ---------------------------------------------------------------- write files
HEAD = {"osm_date": OSM_DATE, "osm_source": OSM_SOURCE, "attribution": ATTRIBUTION, "licence": LICENCE}


def write_fc(path, extra_head, feats):
    head = dict(extra_head)
    head.update(HEAD)
    s = '{"type":"FeatureCollection",' + json.dumps(head, ensure_ascii=False, separators=(",", ":"))[1:-1] + \
        ',"features":[' + ",".join(feats) + "]}"
    raw = s.encode("utf-8")
    with open(path, "wb") as f:
        with gzip.GzipFile(filename="", mode="wb", fileobj=f, compresslevel=9, mtime=0) as gz:
            gz.write(raw)
    b = open(path, "rb").read()
    return len(b), hashlib.sha256(b).hexdigest()


os.makedirs(os.path.join(OUT, "extras"), exist_ok=True)
os.makedirs(os.path.join(OUT, "woods"), exist_ok=True)
tiles = []
for key in sorted(extras, key=lambda k: tuple(int(x) for x in k.split("_"))):
    feats = extras[key]
    kc = collections.Counter(json.loads(f)["properties"]["kind"] for f in feats) if False else None
    nb, sh = write_fc(os.path.join(OUT, "extras", key + ".json.gz"), {"tile": key}, feats)
    tiles.append({"key": key, "count": len(feats), "bytes": nb, "sha256": sh})
wfiles = []
for i, a in enumerate(AP):
    feats = woods.get(a["key"])
    if not feats:
        continue
    nb, sh = write_fc(os.path.join(OUT, "woods", a["key"] + ".json.gz"),
                      {"airport": a["key"], "center": [a["lon"], a["lat"]], "radius_m": RADIUS_M}, feats)
    wfiles.append({"key": a["key"], "count": len(feats), "bytes": nb, "sha256": sh})
json.dump({"extras_tiles": tiles, "woods_files": wfiles, "extras_counts": ex_counts, "extras_skipped": ex_skip,
           "woods_counts": wd_counts, "errors": errors, "extras_exception_ids": bad_extras[:200], "objects": n, "seconds": round(time.time() - t0)},
          open(os.path.join(OUT, "build_stats.json"), "w"), indent=1)
os.remove(NIDX)
log("tiles", len(tiles), "woods files", len(wfiles), dict(ex_counts), dict(wd_counts), dict(errors))
