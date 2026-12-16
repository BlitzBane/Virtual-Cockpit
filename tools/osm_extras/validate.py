#!/usr/bin/env python3
"""Validator for the OSM scenery extras. Exit code 1 on any failure.

    python3 tools/osm_extras/validate.py OUT_DIR [--release RELEASE_DIR] [--ground GROUND_INDEX.json] [--report FILE]

OUT_DIR holds extras/ and woods/ (tiles + index.json). RELEASE_DIR holds the zips and *_index.json.
Checks: every file parses (gzip + GeoJSON FeatureCollection), osm_date present, tile key vs feature
anchor coordinates, kinds/ids/geometry types, <= 6 decimals, woods within 10 km of the airport,
bytes/sha256/count/counts vs the indexes, zips stored (no compression) and < 100 MB, every file in
exactly one zip with identical bytes. Prints counts per kind, sizes and the VOMM/KJFK/EGLL spot check.
Needs only the Python standard library.
"""
import argparse
import collections
import gzip
import hashlib
import json
import math
import os
import re
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import EXTRAS_KINDS, LINEAR_KINDS, WOODS_KINDS, m_per_deg  # noqa: E402

ap = argparse.ArgumentParser()
ap.add_argument("out")
ap.add_argument("--release")
ap.add_argument("--ground")
ap.add_argument("--report")
args = ap.parse_args()

fails = []
checks = collections.Counter()
lines = []


def say(*a):
    s = " ".join(str(x) for x in a)
    print(s)
    lines.append(s)


def fail(msg):
    if len(fails) < 200:
        say("FAIL:", msg)
    fails.append(msg)


def ok(name, cond, msg):
    checks[name] += 1
    if not cond:
        fail(msg)
    return cond


KEY_RE = re.compile(r"^(-?\d+)_(-?\d+)$")
ID_RE = re.compile(r"^[nwr][1-9]\d*$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def walk(c, out):
    if isinstance(c, (int, float)):
        raise ValueError("bare number")
    if len(c) and isinstance(c[0], (int, float)):
        out.append(c)
    else:
        for q in c:
            walk(q, out)
    return out


def coords_ok(pts):
    for p in pts:
        if len(p) != 2 or not all(isinstance(v, (int, float)) and math.isfinite(v) for v in p):
            return False
        if not (-180 <= p[0] <= 180 and -90 <= p[1] <= 90):
            return False
        if any(abs(v * 1e6 - round(v * 1e6)) > 1e-3 for v in p):
            return False
    return True


def rings_ok(gtype, coords):
    polys = [coords] if gtype == "Polygon" else coords
    for poly in polys:
        for ring in poly:
            if len(ring) < 4 or ring[0] != ring[-1]:
                return False
    return True


def hav(lat1, lon1, lat2, lon2):
    r = 6371008.8
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    return 2 * r * math.asin(min(1, math.sqrt(a)))


def load(path):
    raw = open(path, "rb").read()
    return raw, json.loads(gzip.decompress(raw).decode("utf-8"))


def ell_dist(lat0, lon0, lat, lon):
    """Distance in metres on the WGS84 ellipsoid via local metres-per-degree (exact to ~0.01 % within 10 km)."""
    kx, ky = m_per_deg((lat0 + lat) / 2)
    return math.hypot((lon - lon0) * kx, (lat - lat0) * ky)


def floor_key(lat, lon):
    return f"{min(89, max(-90, math.floor(lat)))}_{min(179, max(-180, math.floor(lon)))}"


# ---------------------------------------------------------------- extras
ex_dir = os.path.join(args.out, "extras")
exi = json.load(open(os.path.join(ex_dir, "index.json")))
osm_date = exi.get("osm_date")
ok("index", DATE_RE.match(osm_date or ""), "extras index osm_date missing")
ok("index", floor_key(12.9, 80.1) == "12_80" and floor_key(-33.9, 151.2) == "-34_151", "key rule examples")
listed = set()
kind_tot = collections.Counter()
ids = set()
ex_bytes = 0
for t in exi["tiles"]:
    k = t["key"]
    m = KEY_RE.match(k)
    if not ok("tile_key_format", m and str(int(m.group(1))) == m.group(1) and str(int(m.group(2))) == m.group(2)
              and -90 <= int(m.group(1)) <= 89 and -180 <= int(m.group(2)) <= 179, f"bad tile key {k}"):
        continue
    p = os.path.join(ex_dir, k + ".json.gz")
    listed.add(k + ".json.gz")
    if not ok("tile_exists", os.path.exists(p), f"missing tile file {k}"):
        continue
    raw, fc = load(p)
    ex_bytes += len(raw)
    ok("tile_bytes", len(raw) == t["bytes"], f"{k} bytes {len(raw)} != index {t['bytes']}")
    ok("tile_sha256", hashlib.sha256(raw).hexdigest() == t["sha256"], f"{k} sha256 mismatch")
    ok("tile_fc", fc.get("type") == "FeatureCollection" and fc.get("osm_date") == osm_date and fc.get("tile") == k,
       f"{k} header (type/osm_date/tile)")
    feats = fc.get("features", [])
    ok("tile_not_empty", len(feats) > 0, f"{k} empty tile")
    ok("tile_count", len(feats) == t["count"], f"{k} count {len(feats)} != {t['count']}")
    c = collections.Counter()
    for f in feats:
        pr, g = f.get("properties", {}), f.get("geometry", {})
        kind = pr.get("kind")
        c[kind] += 1
        checks["feature"] += 1
        if not (kind in EXTRAS_KINDS and ID_RE.match(str(pr.get("osm_id", "")))):
            fail(f"{k} bad kind/osm_id {kind} {pr.get('osm_id')}")
            continue
        if pr["osm_id"] in ids:
            fail(f"{k} duplicate osm_id {pr['osm_id']}")
        ids.add(pr["osm_id"])
        if "height_m" in pr and not (isinstance(pr["height_m"], (int, float)) and 0 < pr["height_m"] < 1000):
            fail(f"{k} bad height_m {pr['osm_id']}")
        if "name" in pr and not isinstance(pr["name"], str):
            fail(f"{k} bad name {pr['osm_id']}")
        gt = g.get("type")
        try:
            pts = walk(g["coordinates"], [])
        except Exception:
            fail(f"{k} bad coordinates {pr['osm_id']}")
            continue
        if not coords_ok(pts):
            fail(f"{k} coordinates out of range or > 6 decimals {pr['osm_id']}")
            continue
        if kind in LINEAR_KINDS and not (gt == "Point" and pr["osm_id"].startswith("n")):
            if gt not in ("LineString", "MultiLineString") or len(pts) < 2:
                fail(f"{k} {kind} must be a line {pr['osm_id']}")
                continue
            xs, ys = [q[0] for q in pts], [q[1] for q in pts]
            anchor = ((min(ys) + max(ys)) / 2, (min(xs) + max(xs)) / 2)
        else:
            if gt != "Point":
                fail(f"{k} {kind} must be a Point {pr['osm_id']}")
                continue
            anchor = (g["coordinates"][1], g["coordinates"][0])
            fp = pr.get("footprint")
            if fp is not None:
                checks["footprint"] += 1
                fpts = walk(fp.get("coordinates", []), [])
                if fp.get("type") not in ("Polygon", "MultiPolygon") or not coords_ok(fpts) or not rings_ok(fp["type"], fp["coordinates"]):
                    fail(f"{k} bad footprint {pr['osm_id']}")
                else:
                    xs, ys = [q[0] for q in fpts], [q[1] for q in fpts]
                    if not (min(xs) - 1e-5 <= anchor[1] <= max(xs) + 1e-5 and min(ys) - 1e-5 <= anchor[0] <= max(ys) + 1e-5):
                        fail(f"{k} centroid outside footprint bbox {pr['osm_id']}")
        if floor_key(*anchor) != k:
            fail(f"{k} feature {pr['osm_id']} anchor {anchor} belongs to tile {floor_key(*anchor)}")
        checks["tile_key_vs_coords"] += 1
    ok("tile_counts", dict(c) == t.get("counts", dict(c)), f"{k} counts per kind differ from index")
    kind_tot.update(c)
extra_files = set(f for f in os.listdir(ex_dir) if f.endswith(".json.gz")) - listed
ok("no_unlisted_tiles", not extra_files, f"unlisted tile files: {sorted(extra_files)[:5]}")
ok("extras_kinds_total", dict(kind_tot) == exi.get("kinds"), "extras index kinds total mismatch")

# ---------------------------------------------------------------- woods
wd_dir = os.path.join(args.out, "woods")
wdi = json.load(open(os.path.join(wd_dir, "index.json")))
ok("index", wdi.get("osm_date") == osm_date, "woods osm_date differs from extras")
if args.ground:
    g_keys = [a["icao"] for a in json.load(open(args.ground))["airports"]]
    ok("woods_airports", [a["icao"] for a in wdi["airports"]] == g_keys, "woods index airports != ground index airports")
wkind = collections.Counter()
wlisted = set()
wd_bytes = 0
w_by_key = {}
for a in wdi["airports"]:
    key = a["icao"]
    w_by_key[key] = a
    if a["file"] is None:
        ok("woods_empty_rule", a["features"] == 0 and not os.path.exists(os.path.join(wd_dir, key + ".json.gz")),
           f"{key} file null but features {a['features']} or file present")
        continue
    ok("woods_path", a["file"] == f"woods/{key}.json.gz", f"{key} file path {a['file']}")
    p = os.path.join(args.out, a["file"])
    wlisted.add(key + ".json.gz")
    if not ok("woods_exists", os.path.exists(p), f"missing woods file {key}"):
        continue
    raw, fc = load(p)
    wd_bytes += len(raw)
    ok("woods_bytes", len(raw) == a["bytes"], f"{key} bytes")
    ok("woods_sha256", hashlib.sha256(raw).hexdigest() == a["sha256"], f"{key} sha256")
    ok("woods_fc", fc.get("type") == "FeatureCollection" and fc.get("osm_date") == osm_date and fc.get("airport") == key,
       f"{key} header")
    feats = fc.get("features", [])
    ok("woods_count", len(feats) == a["features"] and len(feats) > 0, f"{key} count")
    c = collections.Counter()
    lat0, lon0 = a["lat"], a["lon"]
    worst = 0.0
    for f in feats:
        pr, g = f["properties"], f["geometry"]
        kind = pr.get("kind")
        c[kind] += 1
        checks["woods_feature"] += 1
        if kind not in WOODS_KINDS or not ID_RE.match(str(pr.get("osm_id", ""))):
            fail(f"{key} bad woods kind/id {kind}")
            continue
        want = {"tree": ("Point",), "tree_row": ("LineString", "MultiLineString")}.get(kind, ("Polygon", "MultiPolygon"))
        if g.get("type") not in want:
            fail(f"{key} {kind} geometry {g.get('type')}")
            continue
        pts = walk(g["coordinates"], []) if g["type"] != "Point" else [g["coordinates"]]
        if not coords_ok(pts) or (g["type"] in ("Polygon", "MultiPolygon") and not rings_ok(g["type"], g["coordinates"])):
            fail(f"{key} bad woods coordinates {pr['osm_id']}")
            continue
        for q in pts:
            worst = max(worst, ell_dist(lat0, lon0, q[1], q[0]))
    ok("woods_within_10km", worst <= 10000 + 10, f"{key} feature {worst:.1f} m from the airport (> 10 km + 10 m)")
    ok("woods_counts", dict(c) == a["counts"], f"{key} counts per kind")
    wkind.update(c)
extra_w = set(f for f in os.listdir(wd_dir) if f.endswith(".json.gz")) - wlisted
ok("no_unlisted_woods", not extra_w, f"unlisted woods files {sorted(extra_w)[:5]}")
ok("woods_kinds_total", dict(wkind) == wdi.get("kinds"), "woods index kinds total mismatch")

# ---------------------------------------------------------------- release zips
zip_info = []
if args.release:
    want = {}
    for t in exi["tiles"]:
        want[t["file"]] = (t["zip"], t["sha256"])
    for a in wdi["airports"]:
        if a["file"]:
            want[a["file"]] = (a["zip"], a["sha256"])
    seen = collections.Counter()
    for zn in sorted(os.listdir(args.release)):
        if not zn.endswith(".zip"):
            continue
        zp = os.path.join(args.release, zn)
        sz = os.path.getsize(zp)
        zip_info.append((zn, sz))
        ok("zip_under_100MB", sz < 100_000_000, f"{zn} is {sz} bytes (>= 100 MB)")
        with zipfile.ZipFile(zp) as z:
            for zi in z.infolist():
                checks["zip_member"] += 1
                ok("zip_stored", zi.compress_type == zipfile.ZIP_STORED, f"{zn}:{zi.filename} not stored")
                w = want.get(zi.filename)
                if not ok("zip_member_listed", w is not None and w[0] == zn, f"{zn}:{zi.filename} not expected in this zip"):
                    continue
                seen[zi.filename] += 1
                ok("zip_member_sha", hashlib.sha256(z.read(zi)).hexdigest() == w[1], f"{zn}:{zi.filename} bytes differ")
    missing = [f for f in want if seen[f] != 1]
    ok("every_file_in_one_zip", not missing, f"{len(missing)} files not in exactly one zip, e.g. {missing[:3]}")
    for src, dst in (("extras/index.json", "extras_index.json"), ("woods/index.json", "woods_index.json")):
        a_ = open(os.path.join(args.out, src), "rb").read()
        b_ = open(os.path.join(args.release, dst), "rb").read() if os.path.exists(os.path.join(args.release, dst)) else b""
        ok("release_index", a_ == b_, f"release {dst} differs from {src}")

# ---------------------------------------------------------------- report
say(f"osm_date {osm_date}")
say(f"extras: {len(exi['tiles'])} tiles, {sum(kind_tot.values())} features, {ex_bytes / 1e6:.1f} MB of .json.gz")
for k, v in sorted(kind_tot.items()):
    say(f"  {k}: {v}")
say(f"woods: {len(wlisted)} airport files of {len(wdi['airports'])} airports, {sum(wkind.values())} features, {wd_bytes / 1e6:.1f} MB")
for k, v in sorted(wkind.items()):
    say(f"  {k}: {v}")
if zip_info:
    say(f"zips: {len(zip_info)}, total {sum(s for _, s in zip_info) / 1e6:.1f} MB, largest {max(zip_info, key=lambda x: x[1])}")
say("spot check (woods = woods/<KEY>.json.gz; extras = extras features whose anchor is within 10 km of the airport):")
for key in ("VOMM", "KJFK", "EGLL"):
    a = w_by_key.get(key)
    if not ok("spot_check_present", a is not None, f"{key} missing from woods index"):
        continue
    lat0, lon0 = a["lat"], a["lon"]
    ec = collections.Counter()
    for dk in {floor_key(lat0 + dy, lon0 + dx) for dy in (-0.1, 0, 0.1) for dx in (-0.15, 0, 0.15)}:
        p = os.path.join(ex_dir, dk + ".json.gz")
        if not os.path.exists(p):
            continue
        for f in load(p)[1]["features"]:
            g = f["geometry"]
            pts = [g["coordinates"]] if g["type"] == "Point" else walk(g["coordinates"], [])
            if min(hav(lat0, lon0, q[1], q[0]) for q in pts) <= 10000:
                ec[f["properties"]["kind"]] += 1
    say(f"  {key}: woods {a['features']} {json.dumps(a['counts'])}; extras {sum(ec.values())} {json.dumps(dict(sorted(ec.items())))}")
say(f"checks: {sum(checks.values())} ({len(checks)} kinds), failures: {len(fails)}")
say("RESULT:", "PASS" if not fails else "FAIL")
if args.report:
    open(args.report, "w").write("\n".join(lines) + "\n")
sys.exit(1 if fails else 0)
