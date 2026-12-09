#!/usr/bin/env python3
"""Build the bundled FIR boundary file from the VAT-Spy data project (CC BY-SA 4.0).

Input: Boundaries.geojson and VATSpy.dat from github.com/vatsimnetwork/vatspy-data-project.
Output: fir.geojson, one feature per boundary with properties id, name, oceanic; coordinates
rounded to 3 decimals (~100 m). Licensed CC BY-SA 4.0 like its source (credited in the app).
"""
import json, sys

def main(boundaries, dat, out):
    names = {}
    section = None
    for line in open(dat, encoding="utf-8", errors="replace"):
        line = line.strip()
        if line.startswith("["):
            section = line; continue
        if section == "[FIRs]" and "|" in line and not line.startswith(";"):
            p = line.split("|")
            # ICAO|Name|CallsignPrefix|FIRBoundary
            bid = (p[3] if len(p) > 3 and p[3] else p[0]).strip()
            names.setdefault(bid, p[1].strip())
            names.setdefault(p[0].strip(), p[1].strip())
    src = json.load(open(boundaries, encoding="utf-8"))
    feats = []
    for f in src["features"]:
        pr = f.get("properties", {})
        bid = pr.get("id", "")
        nm = names.get(bid, bid)
        # FIR level only: VATSIM sub-sectors have "-" in the id or " - Parent" in the name.
        if "-" in bid or " - " in nm:
            continue
        # Unnamed helper shapes (numeric ids such as "4457" over the North Atlantic) are not FIRs.
        if nm == bid and not (len(bid) >= 4 and bid[:4].isalpha()):
            continue
        g = f["geometry"]
        def r(ring):
            out, last = [], None
            for x, y in ring:
                q = [round(x, 3), round(y, 3)]
                if q != last: out.append(q); last = q
            return out
        if g["type"] == "Polygon":
            coords = [r(ring) for ring in g["coordinates"]]
        elif g["type"] == "MultiPolygon":
            coords = [[r(ring) for ring in poly] for poly in g["coordinates"]]
        else:
            continue
        feats.append({"type": "Feature",
                      "properties": {"id": bid, "name": nm, "oceanic": pr.get("oceanic", "0") == "1"},
                      "geometry": {"type": g["type"], "coordinates": coords}})
    if len(feats) < 150:
        sys.exit(f"too few boundaries: {len(feats)}")
    json.dump({"type": "FeatureCollection", "features": feats}, open(out, "w"), separators=(",", ":"))
    print(f"firs={len(feats)}")

if __name__ == "__main__":
    main(*sys.argv[1:4])
