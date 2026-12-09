#!/usr/bin/env python3
"""
Cluster departure/arrival fragments (from adsb_global.py, several days) into typical as-flown
tracks per airport, runway and direction, for every airport worldwide that has enough flights.
These are NOT published SIDs/STARs: they are the paths aircraft actually flew, from adsb.lol data
(ODbL 1.0).

Usage: typical_tracks.py <out dir> <fragments-*.json.gz ...>   (newest file first)
Output: typical-<first ICAO letter>.json.gz, each
  {"generated": ISO, "files": n, "source": ..., "airports": {ICAO: [{kind, rwy, dir, n, spreadNm, pts:[[lat,lon,altFt]...]}]}}
and typical-index.json {"generated", "files", "prefixes": {"K": airports, ...}}.
"""
import gzip, json, math, os, sys, time
from collections import defaultdict

MIN_FLIGHTS = 3
BUCKET = 30
KEEP = 40          # tracks kept per group for the medoid (quadratic)
SUB = (0, 3, 6, 9, 12, 15, 18, 21, 24, 27, 29)


def dnm(a, b):
    p1, p2 = math.radians(a[0]), math.radians(b[0])
    x = math.radians(b[1] - a[1]) * math.cos((p1 + p2) / 2)
    return math.hypot(x, p2 - p1) * 6371008.8 / 1852.0


def track_dist(a, b, idx=None):
    if idx is None:
        return sum(dnm(p, q) for p, q in zip(a, b)) / len(a)
    return sum(dnm(a[i], b[i]) for i in idx if i < len(a) and i < len(b)) / len(idx)


def main():
    out_dir, files = sys.argv[1], sys.argv[2:]
    os.makedirs(out_dir, exist_ok=True)
    groups = defaultdict(list)
    counts = defaultdict(int)
    nfr = 0
    for fn in files:
        with gzip.open(fn, "rt", encoding="utf-8") as f:
            frags = json.load(f)
        nfr += len(frags)
        for fr in frags:
            brg = fr.get("exit", fr.get("entry"))
            if brg is None or len(fr.get("pts") or []) < 30:
                continue
            b = int(((brg + BUCKET / 2) % 360) // BUCKET * BUCKET)
            k = (fr["apt"], fr["kind"], fr["rwy"], b)
            counts[k] += 1
            if len(groups[k]) < KEEP:
                groups[k].append(fr["pts"])
        del frags
    print(f"fragment files: {len(files)}, fragments: {nfr}, groups: {len(groups)}")
    res = defaultdict(list)
    for (apt, kind, rwy, b), tracks in groups.items():
        if counts[(apt, kind, rwy, b)] < MIN_FLIGHTS:
            continue
        best, bs = None, 1e18
        for i, t in enumerate(tracks):
            s = sum(track_dist(t, u, SUB) for j, u in enumerate(tracks) if j != i)
            if s < bs:
                best, bs = t, s
        spread = sorted(track_dist(best, u) for u in tracks)[len(tracks) // 2]
        if spread > 8:   # too scattered to call a typical path (vectors)
            continue
        res[apt].append({"kind": kind, "rwy": rwy, "dir": b, "n": counts[(apt, kind, rwy, b)], "spreadNm": round(spread, 1), "pts": best})
    shards = defaultdict(dict)
    for apt, lst in res.items():
        lst.sort(key=lambda r: (r["kind"], r["rwy"], -r["n"]))
        shards[apt[:1]][apt] = lst
    gen = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    src = "adsb.lol globe history, ODbL 1.0. Typical as-flown paths, not published procedures."
    for pre, aps in shards.items():
        with gzip.open(os.path.join(out_dir, f"typical-{pre}.json.gz"), "wt", encoding="utf-8") as f:
            json.dump({"generated": gen, "files": len(files), "source": src, "airports": aps}, f, separators=(",", ":"))
    with open(os.path.join(out_dir, "typical-index.json"), "w", encoding="utf-8") as f:
        json.dump({"generated": gen, "files": len(files), "prefixes": {p: len(a) for p, a in sorted(shards.items())}}, f, separators=(",", ":"))
    print(f"airports with typical tracks: {len(res)}, tracks: {sum(len(v) for v in res.values())}, shards: {len(shards)}")
    for apt in ("VOMM", "VICG", "VABB", "VIDP", "KJFK", "EGLL", "EDDF", "OMDB", "WSSS", "YSSY", "SBGR", "FAOR"):
        for r in res.get(apt, [])[:6]:
            print(f"  {apt} {r['kind']} RWY {r['rwy']} dir {r['dir']:03d}  n={r['n']}  spread {r['spreadNm']} NM")


if __name__ == "__main__":
    main()
