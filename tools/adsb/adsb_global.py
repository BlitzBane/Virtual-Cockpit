#!/usr/bin/env python3
"""
Derive worldwide data products for Virtual Cockpit from one day of the adsb.lol globe history
(ODbL 1.0). Nothing here is region-specific.

1. traffic-DATE-<lat0>_<lon0>.bin : every aircraft seen that day in a 20 x 20 degree cell,
   one point per 30 s, for Relive traffic replay. gzip JSON lines:
   {"h": hex, "c": callsign, "r": reg, "t": type, "p": [[secOfDay, lat*1e4, lon*1e4, altFt/100 or -1 on ground, gsKt, trk], ...]}
   cells-DATE.json lists the cells that have data (the app reads it first; 404 = day not processed).
2. fragments-DATE.json.gz : departure/arrival track fragments near the world's large and medium
   airports, resampled, with the runway used. Clustered over days by typical_tracks.py.
3. flights-DATE.json.gz : one simplified as-flown path per airline flight (callsign, departure,
   arrival). Merged over days by routes.py, so a plan with a flight number can follow the route
   that flight actually flies (no free worldwide airway or flight-plan source exists).

Usage: adsb_global.py <extracted dir with traces/> <airports.csv> <runways.csv> <date> <out dir>
Standard library only. Prints shape and counts only.
"""
import csv, gzip, json, math, os, re, sys
from collections import defaultdict

NM = 1852.0
CELL = 20
FRAG_NM = 50.0
FRAG_MAX_FT = 20000
RESAMPLE = 30
FLIGHT_PTS = 80
AIRLINE = re.compile(r"^[A-Z]{3}[0-9][0-9A-Z]{0,4}$")


def dist_nm(a, b, c, d):
    p1, p2 = math.radians(a), math.radians(c)
    dp, dl = p2 - p1, math.radians(d - b)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * 6371008.8 * math.asin(min(1.0, math.sqrt(h))) / NM


def brg(a, b, c, d):
    p1, p2, dl = math.radians(a), math.radians(c), math.radians(d - b)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return (math.degrees(math.atan2(y, x)) + 360) % 360


def load_airports(ap_csv, rw_csv):
    """Every large and medium airport with a 4-letter ICAO code and runway headings, worldwide."""
    aps = {}
    with open(ap_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r.get("type") not in ("large_airport", "medium_airport"):
                continue
            icao = (r.get("icao_code") or r.get("gps_code") or r.get("ident") or "").strip().upper()
            if not re.fullmatch(r"[A-Z]{4}", icao):
                continue
            try:
                aps[icao] = {"lat": float(r["latitude_deg"]), "lon": float(r["longitude_deg"]),
                             "elev": float(r["elevation_ft"] or 0), "rwys": [], "ident": r["ident"]}
            except ValueError:
                pass
    by_ident = {v["ident"]: k for k, v in aps.items()}
    with open(rw_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            icao = by_ident.get(r.get("airport_ident"))
            if not icao or r.get("closed") == "1":
                continue
            for end, opp in (("le", "he"), ("he", "le")):
                try:
                    hdg = float(r[f"{end}_heading_degT"]) if r[f"{end}_heading_degT"] else None
                    if hdg is None:
                        la, lo = float(r[f"{end}_latitude_deg"]), float(r[f"{end}_longitude_deg"])
                        lb, lob = float(r[f"{opp}_latitude_deg"]), float(r[f"{opp}_longitude_deg"])
                        hdg = brg(la, lo, lb, lob)
                    try:
                        tla, tlo = float(r[f"{end}_latitude_deg"]), float(r[f"{end}_longitude_deg"])
                    except ValueError:
                        tla = tlo = None
                    if r[f"{end}_ident"]:
                        aps[icao]["rwys"].append((r[f"{end}_ident"], hdg, tla, tlo))
                except (ValueError, KeyError):
                    pass
    return {k: v for k, v in aps.items() if v["rwys"]}


def grid_index(aps):
    g = defaultdict(list)
    for k, a in aps.items():
        g[(math.floor(a["lat"]), math.floor(a["lon"]))].append(k)
    return g


def nearest_airport(aps, grid, lat, lon, within):
    best, bd = None, within
    la, lo = math.floor(lat), math.floor(lon)
    for i in (-1, 0, 1):
        for j in (-1, 0, 1):
            for k in grid.get((la + i, ((lo + j + 180) % 360) - 180), ()):
                a = aps[k]
                d = dist_nm(lat, lon, a["lat"], a["lon"])
                if d < bd:
                    best, bd = k, d
    return best


def runway_for(ap, trk, lat, lon):
    """Runway whose direction matches the track within 30 deg; among parallels (same heading), the one
    whose extended centreline passes closest to (lat, lon), the first/last low point of the flight."""
    best, bkey = None, None
    for ident, hdg, tla, tlo in ap["rwys"]:
        d = abs((trk - hdg + 540) % 360 - 180)
        if d >= 30:
            continue
        if tla is None:
            xt = 99.0
        else:
            dist = dist_nm(tla, tlo, lat, lon)
            xt = abs(dist * math.sin(math.radians(brg(tla, tlo, lat, lon) - hdg)))
        key = (round(d / 10), xt)   # heading first (10 deg bins), then lateral offset
        if bkey is None or key < bkey:
            best, bkey = ident, key
    return best


def resample(pts, n=RESAMPLE):
    """pts = [(lat, lon, altFt)], equally spaced along track."""
    if len(pts) < 2:
        return None
    cum = [0.0]
    for i in range(1, len(pts)):
        cum.append(cum[-1] + dist_nm(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1]))
    if cum[-1] < 5:
        return None
    out, j = [], 0
    for k in range(n):
        s = cum[-1] * k / (n - 1)
        while j < len(cum) - 2 and cum[j + 1] < s:
            j += 1
        seg = cum[j + 1] - cum[j]
        f = 0 if seg <= 0 else (s - cum[j]) / seg
        a, b = pts[j], pts[j + 1]
        out.append([round(a[0] + (b[0] - a[0]) * f, 4), round(a[1] + (b[1] - a[1]) * f, 4), int(a[2] + (b[2] - a[2]) * f)])
    return out


def simplify(pts, max_pts=FLIGHT_PTS):
    """Douglas-Peucker on (lat, lon) with a growing tolerance until at most max_pts remain."""
    def dp(eps):
        keep = [False] * len(pts)
        keep[0] = keep[-1] = True
        stack = [(0, len(pts) - 1)]
        while stack:
            i, j = stack.pop()
            if j <= i + 1:
                continue
            a, b = pts[i], pts[j]
            kx = math.cos(math.radians((a[0] + b[0]) / 2))
            dx, dy = (b[1] - a[1]) * kx, b[0] - a[0]
            L = math.hypot(dx, dy) or 1e-9
            bi, bd = -1, -1.0
            for m in range(i + 1, j):
                p = pts[m]
                d = abs(dy * (p[1] - a[1]) * kx - dx * (p[0] - a[0])) / L
                if d > bd:
                    bi, bd = m, d
            if bd > eps:
                keep[bi] = True
                stack += [(i, bi), (bi, j)]
        return [p for p, k in zip(pts, keep) if k]
    eps = 0.01
    out = dp(eps)
    while len(out) > max_pts:
        eps *= 1.6
        out = dp(eps)
    return out


def same_flight_across_gap(a, b):
    """Oceanic and remote legs have hours without feeder coverage: a gap still belongs to one flight
    when both sides are at cruise (>= 15,000 ft) and the implied ground speed is airliner-like."""
    dt = b[0] - a[0]
    if dt > 14 * 3600 or a[3] is None or b[3] is None or a[3] < 15000 or b[3] < 15000:
        return False
    kt = dist_nm(a[1], a[2], b[1], b[2]) / (dt / 3600.0)
    return 250 <= kt <= 700


def split_flights(points):
    flights, cur = [], []
    for p in points:
        if cur and (p[0] - cur[-1][0] > 1200) and not same_flight_across_gap(cur[-1], p):
            flights.append(cur); cur = []
        cur.append(p)
    if cur:
        flights.append(cur)
    return flights


def ends(air, aps, grid):
    """(departure ICAO or None, arrival ICAO or None) of one airborne sequence."""
    out = []
    for p in (air[0], air[-1]):
        ap = nearest_airport(aps, grid, p[1], p[2], 6.0)
        out.append(ap if ap and p[3] - aps[ap]["elev"] < 3000 and p[5] is not None else None)
    return out


def ends_loose(air, aps, grid):
    """Like ends(), for whole-flight routes: feeder coverage is often thin near the ground, so accept
    the first/last point within 30 NM of an airport and below 10,000 ft above it."""
    out = []
    for p in (air[0], air[-1]):
        ap = nearest_airport(aps, grid, p[1], p[2], 30.0)
        out.append(ap if ap and p[3] - aps[ap]["elev"] < 10000 else None)
    return out


def fragments(air, aps, dep, arr):
    out = []
    if dep:
        a, f0 = aps[dep], air[0]
        seq = []
        for p in air:
            if dist_nm(p[1], p[2], a["lat"], a["lon"]) > FRAG_NM or p[3] > FRAG_MAX_FT:
                break
            seq.append((p[1], p[2], p[3]))
        rw, rs = runway_for(a, f0[5], f0[1], f0[2]), resample(seq)
        if rw and rs and len(seq) >= 10:
            out.append({"apt": dep, "kind": "DEP", "rwy": rw, "exit": round(brg(a["lat"], a["lon"], seq[-1][0], seq[-1][1])), "t": f0[0], "pts": rs})
    if arr:
        a, f1 = aps[arr], air[-1]
        seq = []
        for p in reversed(air):
            if dist_nm(p[1], p[2], a["lat"], a["lon"]) > FRAG_NM or p[3] > FRAG_MAX_FT:
                break
            seq.append((p[1], p[2], p[3]))
        seq.reverse()
        rw, rs = runway_for(a, f1[5], f1[1], f1[2]), resample(seq)
        if rw and rs and len(seq) >= 10:
            out.append({"apt": arr, "kind": "ARR", "rwy": rw, "entry": round(brg(a["lat"], a["lon"], seq[0][0], seq[0][1])), "t": f1[0], "pts": rs})
    return out


def read_trace(path):
    with open(path, "rb") as f:
        head = f.read(2)
    op = gzip.open if head == b"\x1f\x8b" else open
    with op(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def cell_of(lat, lon):
    return (int(math.floor(lat / CELL)) * CELL, int(math.floor(lon / CELL)) * CELL)


def main():
    src, ap_csv, rw_csv, date, out_dir = sys.argv[1:6]
    os.makedirs(out_dir, exist_ok=True)
    aps = load_airports(ap_csv, rw_csv)
    grid = grid_index(aps)
    print(f"airports with runways (worldwide): {len(aps)}")
    files = []
    for root, _, names in os.walk(os.path.join(src, "traces")):
        files += [os.path.join(root, n) for n in names if n.startswith("trace_full_")]
    print(f"trace files: {len(files)}")
    cells = {}            # (lat0, lon0) -> gzip handle
    cell_count = defaultdict(int)
    n_air, n_pts, bad = 0, 0, 0
    frags, flights = [], []
    by_cont = defaultdict(int)
    try:
        for path in files:
            try:
                d = read_trace(path)
            except Exception:
                bad += 1
                continue
            tr = d.get("trace") or []
            if not tr:
                continue
            ts = d.get("timestamp") or 0
            day0 = ts - ts % 86400
            pts, call = [], None
            for e in tr:
                if not isinstance(e, list) or len(e) < 6 or e[1] is None or e[2] is None:
                    continue
                alt = None if e[3] == "ground" else (e[3] if isinstance(e[3], (int, float)) else None)
                if alt is None and e[3] != "ground":
                    continue
                if len(e) > 8 and isinstance(e[8], dict) and e[8].get("flight"):
                    call = e[8]["flight"].strip() or call
                pts.append((ts + e[0], e[1], e[2], alt, e[4], e[5]))
            if not pts:
                continue
            # Flights: fragments near airports and the whole as-flown path.
            for fl in split_flights(pts):
                air = [p for p in fl if p[3] is not None and (p[4] or 0) > 60]
                if len(air) < 20:
                    continue
                dep, arr = ends(air, aps, grid)
                for fr in fragments(air, aps, dep, arr):
                    fr["call"] = call
                    by_cont[fr["apt"][0]] += 1
                    frags.append(fr)
                ldep, larr = ends_loose(air, aps, grid)
                rdep, rarr = dep or ldep, arr or larr
                # Daily files cut flights at 00Z (most long-haul flights): keep both halves so
                # routes.py can join them by aircraft hex across consecutive days.
                if call and AIRLINE.match(call) and not (rdep and rarr):
                    part = None
                    if rdep and air[-1][0] > day0 + 86400 - 900:
                        part = "head"
                    elif rarr and air[0][0] < day0 + 900:
                        part = "tail"
                    if part:
                        path_pts = simplify([(p[1], p[2], p[3]) for p in air])
                        flights.append({"part": part, "h": d.get("icao"), "c": call, "d": rdep, "a": rarr,
                                        "t0": int(air[0][0]), "t1": int(air[-1][0]),
                                        "p": [[round(la, 4), round(lo, 4), int(al // 100)] for la, lo, al in path_pts]})
                if rdep and rarr and rdep != rarr and call and AIRLINE.match(call):
                    path_pts = simplify([(p[1], p[2], p[3]) for p in air])
                    flights.append({"c": call, "d": rdep, "a": rarr, "t0": int(air[0][0]), "t1": int(air[-1][0]),
                                    "p": [[round(la, 4), round(lo, 4), int(al // 100)] for la, lo, al in path_pts]})
            # Traffic, split by cell.
            per_cell, last = defaultdict(list), -1e9
            for t, la, lo, al, gs, trk in pts:
                if t - last < 30:
                    continue
                last = t
                per_cell[cell_of(la, lo)].append([int(t - day0), int(round(la * 1e4)), int(round(lo * 1e4)),
                                                  -1 if al is None else int(round(al / 100)), int(gs or 0), int(trk or 0)])
            wrote = False
            for c, slim in per_cell.items():
                if len(slim) < 2:
                    continue
                h = cells.get(c)
                if h is None:
                    h = cells[c] = gzip.open(os.path.join(out_dir, f"traffic-{date}-{c[0]}_{c[1]}.bin"), "wt", encoding="utf-8", compresslevel=9)
                h.write(json.dumps({"h": d.get("icao"), "c": call, "r": d.get("r"), "t": d.get("t"), "p": slim}, separators=(",", ":")) + "\n")
                cell_count[c] += 1
                n_pts += len(slim)
                wrote = True
            n_air += wrote
    finally:
        for h in cells.values():
            h.close()
    with open(os.path.join(out_dir, f"cells-{date}.json"), "w", encoding="utf-8") as f:
        json.dump({"date": date, "cell": CELL, "cells": sorted(f"{a}_{b}" for a, b in cell_count)}, f, separators=(",", ":"))
    with gzip.open(os.path.join(out_dir, f"fragments-{date}.json.gz"), "wt", encoding="utf-8") as f:
        json.dump(frags, f, separators=(",", ":"))
    with gzip.open(os.path.join(out_dir, f"flights-{date}.json.gz"), "wt", encoding="utf-8") as f:
        json.dump(flights, f, separators=(",", ":"))
    total = sum(os.path.getsize(os.path.join(out_dir, f"traffic-{date}-{a}_{b}.bin")) for a, b in cell_count)
    print(f"unreadable files: {bad}")
    print(f"aircraft: {n_air}, points: {n_pts}, cells: {len(cell_count)}, traffic total {total / 1e6:.1f} MB")
    big = sorted(cell_count, key=lambda c: -os.path.getsize(os.path.join(out_dir, f"traffic-{date}-{c[0]}_{c[1]}.bin")))[:8]
    for c in big:
        print(f"  cell {c[0]}_{c[1]}: {cell_count[c]} aircraft, {os.path.getsize(os.path.join(out_dir, f'traffic-{date}-{c[0]}_{c[1]}.bin')) / 1e6:.1f} MB")
    print(f"track fragments: {len(frags)}; by first ICAO letter: " + " ".join(f"{k}={v}" for k, v in sorted(by_cont.items(), key=lambda x: -x[1])[:20]))
    print(f"airline flights with both ends known: {sum(1 for f in flights if 'part' not in f)}, halves cut at 00Z: {sum(1 for f in flights if 'part' in f)}")


if __name__ == "__main__":
    main()
