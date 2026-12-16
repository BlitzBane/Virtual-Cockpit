"""Post-pass over the extras tiles written by s5_build.py (cheap, ~2 min):
  - re-tile every feature from its *rounded* (6-decimal) anchor, so a point at 9.9999997 that was
    written as 10 lands in tile 10_x (the validator checks tile keys against the written coordinates)
  - drop height_m values that rounded to 0
Rewrites all tiles and updates the extras_tiles list in build_stats.json.

    s5b_fix_tiles.py OUT_DIR
"""
import collections
import gzip
import hashlib
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import LINEAR_KINDS, tile_key  # noqa: E402

OUT = sys.argv[1]
ex = os.path.join(OUT, "extras")
stats_p = os.path.join(OUT, "build_stats.json")
stats = json.load(open(stats_p))
head = None
feats = collections.defaultdict(list)
moved = dropped_h = 0


def walk(c, out):
    if isinstance(c[0], (int, float)):
        out.append(c)
    else:
        for q in c:
            walk(q, out)
    return out


for t in stats["extras_tiles"]:
    with gzip.open(os.path.join(ex, t["key"] + ".json.gz"), "rt", encoding="utf-8") as f:
        fc = json.load(f)
    if head is None:
        head = {k: v for k, v in fc.items() if k not in ("type", "features", "tile")}
    for ft in fc["features"]:
        p, g = ft["properties"], ft["geometry"]
        if "height_m" in p and not p["height_m"] > 0:
            del p["height_m"]
            dropped_h += 1
        if g["type"] == "Point":
            lon, lat = g["coordinates"]
        else:
            pts = walk(g["coordinates"], [])
            xs, ys = [q[0] for q in pts], [q[1] for q in pts]
            lon, lat = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
        k = tile_key(lat, lon)
        if k != t["key"]:
            moved += 1
        feats[k].append(ft)
for fn in os.listdir(ex):
    if fn.endswith(".json.gz"):
        os.remove(os.path.join(ex, fn))
tiles = []
for k in sorted(feats, key=lambda s: tuple(int(x) for x in s.split("_"))):
    h = {"tile": k}
    h.update(head)
    s = '{"type":"FeatureCollection",' + json.dumps(h, ensure_ascii=False, separators=(",", ":"))[1:-1] + \
        ',"features":' + json.dumps(feats[k], ensure_ascii=False, separators=(",", ":")) + "}"
    p = os.path.join(ex, k + ".json.gz")
    with open(p, "wb") as f:
        with gzip.GzipFile(filename="", mode="wb", fileobj=f, compresslevel=9, mtime=0) as gz:
            gz.write(s.encode("utf-8"))
    b = open(p, "rb").read()
    tiles.append({"key": k, "count": len(feats[k]), "bytes": len(b), "sha256": hashlib.sha256(b).hexdigest()})
stats["extras_tiles"] = tiles
stats["fix_tiles"] = {"moved_to_rounded_tile": moved, "height_m_zero_dropped": dropped_h}
json.dump(stats, open(stats_p, "w"), indent=1)
print("tiles", len(tiles), "moved", moved, "height_m 0 dropped", dropped_h)
