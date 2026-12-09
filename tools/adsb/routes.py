#!/usr/bin/env python3
"""
Merge flights-DATE.json.gz files (from adsb_global.py, newest first) into the latest as-flown
path per airline callsign and city pair, sharded by the callsign's first letter:
routes-<X>.json.gz = {"generated", "source", "flights": {CALLSIGN: [{"d","a","t0","t1","p"}]}}.
This is the worldwide fallback for routes: no free worldwide airway or flight-plan source exists.

Usage: routes.py <out dir> <flights-*.json.gz ...>
"""
import gzip, json, os, sys, time
from collections import defaultdict


def main():
    out_dir, files = sys.argv[1], sys.argv[2:]
    os.makedirs(out_dir, exist_ok=True)
    best = {}
    n = 0
    for fn in files:
        with gzip.open(fn, "rt", encoding="utf-8") as f:
            for fl in json.load(f):
                n += 1
                k = (fl["c"], fl["d"], fl["a"])
                if k not in best or best[k]["t0"] < fl["t0"]:
                    best[k] = fl
    shards = defaultdict(lambda: defaultdict(list))
    for (c, d, a), fl in best.items():
        shards[c[:1]][c].append({"d": d, "a": a, "t0": fl["t0"], "t1": fl["t1"], "p": fl["p"]})
    gen = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    for pre, fls in shards.items():
        with gzip.open(os.path.join(out_dir, f"routes-{pre}.json.gz"), "wt", encoding="utf-8") as f:
            json.dump({"generated": gen, "source": "adsb.lol globe history, ODbL 1.0. As-flown paths, not filed flight plans.",
                       "flights": fls}, f, separators=(",", ":"))
    print(f"flight files: {len(files)}, flights read: {n}, callsign+pair routes: {len(best)}, shards: {len(shards)}")
    for c in ("IGO", "AIC", "BAW", "UAE", "DAL", "SIA"):
        ks = [k for k in best if k[0].startswith(c)][:3]
        for k in ks:
            print(f"  {k[0]} {k[1]}-{k[2]}: {len(best[k]['p'])} points")


if __name__ == "__main__":
    main()
