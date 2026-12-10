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
    heads, tails = {}, {}
    def all_flights():
        for fn in files:
            with gzip.open(fn, "rt", encoding="utf-8") as f:
                yield from json.load(f)
    # Join flights cut at 00Z: a "head" (departure known) and a "tail" (arrival known) of the same
    # aircraft and callsign, the tail starting within 30 min of the head's end.
    joined = []
    for fl in all_flights():
        if fl.get("part") == "head":
            heads[(fl.get("h"), fl["c"])] = heads.get((fl.get("h"), fl["c"]), []) + [fl]
        elif fl.get("part") == "tail":
            tails[(fl.get("h"), fl["c"])] = tails.get((fl.get("h"), fl["c"]), []) + [fl]
    for k, hs in heads.items():
        for h in hs:
            for t in tails.get(k, []):
                if 0 <= t["t0"] - h["t1"] <= 1800 and h["d"] != t["a"]:
                    joined.append({"c": h["c"], "d": h["d"], "a": t["a"], "t0": h["t0"], "t1": t["t1"], "p": h["p"] + t["p"]})
    print(f"flights joined across 00Z: {len(joined)}")
    def complete():
        for fl in all_flights():
            if "part" not in fl:
                yield fl
        yield from joined
    for fl in complete():
                n += 1
                k = (fl["c"], fl["d"], fl["a"])
                if k not in best or best[k]["t0"] < fl["t0"]:
                    best[k] = fl
    shards = defaultdict(lambda: defaultdict(list))
    for (c, d, a), fl in best.items():
        shards[c[:1]][c].append({"d": d, "a": a, "t0": fl["t0"], "t1": fl["t1"], "p": fl["p"]})
    # City-pair fallback: the latest path any airline flew between two airports (for flight numbers
    # that cannot be matched to a callsign, e.g. airlines using alphanumeric ATC callsigns).
    pairs = {}
    for (c, d, a), fl in best.items():
        k = f"{d}-{a}"
        if k not in pairs or pairs[k]["t0"] < fl["t0"]:
            pairs[k] = {"c": c, "t0": fl["t0"], "t1": fl["t1"], "p": fl["p"]}
    pshards = defaultdict(dict)
    for k, v in pairs.items():
        pshards[k[:1]][k] = v
    gen = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    for pre, ps in pshards.items():
        with gzip.open(os.path.join(out_dir, f"pairs-{pre}.json.gz"), "wt", encoding="utf-8") as f:
            json.dump({"generated": gen, "source": "adsb.lol globe history, ODbL 1.0. Latest as-flown path per city pair.",
                       "pairs": ps}, f, separators=(",", ":"))
    print(f"city pairs: {len(pairs)}, pair shards: {len(pshards)}")
    for k in ("VOMM-VIDP", "VABB-VOMM", "VOMM-VICG", "KJFK-EGLL"):
        print(f"  pair {k}: {'yes ' + pairs[k]['c'] if k in pairs else 'no'}")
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
