#!/usr/bin/env python3
"""Build the compact flight-number -> route table bundled with the app.

Input: a checkout of https://github.com/vradarserver/standing-data (CC0 1.0).
Output (gzip, UTF-8, one record per line, sorted). Named .bin, not .gz: the Android
asset merger silently gunzips *.gz assets and drops the extension.
  routes.csv.bin   CALLSIGN,AIRPORT-AIRPORT[-...]   e.g. IGO1001,VOMM-WSSS
  airlines.csv.bin ICAO,IATA,Name                   e.g. IGO,6E,IndiGo
Airport codes are kept as VRS gives them (ICAO, or IATA if no ICAO); the app
resolves either against its own airport database.
"""
import csv, gzip, io, pathlib, sys

def rows(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        r = csv.reader(f)
        next(r, None)
        for row in r:
            yield row

def main(src, out):
    src, out = pathlib.Path(src), pathlib.Path(out)
    out.mkdir(parents=True, exist_ok=True)
    routes = {}
    for p in sorted((src / "routes" / "schema-01").glob("*/*.csv")):
        for row in rows(p):
            if len(row) < 5 or not row[0] or "-" not in row[4]:
                continue
            routes[row[0].strip().upper()] = row[4].strip().upper()
    airlines = []
    for row in rows(src / "airlines" / "schema-01" / "airlines.csv"):
        if len(row) < 4:
            continue
        icao, iata, name = row[2].strip().upper(), row[3].strip().upper(), row[1].strip().replace(",", " ")
        if icao:
            airlines.append((icao, iata, name))
    if len(routes) < 1000 or len(airlines) < 100:
        sys.exit(f"standing data looks incomplete: {len(routes)} routes, {len(airlines)} airlines")
    with gzip.open(out / "routes.csv.bin", "wt", encoding="utf-8", compresslevel=9) as f:
        for k in sorted(routes):
            f.write(f"{k},{routes[k]}\n")
    with gzip.open(out / "airlines.csv.bin", "wt", encoding="utf-8", compresslevel=9) as f:
        for a in sorted(airlines):
            f.write(",".join(a) + "\n")
    print(f"routes={len(routes)} airlines={len(airlines)}")

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
