#!/usr/bin/env python3
"""
Derive data products for Virtual Cockpit from one day of adsb.lol globe history (ODbL 1.0):

1. traffic-india-YYYY-MM-DD.bin : gzip JSON lines, every aircraft seen over India that day,
   downsampled to one point per 30 s, for Relive traffic replay.
   line = {"h": hex, "c": callsign, "r": reg, "t": type, "p": [[secOfDay, lat*1e4, lon*1e4, altFt/100 or -1 on ground, gsKt, trk], ...]}
2. fragments-YYYY-MM-DD.json.gz : departure/arrival track fragments near Indian airports,
   resampled, with the runway used. Accumulated over days and clustered by typical_tracks.py.

Usage: adsb_india.py <extracted dir with traces/> <airports.csv> <runways.csv> <date> <out dir>
Standard library only. Prints shape and counts only.
"""
import csv, gzip, json, math, os, sys
from collections import defaultdict

BBOX = (5.0, 66.0, 38.0, 99.0)   # lat min, lon min, lat max, lon max (India FIRs and approaches)
NM = 1852.0
FRAG_NM = 50.0                   # fragment length from the airport
FRAG_MAX_FT = 20000
RESAMPLE = 30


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
    aps = {}
    with open(ap_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r.get("iso_country") != "IN" or r.get("type") not in ("large_airport", "medium_airport"):
                continue
            icao = (r.get("gps_code") or r.get("ident") or "").strip()
            if len(icao) != 4 or not icao.startswith("V"):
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
                    aps[icao]["rwys"].append((r[f"{end}_ident"], hdg))
                except (ValueError, KeyError):
                    pass
    return {k: v for k, v in aps.items() if v["rwys"]}


def runway_for(ap, trk):
    best, bd = None, 30.0
    for ident, hdg in ap["rwys"]:
        d = abs((trk - hdg + 540) % 360 - 180)
        if d < bd:
            best, bd = ident, d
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


def nearest_airport(aps, lat, lon, within):
    best, bd = None, within
    for k, a in aps.items():
        if abs(a["lat"] - lat) > 1 or abs(a["lon"] - lon) > 1:
            continue
        d = dist_nm(lat, lon, a["lat"], a["lon"])
        if d < bd:
            best, bd = k, d
    return best


def fragments(points, aps):
    """points: [(t, lat, lon, altFt or None if ground, gs, trk)] for one aircraft-day, time-sorted."""
    out = []
    # Split into flights at ground points or gaps > 20 min.
    flights, cur = [], []
    for p in points:
        if cur and (p[0] - cur[-1][0] > 1200):
            flights.append(cur); cur = []
        cur.append(p)
    if cur:
        flights.append(cur)
    for fl in flights:
        air = [p for p in fl if p[3] is not None and (p[4] or 0) > 60]
        if len(air) < 20:
            continue
        # Departure: first airborne point low and close to an airport.
        f0 = air[0]
        ap = nearest_airport(aps, f0[1], f0[2], 6.0)
        if ap and f0[3] - aps[ap]["elev"] < 3000 and f0[5] is not None:
            a = aps[ap]
            seq = []
            for p in air:
                if dist_nm(p[1], p[2], a["lat"], a["lon"]) > FRAG_NM or p[3] > FRAG_MAX_FT:
                    break
                seq.append((p[1], p[2], p[3]))
            rw = runway_for(a, f0[5])
            rs = resample(seq)
            if rw and rs and len(seq) >= 10:
                out.append({"apt": ap, "kind": "DEP", "rwy": rw, "exit": round(brg(a["lat"], a["lon"], seq[-1][0], seq[-1][1])), "t": f0[0], "pts": rs})
        # Arrival: last airborne point low and close to an airport.
        f1 = air[-1]
        ap = nearest_airport(aps, f1[1], f1[2], 6.0)
        if ap and f1[3] - aps[ap]["elev"] < 3000 and f1[5] is not None:
            a = aps[ap]
            seq = []
            for p in reversed(air):
                if dist_nm(p[1], p[2], a["lat"], a["lon"]) > FRAG_NM or p[3] > FRAG_MAX_FT:
                    break
                seq.append((p[1], p[2], p[3]))
            seq.reverse()
            rw = runway_for(a, f1[5])
            rs = resample(seq)
            if rw and rs and len(seq) >= 10:
                out.append({"apt": ap, "kind": "ARR", "rwy": rw, "entry": round(brg(a["lat"], a["lon"], seq[0][0], seq[0][1])), "t": f1[0], "pts": rs})
    return out


def read_trace(path):
    with open(path, "rb") as f:
        head = f.read(2)
    op = gzip.open if head == b"\x1f\x8b" else open
    with op(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def main():
    src, ap_csv, rw_csv, date, out_dir = sys.argv[1:6]
    os.makedirs(out_dir, exist_ok=True)
    aps = load_airports(ap_csv, rw_csv)
    print(f"Indian airports with runways: {len(aps)}")
    files = []
    for root, _, names in os.walk(os.path.join(src, "traces")):
        files += [os.path.join(root, n) for n in names if n.startswith("trace_full_")]
    print(f"trace files: {len(files)}")
    lat0, lon0, lat1, lon1 = BBOX
    n_air, n_pts, frags, bad = 0, 0, [], 0
    by_apt = defaultdict(int)
    traffic_path = os.path.join(out_dir, f"traffic-india-{date}.bin")
    with gzip.open(traffic_path, "wt", encoding="utf-8", compresslevel=9) as tout:
        for path in files:
            try:
                d = read_trace(path)
            except Exception:
                bad += 1
                continue
            tr = d.get("trace") or []
            if not tr:
                continue
            # Cheap reject: no point inside the box.
            if not any(lat0 <= (e[1] or 0) <= lat1 and lon0 <= (e[2] or 0) <= lon1 for e in tr if isinstance(e, list) and len(e) > 2 and e[1] is not None):
                continue
            ts = d.get("timestamp") or 0
            day0 = ts - ts % 86400
            pts, call = [], None
            for e in tr:
                if not isinstance(e, list) or len(e) < 6 or e[1] is None or e[2] is None:
                    continue
                t = ts + e[0]
                alt = None if e[3] == "ground" else (e[3] if isinstance(e[3], (int, float)) else None)
                if alt is None and e[3] != "ground":
                    continue
                if len(e) > 8 and isinstance(e[8], dict) and e[8].get("flight"):
                    call = e[8]["flight"].strip() or call
                pts.append((t, e[1], e[2], alt, e[4], e[5]))
            if not pts:
                continue
            frs = fragments(pts, aps)
            for fr in frs:
                fr["call"] = call
                by_apt[(fr["apt"], fr["kind"])] += 1
            frags += frs
            slim, last = [], -1e9
            for t, la, lo, al, gs, trk in pts:
                if not (lat0 <= la <= lat1 and lon0 <= lo <= lon1) or t - last < 30:
                    continue
                last = t
                slim.append([int(t - day0), int(round(la * 1e4)), int(round(lo * 1e4)), -1 if al is None else int(round(al / 100)),
                             int(gs or 0), int(trk or 0)])
            if len(slim) < 2:
                continue
            n_air += 1
            n_pts += len(slim)
            tout.write(json.dumps({"h": d.get("icao"), "c": call, "r": d.get("r"), "t": d.get("t"), "p": slim}, separators=(",", ":")) + "\n")
    with gzip.open(os.path.join(out_dir, f"fragments-{date}.json.gz"), "wt", encoding="utf-8") as f:
        json.dump(frags, f, separators=(",", ":"))
    print(f"unreadable files: {bad}")
    print(f"aircraft over India: {n_air}, points: {n_pts}, traffic file {os.path.getsize(traffic_path) / 1e6:.1f} MB")
    print(f"track fragments: {len(frags)}")
    for (apt, kind), n in sorted(by_apt.items(), key=lambda x: -x[1])[:25]:
        print(f"  {apt} {kind}: {n}")


if __name__ == "__main__":
    main()
