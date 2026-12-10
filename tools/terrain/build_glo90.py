#!/usr/bin/env python3
"""
True per-cell maximum terrain for one 10-degree latitude band, from Copernicus GLO-90 (AWS open
data, 90 m). Every 1-arc-minute cell gets the highest GLO-90 pixel inside it, so peaks are not
smoothed away (MORA and terrain colours must never under-read). Where GLO-90 has no tile (a few
countries, open sea) the ETOPO 2022 tile from the existing release fills in, and the result is the
max of both.

Output: same format as build_dem.py (dem60-<south>_<west>.bin, 600 x 600 big-endian int16 metres,
rows north -> south), for the band's tiles that have land.
Copernicus DEM licence requires: "produced using Copernicus WorldDEM-90 (c) DLR e.V. 2010-2014 and
(c) Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA;
all rights reserved".

Usage: build_glo90.py <tileList.txt> <south> <etopo tiles dir> <out dir>
"""
import gzip, os, re, sys, time, urllib.request
from concurrent.futures import ThreadPoolExecutor
import numpy as np
import rasterio
from rasterio.io import MemoryFile

BASE = "https://copernicus-dem-90m.s3.amazonaws.com/"
TILE, RES = 10, 60


def parse(name):
    m = re.match(r"Copernicus_DSM_COG_30_([NS])(\d\d)_00_([EW])(\d\d\d)_00_DEM", name)
    if not m:
        return None
    lat = int(m.group(2)) * (1 if m.group(1) == "N" else -1)
    lon = int(m.group(4)) * (1 if m.group(3) == "E" else -1)
    return lat, lon


def fetch(name):
    for attempt in range(5):
        try:
            with urllib.request.urlopen(f"{BASE}{name}/{name}.tif", timeout=120) as r:
                data = r.read()
            with MemoryFile(data) as mf, mf.open() as ds:
                a = ds.read(1)
            a = np.nan_to_num(a, nan=0.0)
            h, w = a.shape
            rows = np.arange(h) * RES // h
            cols = np.arange(w) * RES // w
            out = np.full((RES, RES), -1000.0, dtype=np.float32)
            # Max-pool to 60 x 60 (rows and columns divide evenly for every GLO-90 width).
            if h % RES == 0 and w % RES == 0:
                out = a.reshape(RES, h // RES, RES, w // RES).max(axis=(1, 3))
            else:
                np.maximum.at(out, (rows[:, None], cols[None, :]), a)
            return name, out
        except Exception as e:
            err = e
            time.sleep(3 * (attempt + 1))
    print("failed", name, err, flush=True)
    return name, None


def main():
    lst, south, etopo, out = sys.argv[1], int(sys.argv[2]), sys.argv[3], sys.argv[4]
    os.makedirs(out, exist_ok=True)
    names = [n.strip() for n in open(lst) if n.strip()]
    mine = [n for n in names if (p := parse(n)) and south <= p[0] < south + TILE]
    print(f"band {south}: {len(mine)} GLO-90 tiles", flush=True)
    band = np.zeros((TILE * RES, 360 * RES), dtype=np.float32)
    got = 0
    t0 = time.time()
    with ThreadPoolExecutor(24) as ex:
        for name, arr in ex.map(fetch, mine):
            if arr is None:
                continue
            lat, lon = parse(name)
            r0 = (south + TILE - (lat + 1)) * RES
            c0 = (lon + 180) * RES
            band[r0:r0 + RES, c0:c0 + RES] = np.maximum(band[r0:r0 + RES, c0:c0 + RES], arr)
            got += 1
            if got % 200 == 0:
                print(f"  {got}/{len(mine)} {time.time() - t0:.0f} s", flush=True)
    n = 0
    for west in range(-180, 180, TILE):
        c0 = (west + 180) * RES
        t = band[:, c0:c0 + TILE * RES]
        ep = os.path.join(etopo, f"dem60-{south}_{west}.bin")
        if os.path.exists(ep):
            e = np.frombuffer(gzip.open(ep).read(), dtype=">i2").reshape(TILE * RES, TILE * RES).astype(np.float32)
            t = np.maximum(t, e)
        if t.max() <= 0:
            continue
        t = np.clip(t, 0, 9000).round().astype(">i2")
        with gzip.open(os.path.join(out, f"dem60-{south}_{west}.bin"), "wb", compresslevel=9) as g:
            g.write(t.tobytes())
        n += 1
    print(f"band {south}: {got} tiles read, {n} output tiles, {time.time() - t0:.0f} s")
    for nm, la, lo in (("Everest", 27.988, 86.925), ("Mont Blanc", 45.833, 6.865), ("Denali", 63.069, -151.007), ("Aconcagua", -32.653, -70.011), ("Kilimanjaro", -3.076, 37.353)):
        if south <= la < south + TILE:
            r = int((south + TILE - la) * RES); c = int((lo + 180) * RES)
            print(f"  {nm}: {band[r, c] * 3.28084:.0f} ft")


if __name__ == "__main__":
    main()
