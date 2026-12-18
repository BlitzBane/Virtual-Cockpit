"""Write extras/index.json and woods/index.json and pack the release zips (ZIP_STORED).

    s6_package.py OUT_DIR GROUND_INDEX.json RELEASE_DIR

Grouping (mirrors ground_<c>.zip of assets2-data):
  extras_lat_<b>.zip  : tiles whose lat floor is in [b, b+9], b a multiple of 10 (signed, e.g. extras_lat_-40.zip)
                        split into extras_lat_<b>_lon_<l>.zip (lon floor in [l, l+span-1]) if a band would exceed ZIP_MAX
  woods_<c>.zip       : airports whose key starts with character c (lower-case), split as woods_<c><d>.zip if needed
Paths inside the zips: extras/<key>.json.gz and woods/<KEY>.json.gz.
"""
import collections
import datetime
import gzip
import json
import os
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import ATTRIBUTION, LICENCE, OSM_DATE, OSM_SOURCE, RELEASE

OUT, GIDX, REL = sys.argv[1], sys.argv[2], sys.argv[3]
ZIP_MAX = 95_000_000  # stay well under GitHub's/the spec's 100 MB per file
os.makedirs(REL, exist_ok=True)
stats = json.load(open(os.path.join(OUT, "build_stats.json")))
now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def read_fc(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def write_zip(name, members):
    p = os.path.join(REL, name)
    with zipfile.ZipFile(p, "w", compression=zipfile.ZIP_STORED) as z:
        for arc, src in members:
            zi = zipfile.ZipInfo(arc, date_time=(1980, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_STORED
            zi.external_attr = 0o644 << 16
            with open(src, "rb") as f:
                z.writestr(zi, f.read())
    return os.path.getsize(p)


def size_of(items):
    return sum(i["bytes"] + 100 + 2 * len(i["arc"]) for i in items)


zips = []
# ---------------------------------------------------------------- extras
tiles = stats["extras_tiles"]
kind_totals = collections.Counter()
for t in tiles:
    fc = read_fc(os.path.join(OUT, "extras", t["key"] + ".json.gz"))
    c = collections.Counter(f["properties"]["kind"] for f in fc["features"])
    t["counts"] = dict(sorted(c.items()))
    kind_totals.update(c)
    t["file"] = "extras/" + t["key"] + ".json.gz"
    t["arc"] = t["file"]


def split_extras(items, name, lon_lo, span):
    if size_of(items) <= ZIP_MAX or span <= 1:
        return [(name, items)]
    out = []
    sub = span // 2 if span > 1 else 1
    for l in range(lon_lo, lon_lo + span, sub):
        part = [t for t in items if l <= int(t["key"].split("_")[1]) < l + sub]
        if part:
            out += split_extras(part, f"{name.split('_lon_')[0]}_lon_{l}", l, sub)
    return out


bands = collections.defaultdict(list)
for t in tiles:
    la = int(t["key"].split("_")[0])
    bands[(la // 10) * 10].append(t)
for b in sorted(bands):
    for name, items in split_extras(bands[b], f"extras_lat_{b}", -180, 360):
        zname = name + ".zip"
        for t in items:
            t["zip"] = zname
        sz = write_zip(zname, [(t["arc"], os.path.join(OUT, t["file"])) for t in items])
        zips.append({"name": zname, "bytes": sz, "files": len(items)})
for t in tiles:
    del t["arc"]
ex_index = {"version": 1, "generated_utc": now, "osm_date": OSM_DATE, "osm_source": OSM_SOURCE,
            "attribution": ATTRIBUTION, "licence": LICENCE, "release": RELEASE,
            "key_rule": "<floor(lat)>_<floor(lon)> of the feature's anchor, signed, no zero padding (12_80, -34_151). "
                        "Anchor = the Point geometry (polygon centroid) or, for line features, the centre of the line's bounding box.",
            "features": sum(t["count"] for t in tiles), "kinds": dict(sorted(kind_totals.items())), "tiles": tiles}
json.dump(ex_index, open(os.path.join(OUT, "extras", "index.json"), "w"), ensure_ascii=False, separators=(",", ":"))

# ---------------------------------------------------------------- woods
gidx = json.load(open(GIDX))
wf = {w["key"]: w for w in stats["woods_files"]}
airports = []
wtotals = collections.Counter()
for a in gidx["airports"]:
    e = {"icao": a["icao"], "key_source": a.get("key_source"), "ident": a.get("ident"), "name": a.get("name"),
         "type": a.get("type"), "lat": a["lat"], "lon": a["lon"], "radius_m": 10000}
    w = wf.get(a["icao"])
    if w:
        fc = read_fc(os.path.join(OUT, "woods", a["icao"] + ".json.gz"))
        c = collections.Counter(f["properties"]["kind"] for f in fc["features"])
        wtotals.update(c)
        xs, ys = [], []

        def walk(cc):
            if isinstance(cc[0], (int, float)):
                xs.append(cc[0]); ys.append(cc[1])
            else:
                for q in cc:
                    walk(q)
        for f in fc["features"]:
            walk(f["geometry"]["coordinates"])
        e.update({"features": w["count"], "counts": dict(sorted(c.items())),
                  "bbox": [min(xs), min(ys), max(xs), max(ys)], "bytes": w["bytes"], "sha256": w["sha256"],
                  "file": "woods/" + a["icao"] + ".json.gz"})
    else:
        e.update({"features": 0, "counts": {}, "bbox": None, "bytes": 0, "sha256": None, "file": None})
    e["zip"] = None
    e["osm_date"] = OSM_DATE
    airports.append(e)

groups = collections.defaultdict(list)
for e in airports:
    if e["file"]:
        e["arc"] = e["file"]
        groups[e["icao"][0].lower()].append(e)


def split_woods(items, prefix):
    if size_of(items) <= ZIP_MAX:
        return [(prefix, items)]
    sub = collections.defaultdict(list)
    for e in items:
        sub[prefix + e["icao"][len(prefix)].lower()].append(e)
    out = []
    for k in sorted(sub):
        out += split_woods(sub[k], k)
    return out


for c in sorted(groups):
    for pre, items in split_woods(groups[c], c):
        zname = f"woods_{pre}.zip"
        for e in items:
            e["zip"] = zname
        sz = write_zip(zname, [(e["arc"], os.path.join(OUT, e["file"])) for e in items])
        zips.append({"name": zname, "bytes": sz, "files": len(items)})
for e in airports:
    e.pop("arc", None)
wd_index = {"version": 1, "generated_utc": now, "osm_date": OSM_DATE, "osm_source": OSM_SOURCE,
            "attribution": ATTRIBUTION, "licence": LICENCE, "release": RELEASE,
            "key_rule": gidx.get("key_rule"), "airport_source": "data/ground/index.json (assets2 8a, branch grok/assets2)",
            "radius_m": 10000, "simplify_m": 5,
            "empty_rule": "airports with no woods within 10 km have features 0, file null and no .json.gz (as in the ground index)",
            "features": sum(e["features"] for e in airports), "kinds": dict(sorted(wtotals.items())),
            "airports": airports}
json.dump(wd_index, open(os.path.join(OUT, "woods", "index.json"), "w"), ensure_ascii=False, separators=(",", ":"))

for src, dst in ((os.path.join(OUT, "extras", "index.json"), "extras_index.json"),
                 (os.path.join(OUT, "woods", "index.json"), "woods_index.json")):
    with open(src, "rb") as f, open(os.path.join(REL, dst), "wb") as g:
        g.write(f.read())
json.dump(zips, open(os.path.join(OUT, "zips.json"), "w"), indent=1)
tot = sum(z["bytes"] for z in zips)
print(f"zips {len(zips)} total {tot / 1e6:.1f} MB, largest {max(z['bytes'] for z in zips) / 1e6:.1f} MB")
print("extras", ex_index["features"], dict(kind_totals))
print("woods", wd_index["features"], dict(wtotals), "airports with woods", len(wf))
