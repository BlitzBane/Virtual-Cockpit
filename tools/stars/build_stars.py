#!/usr/bin/env python3
"""Builds app/src/main/assets/data/bright_stars.csv from PyEphem's ephem/stars.py (MIT licence).

PyEphem's list is the 115 brightest named stars (Hipparcos positions moved to J2000.0, IAU names,
the 57 navigational stars). Variant spellings that share one position are merged under the IAU name.

Usage: python3 -I build_stars.py path/to/ephem/stars.py out.csv
Output columns: name,ra_deg,dec_deg,mag (J2000.0, brightest first).
"""
import sys

PREFER = {"Hadar", "Fomalhaut", "Adhara", "Alkaid", "Alpheratz", "Eltanin", "Gienah", "Albireo"}

def main(src_path, out_path):
    src = open(src_path, encoding="utf-8").read()
    db = src.split('db = """\\\n', 1)[1].split('"""', 1)[0]
    groups = {}
    for line in db.strip().splitlines():
        name, _kind, ra, dec, mag = line.split(",")
        ra_h = float(ra.split("|")[0]); dec_d = float(dec.split("|")[0])
        groups.setdefault((round(ra_h, 6), round(dec_d, 6)), []).append((name, float(mag)))
    rows = []
    for (ra_h, dec_d), names in groups.items():
        name = next((n for n, _ in names if n in PREFER), names[0][0])
        rows.append((names[0][1], name, ra_h * 15.0, dec_d))
    rows.sort()
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("name,ra_deg,dec_deg,mag\n")
        for mag, name, ra, dec in rows:
            f.write(f"{name},{ra:.5f},{dec:.5f},{mag:.2f}\n")
    print(f"{len(rows)} stars -> {out_path}")

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
