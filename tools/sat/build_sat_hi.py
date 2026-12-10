#!/usr/bin/env python3
"""High-resolution satellite subtiles around large airports, for the 3D spot view.

Same source and colour recipe as build_sat.py (ESA WorldCover Sentinel-2 2021 composite, CC BY 4.0),
but 1/8-degree subtiles at 1024 px (about 13.5 m/px) for the 3 x 3 subtiles around every OurAirports
"large_airport" (bundled app/src/main/assets/airports.csv). Packed like build_sat.py into 10-degree
blocks "hi-<south>_<west>.bin" whose entries are keyed (int16 floor(lat*8), int16 floor(lon*8)).

usage: build_sat_hi.py <airports.csv> <band south, multiple of 10> <out dir> [workers]
"""
import csv, math, os, struct, sys, time
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import rasterio
from rasterio.enums import Resampling
from rasterio.windows import Window

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_sat as base  # noqa: E402

SUB = 8          # subtiles per degree
PX = 1024


def subtiles(csv_path, south):
    s = set()
    for a in csv.DictReader(open(csv_path, encoding="utf-8")):
        if a["type"] != "large_airport":
            continue
        la, lo = float(a["latitude_deg"]) * SUB, float(a["longitude_deg"]) * SUB
        for i in (-1, 0, 1):
            for j in (-1, 0, 1):
                y, x = math.floor(la) + i, math.floor(lo) + j
                x = (x + 180 * SUB) % (360 * SUB) - 180 * SUB
                if south * SUB <= y < (south + 10) * SUB:
                    s.add((y, x))
    return s


def key_of(lat, lon):
    ns = f"N{lat:02d}" if lat >= 0 else f"S{-lat:02d}"
    ew = f"E{lon:03d}" if lon >= 0 else f"W{-lon:03d}"
    return f"{base.PREFIX}{ns}/ESA_WorldCover_10m_2021_v200_{ns}{ew}_S2RGBNIR.tif"


def build_cell(item):
    (clat, clon), subs = item
    out = []
    for i in range(4):
        try:
            with rasterio.open("/vsicurl/" + base.BUCKET + "/" + key_of(clat, clon)) as ds:
                n = ds.width // SUB
                for (y, x) in subs:
                    row = (clat + 1) * SUB - 1 - y      # subtile rows counted from the north edge
                    col = x - clon * SUB
                    a = ds.read([3, 2, 1], window=Window(col * n, row * n, n, n), out_shape=(3, PX, PX),
                                resampling=Resampling.average)
                    out.append((y, x, base.render(a.astype(np.float32))))
            return out
        except rasterio.errors.RasterioIOError as e:
            if "404" in str(e) or "No such file" in str(e) or "does not exist" in str(e):
                return []                       # no composite for this cell (open sea)
            print("retry", clat, clon, e, flush=True)
            out = []
            time.sleep(10 * (i + 1))
    print("FAILED", clat, clon, flush=True)
    return []


def main():
    csv_path, south, outdir = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    workers = int(sys.argv[4]) if len(sys.argv) > 4 else 12
    os.makedirs(outdir, exist_ok=True)
    cells = defaultdict(list)
    for (y, x) in subtiles(csv_path, south):
        cells[(y // SUB, x // SUB)].append((y, x))
    print(f"band {south}: {sum(len(v) for v in cells.values())} subtiles in {len(cells)} cells", flush=True)
    blocks, t0, done = defaultdict(list), time.time(), 0
    with ThreadPoolExecutor(workers) as ex:
        for res in ex.map(build_cell, sorted(cells.items())):
            done += 1
            if done % 50 == 0:
                print(f"{done}/{len(cells)} cells {time.time() - t0:.0f}s", flush=True)
            for y, x, jpg in res:
                if jpg:
                    blocks[(y // SUB // 10 * 10, x // SUB // 10 * 10)].append((y, x, jpg))
    total = 0
    for (bs, bw), items in sorted(blocks.items()):
        items.sort()
        head = len(base.MAGIC) + 4 + 12 * len(items)
        pos, offs = head, []
        for _, _, j in items:
            offs.append(pos); pos += len(j)
        with open(os.path.join(outdir, f"hi-{bs}_{bw}.bin"), "wb") as f:
            f.write(base.MAGIC + struct.pack(">i", len(items)))
            for (y, x, j), o in zip(items, offs):
                f.write(struct.pack(">hhii", y, x, o, len(j)))
            for _, _, j in items:
                f.write(j)
        total += pos
    print(f"band {south}: {len(blocks)} blocks, {sum(len(v) for v in blocks.values())} subtiles, "
          f"{total / 1e6:.0f} MB, {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
