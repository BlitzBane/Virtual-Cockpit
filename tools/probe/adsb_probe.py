#!/usr/bin/env python3
"""Phase 0 probe for the flight tracker: which readsb fields exist where, and how fresh they are.

Queries the free, keyless point endpoints of adsb.lol (ODbL), airplanes.live and adsb.fi
around a worldwide set of hubs and reports, per region and source, the share of airborne
aircraft that carry each field. Writes probe.md (job summary) and samples/*.json (fixtures).
Rate: one request every 2 s, well inside every provider's published limit.
"""
import json, os, sys, time, urllib.request

HUBS = [
    ("India", "Delhi", 28.56, 77.10), ("India", "Mumbai", 19.09, 72.87),
    ("India", "Chennai", 12.99, 80.17), ("India", "Kolkata", 22.65, 88.45),
    ("Europe", "London", 51.47, -0.45), ("Europe", "Frankfurt", 50.03, 8.57),
    ("Europe", "Paris", 49.01, 2.55),
    ("US", "New York", 40.64, -73.78), ("US", "Chicago", 41.98, -87.90),
    ("US", "Los Angeles", 33.94, -118.41),
    ("Middle East", "Dubai", 25.25, 55.36), ("Asia", "Singapore", 1.36, 103.99),
    ("Asia", "Tokyo", 35.55, 139.78), ("Oceania", "Sydney", -33.94, 151.18),
    ("Africa", "Johannesburg", -26.14, 28.25), ("S America", "Sao Paulo", -23.43, -46.47),
]
SOURCES = {
    "adsb.lol": "https://api.adsb.lol/v2/point/{lat}/{lon}/{r}",
    "airplanes.live": "https://api.airplanes.live/v2/point/{lat}/{lon}/{r}",
    "adsb.fi": "https://opendata.adsb.fi/api/v3/lat/{lat}/lon/{lon}/dist/{r}",
}
FIELDS = ["alt_geom", "baro_rate", "geom_rate", "track_rate", "roll", "ias", "tas", "mach",
          "mag_heading", "true_heading", "nav_altitude_mcp", "nav_altitude_fms", "nav_heading",
          "nav_qnh", "nav_modes", "oat", "wd", "ws", "category", "t", "r", "flight"]
UA = "virtual-cockpit-probe/1.0 (+https://github.com/BlitzBane/Virtual-Cockpit)"


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=30) as r:
        body = r.read()
        hdr = {k.lower(): v for k, v in r.headers.items()}
    return json.loads(body), time.time() - t0, hdr


def main(out):
    os.makedirs(os.path.join(out, "samples"), exist_ok=True)
    rows, errors = {}, []
    for src, tpl in SOURCES.items():
        for region, name, lat, lon in HUBS:
            url = tpl.format(lat=lat, lon=lon, r=150)
            try:
                data, rtt, hdr = get(url)
            except Exception as e:  # noqa
                errors.append(f"{src} {name}: {e}")
                time.sleep(2)
                continue
            ac = [a for a in data.get("ac") or data.get("aircraft") or []
                  if isinstance(a.get("alt_baro"), (int, float)) and a.get("alt_baro", 0) > 1000]
            key = (src, region)
            agg = rows.setdefault(key, {"n": 0, "rtt": [], "seen_pos": [], "f": {f: 0 for f in FIELDS},
                                        "type": {}, "limit": hdr.get("x-ratelimit-remaining") or hdr.get("ratelimit-remaining")})
            agg["n"] += len(ac)
            agg["rtt"].append(rtt)
            for a in ac:
                for f in FIELDS:
                    if a.get(f) is not None:
                        agg["f"][f] += 1
                if isinstance(a.get("seen_pos"), (int, float)):
                    agg["seen_pos"].append(a["seen_pos"])
                t = a.get("type", "?")
                agg["type"][t] = agg["type"].get(t, 0) + 1
            if src == "adsb.lol" and ac:
                rich = max(ac, key=lambda a: sum(1 for f in FIELDS if a.get(f) is not None))
                with open(os.path.join(out, "samples", f"{name.replace(' ', '_')}.json"), "w") as fh:
                    json.dump({"now": data.get("now"), "ac": [rich]}, fh, indent=1)
            time.sleep(2)

    def pct(x, n):
        return f"{100 * x / n:.0f}%" if n else "-"
    lines = ["# ADS-B field probe", "", f"UTC {time.strftime('%Y-%m-%d %H:%M', time.gmtime())}. Airborne (>1000 ft) aircraft within 150 NM of hubs.", ""]
    hdr = ["Source", "Region", "N", "median seen_pos s", "RTT s"] + FIELDS[:17]
    lines.append("| " + " | ".join(hdr) + " |")
    lines.append("|" + "---|" * len(hdr))
    for (src, region), a in sorted(rows.items()):
        sp = sorted(a["seen_pos"]); med = sp[len(sp) // 2] if sp else None
        rtt = sum(a["rtt"]) / len(a["rtt"])
        cells = [src, region, str(a["n"]), f"{med:.1f}" if med is not None else "-", f"{rtt:.1f}"]
        cells += [pct(a["f"][f], a["n"]) for f in FIELDS[:17]]
        lines.append("| " + " | ".join(cells) + " |")
    lines += ["", "Position source mix:", ""]
    for (src, region), a in sorted(rows.items()):
        lines.append(f"- {src} {region}: {a['type']} (rate-limit header: {a['limit']})")
    if errors:
        lines += ["", "Errors:", ""] + [f"- {e}" for e in errors]
    md = "\n".join(lines)
    with open(os.path.join(out, "probe.md"), "w") as fh:
        fh.write(md)
    print(md)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "probe-out")
