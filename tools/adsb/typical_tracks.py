#!/usr/bin/env python3
"""
Cluster departure/arrival fragments (from adsb_india.py, several days) into typical as-flown
tracks per airport, runway and direction. These are NOT published SIDs/STARs: they are the
paths aircraft actually flew, from adsb.lol data (ODbL 1.0).

Usage: typical_tracks.py <out.json.gz> <fragments-*.json.gz ...>
Output: {"generated": ISO, "days": n, "source": ..., "airports": {ICAO: [{kind, rwy, dir, n, spreadNm, pts:[[lat,lon,altFt]...]}]}}
"""
import gzip, json, math, sys, time
from collections import defaultdict

MIN_FLIGHTS = 3
BUCKET = 30


def dnm(a, b):
    p1, p2 = math.radians(a[0]), math.radians(b[0])
    x = math.radians(b[1] - a[1]) * math.cos((p1 + p2) / 2)
    return math.hypot(x, p2 - p1) * 6371008.8 / 1852.0


def track_dist(a, b):
    return sum(dnm(p, q) for p, q in zip(a, b)) / len(a)


def main():
    out, files = sys.argv[1], sys.argv[2:]
    frags = []
    for fn in files:
        with gzip.open(fn, "rt", encoding="utf-8") as f:
            frags += json.load(f)
    print(f"fragment files: {len(files)}, fragments: {len(frags)}")
    groups = defaultdict(list)
    for fr in frags:
        brg = fr.get("exit", fr.get("entry"))
        if brg is None:
            continue
        b = int(((brg + BUCKET / 2) % 360) // BUCKET * BUCKET)
        groups[(fr["apt"], fr["kind"], fr["rwy"], b)].append(fr["pts"])
    res = defaultdict(list)
    for (apt, kind, rwy, b), tracks in groups.items():
        if len(tracks) < MIN_FLIGHTS:
            continue
        total = len(tracks)
        tracks = tracks[:200]   # medoid search is quadratic
        # Medoid: the real flown track closest on average to the others.
        best, bs = None, 1e18
        for i, t in enumerate(tracks):
            s = sum(track_dist(t, u) for j, u in enumerate(tracks) if j != i)
            if s < bs:
                best, bs = t, s
        spread = sorted(track_dist(best, u) for u in tracks)[len(tracks) // 2]
        if spread > 8:   # too scattered to call a typical path (vectors)
            continue
        res[apt].append({"kind": kind, "rwy": rwy, "dir": b, "n": total, "spreadNm": round(spread, 1), "pts": best})
    for apt in res:
        res[apt].sort(key=lambda r: (r["kind"], r["rwy"], -r["n"]))
    doc = {"generated": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "files": len(files),
           "source": "adsb.lol globe history, ODbL 1.0. Typical as-flown paths, not published procedures.",
           "airports": res}
    with gzip.open(out, "wt", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"airports with typical tracks: {len(res)}, tracks: {sum(len(v) for v in res.values())}")
    for apt in ("VOMM", "VICG", "VABB", "VIDP", "VOBL", "VOHS", "VECC"):
        for r in res.get(apt, []):
            print(f"  {apt} {r['kind']} RWY {r['rwy']} dir {r['dir']:03d}  n={r['n']}  spread {r['spreadNm']} NM")


if __name__ == "__main__":
    main()
