#!/usr/bin/env python3
"""8b: cleaned OurAirports runways.csv.

Input : WORK/in/runways.csv, WORK/in/airports.csv (fetched by s8a_01_scope.py, provenance in .meta.json)
        WORK/out/ground/<C>/<KEY>.geojson.gz (8a output: OSM runway lines per scope airport)
Output: REPO/data/ourairports_clean/runways.csv      same columns as OurAirports, cleaned
        REPO/data/ourairports_clean/changes.csv      row,field,old,new,reason   (row = OurAirports runway id)
        REPO/data/ourairports_clean/unresolved.csv   id,airport_ident,le_ident,he_ident,issue (left unchanged)

Rules, applied in this order (all thresholds documented in README):
 1. Duplicates: rows with the same airport_ident and the same unordered pair of normalised idents
    (leading zeros stripped, upper-case) are duplicates; keep the row with the most non-empty
    fields (ties: lowest id) and drop the rest (field "_row", new "deleted").
 2. Threshold coordinates swapped: if both thresholds are present (>= 300 m apart) and the le ident
    agrees with the bearing he->le rather than le->he, swap le/he lat, lon and elevation.
 3. Missing threshold coordinates (either end) are filled from the OSM aeroway=runway LineString
    of the same airport whose ref matches both idents; line endpoints are assigned by bearing.
 4. Headings: when both thresholds exist, a missing heading or one more than 10 deg off the
    computed great-circle bearing is replaced by the computed true bearing (1 decimal).
    Without coordinates, a heading that disagrees with its ident (> 25 deg, both magnetic WMM and
    true checked) but whose reciprocal agrees is replaced by the reciprocal.
 Ident/heading agreement: ident number n*10 vs heading, accepted if within 25 deg of either the
 true heading or the magnetic heading (true minus WMM declination at the threshold).
"""
import csv
import glob
import gzip
import json
import math
import os
import re
from collections import defaultdict

from pygeomag import GeoMag

from common import WORK, REPO, get_logger, utcnow

log = get_logger("s8b_runways_clean")
GM = GeoMag()
DECIMAL_YEAR = 2026.96
TOL_IDENT = 25.0
TOL_HEADING = 10.0
MIN_LEN_M = 300.0


def num(ident):
    m = re.match(r"^0*(\d{1,2})", (ident or "").strip())
    if not m:
        return None
    n = int(m.group(1))
    return n if 1 <= n <= 36 else None


def norm(ident):
    s = (ident or "").strip().upper()
    m = re.match(r"^0*(\d{1,2})(.*)$", s)
    return (str(int(m.group(1))) + m.group(2)) if m else s


def f(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return None


def cdiff(a, b):
    return abs((a - b + 180.0) % 360.0 - 180.0)


def bearing(lat1, lon1, lat2, lon2):
    p1, p2, dl = math.radians(lat1), math.radians(lat2), math.radians(lon2 - lon1)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return (math.degrees(math.atan2(y, x)) + 360.0) % 360.0


def dist(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    a = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2
    return 6371008.8 * 2 * math.asin(math.sqrt(a))


def decl(lat, lon):
    try:
        return GM.calculate(glat=lat, glon=lon, alt=0, time=DECIMAL_YEAR).d
    except Exception:
        return 0.0


def ident_ok(ident, hdg_true, lat, lon):
    n = num(ident)
    if n is None or hdg_true is None:
        return None
    ref = (n * 10) % 360
    mag = (hdg_true - decl(lat, lon)) % 360 if lat is not None else hdg_true
    return cdiff(ref, hdg_true) <= TOL_IDENT or cdiff(ref, mag) <= TOL_IDENT


def osm_runways():
    """airport ident -> list of (ref set, coords list, osm id) from the 8a per-airport files."""
    scope = {a["key"]: a["ident"] for a in json.load(open(os.path.join(WORK, "out", "scope.json")))}
    out = defaultdict(list)
    for p in glob.glob(os.path.join(WORK, "out", "ground", "*", "*.geojson.gz")):
        fc = json.loads(gzip.decompress(open(p, "rb").read()))
        ident = scope.get(fc["icao"])
        for ft in fc["features"]:
            pr = ft["properties"]
            if pr.get("aeroway") != "runway" or ft["geometry"]["type"] != "LineString" or not pr.get("ref"):
                continue
            refs = frozenset(norm(x) for x in re.split(r"[/\-;]", pr["ref"]) if x.strip())
            out[ident].append((refs, ft["geometry"]["coordinates"], pr["id"]))
    return out


def main():
    src = os.path.join(WORK, "in", "runways.csv")
    meta = json.load(open(src + ".meta.json"))
    log.info("input runways.csv fetched %s last-modified %s sha256 %s; WMM decimal year %.2f",
             meta["fetched_utc"], meta["last_modified"], meta["sha256"], DECIMAL_YEAR)
    rd = csv.DictReader(open(src, encoding="utf-8"))
    cols = rd.fieldnames
    rows = list(rd)
    changes, unresolved = [], []

    def chg(r, field, new, reason):
        old = r.get(field, "") if field != "_row" else "present"
        changes.append({"row": r["id"], "field": field, "old": old, "new": new, "reason": reason})
        if field != "_row":
            r[field] = new

    # 1 duplicates
    groups = defaultdict(list)
    for r in rows:
        groups[(r["airport_ident"], frozenset([norm(r["le_ident"]), norm(r["he_ident"])]))].append(r)
    keep = []
    for k, g in groups.items():
        g.sort(key=lambda r: (-sum(1 for c in cols if (r[c] or "").strip()), int(r["id"])))
        keep.append(g[0])
        for d in g[1:]:
            chg(d, "_row", "deleted", f"duplicate of id {g[0]['id']} (same airport and runway idents)")
    keep_ids = {r["id"] for r in keep}
    rows = [r for r in rows if r["id"] in keep_ids]
    osm = osm_runways()
    log.info("OSM runway lines available for %d airports", len(osm))

    for r in rows:
        la1, lo1, la2, lo2 = (f(r["le_latitude_deg"]), f(r["le_longitude_deg"]),
                              f(r["he_latitude_deg"]), f(r["he_longitude_deg"]))
        have = None not in (la1, lo1, la2, lo2)
        # 2 swapped coordinates
        if have and dist(la1, lo1, la2, lo2) >= MIN_LEN_M:
            b = bearing(la1, lo1, la2, lo2)
            fwd, rev = ident_ok(r["le_ident"], b, la1, lo1), ident_ok(r["le_ident"], (b + 180) % 360, la1, lo1)
            if fwd is False and rev:
                for a in ("latitude_deg", "longitude_deg", "elevation_ft"):
                    lev, hev = r["le_" + a], r["he_" + a]
                    chg(r, "le_" + a, hev, "le/he thresholds swapped (le ident matches bearing he->le)")
                    chg(r, "he_" + a, lev, "le/he thresholds swapped (le ident matches bearing he->le)")
                la1, lo1, la2, lo2 = la2, lo2, la1, lo1
        # 3 fill from OSM
        if not have and num(r["le_ident"]) is not None and r["airport_ident"] in osm:
            want = frozenset([norm(r["le_ident"]), norm(r["he_ident"])])
            cands = [c for c in osm[r["airport_ident"]] if c[0] == want]
            if len(cands) == 1:
                refs, coords, oid = cands[0]
                (x1, y1), (x2, y2) = coords[0], coords[-1]
                b = bearing(y1, x1, y2, x2)
                if dist(y1, x1, y2, x2) >= MIN_LEN_M:
                    if ident_ok(r["le_ident"], b, y1, x1):
                        le, he = (y1, x1), (y2, x2)
                    elif ident_ok(r["le_ident"], (b + 180) % 360, y1, x1):
                        le, he = (y2, x2), (y1, x1)
                    else:
                        le = he = None
                        unresolved.append({"id": r["id"], "airport_ident": r["airport_ident"], "le_ident": r["le_ident"],
                                           "he_ident": r["he_ident"], "issue": f"OSM runway {oid} direction does not match idents"})
                    if le:
                        why = f"filled from OSM aeroway=runway {oid} endpoint"
                        if la1 is None or lo1 is None:
                            chg(r, "le_latitude_deg", f"{le[0]:.6f}", why)
                            chg(r, "le_longitude_deg", f"{le[1]:.6f}", why)
                        if la2 is None or lo2 is None:
                            chg(r, "he_latitude_deg", f"{he[0]:.6f}", why)
                            chg(r, "he_longitude_deg", f"{he[1]:.6f}", why)
                        la1, lo1, la2, lo2 = (f(r["le_latitude_deg"]), f(r["le_longitude_deg"]),
                                              f(r["he_latitude_deg"]), f(r["he_longitude_deg"]))
                        have = True
        # 4 headings
        if have and dist(la1, lo1, la2, lo2) >= MIN_LEN_M:
            b = bearing(la1, lo1, la2, lo2)
            for end, want in (("le", b), ("he", bearing(la2, lo2, la1, lo1))):
                h = f(r[end + "_heading_degT"])
                lat_e, lon_e = (la1, lo1) if end == "le" else (la2, lo2)
                agrees = ident_ok(r[end + "_ident"], want, lat_e, lon_e)  # None = ident not numeric
                if h is None:
                    if agrees is not False:
                        chg(r, end + "_heading_degT", f"{want:.1f}", "heading missing; computed from threshold coordinates")
                elif cdiff(h, want) > TOL_HEADING:
                    if agrees is not False:
                        chg(r, end + "_heading_degT", f"{want:.1f}",
                            f"heading {cdiff(h, want):.0f} deg off the bearing between thresholds (bearing agrees with ident)")
                    # else: the coordinates disagree with the ident; left unchanged, reported below
            for end in ("le", "he"):
                ok = ident_ok(r[end + "_ident"], f(r[end + "_heading_degT"]), la1, lo1)
                if ok is False:
                    unresolved.append({"id": r["id"], "airport_ident": r["airport_ident"], "le_ident": r["le_ident"],
                                       "he_ident": r["he_ident"], "issue": f"{end} ident disagrees with threshold bearing"})
        else:
            lat0, lon0 = la1 if la1 is not None else la2, lo1 if lo1 is not None else lo2
            for end in ("le", "he"):
                h = f(r[end + "_heading_degT"])
                ok = ident_ok(r[end + "_ident"], h, lat0, lon0)
                if ok is False:
                    if ident_ok(r[end + "_ident"], (h + 180) % 360, lat0, lon0):
                        chg(r, end + "_heading_degT", f"{(h + 180) % 360:.1f}",
                            "heading is the reciprocal of the runway ident; reversed")
                    else:
                        unresolved.append({"id": r["id"], "airport_ident": r["airport_ident"], "le_ident": r["le_ident"],
                                           "he_ident": r["he_ident"], "issue": f"{end} heading {h} disagrees with ident"})
    od = os.path.join(REPO, "data", "ourairports_clean")
    os.makedirs(od, exist_ok=True)
    with open(os.path.join(od, "runways.csv"), "w", newline="", encoding="utf-8") as fo:
        w = csv.DictWriter(fo, fieldnames=cols, quoting=csv.QUOTE_MINIMAL)
        w.writeheader()
        w.writerows(rows)
    with open(os.path.join(od, "changes.csv"), "w", newline="", encoding="utf-8") as fo:
        w = csv.DictWriter(fo, fieldnames=["row", "field", "old", "new", "reason"])
        w.writeheader()
        w.writerows(changes)
    with open(os.path.join(od, "unresolved.csv"), "w", newline="", encoding="utf-8") as fo:
        w = csv.DictWriter(fo, fieldnames=["id", "airport_ident", "le_ident", "he_ident", "issue"])
        w.writeheader()
        w.writerows(unresolved)
    by = defaultdict(int)
    for c in changes:
        by[c["reason"].split(";")[0].split(" (")[0][:40]] += 1
    log.info("rows out %d, changes %d, unresolved %d, finished %s", len(rows), len(changes), len(unresolved), utcnow())
    for k, v in sorted(by.items(), key=lambda x: -x[1])[:15]:
        log.info("  %6d %s", v, k)


if __name__ == "__main__":
    main()
