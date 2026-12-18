#!/usr/bin/env python3
"""
Detailed terrain patches around every large airport for the 3D spot view, from Copernicus GLO-30
(AWS open data, 30 m), GLO-90 where GLO-30 has no tile. Average heights (the surface as it is),
not the per-cell maxima of the terrain-dem60 tiles, which stay as they are for MORA and TAWS.

Each airport gets two grids centred on its reference point:
  near: 1 arc-second posts (~30 m), 253 x 253 (about 7.8 km across)
  mid:  3 arc-second posts (~90 m, a 3 x 3 average of GLO-30), 301 x 301 (about 28 km across)
Heights in quarter metres (int16 big-endian), rows north -> south, columns west -> east.

Output: hi30-<south>_<west>.bin blocks (10-degree squares, gzip members back to back) and
hi30-index.json: {"airports": {ident: [lat, lon, block, offset, length, source]}, ...}.
The phone fetches one airport with an HTTP Range request.

Copernicus DEM licence requires: "produced using Copernicus WorldDEM-30 (c) DLR e.V. 2010-2014 and
(c) Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA;
all rights reserved".

Usage: build_hi30.py <airports.csv> <glo30 tileList.txt> <glo90 tileList.txt> <out dir>
"""
import csv, gzip, json, math, os, struct, sys, time
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import rasterio
from rasterio.windows import Window

os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
os.environ.setdefault("CPL_VSIL_CURL_ALLOWED_EXTENSIONS", ".tif")
os.environ.setdefault("GDAL_HTTP_MAX_RETRY", "5")
os.environ.setdefault("GDAL_HTTP_RETRY_DELAY", "2")
os.environ.setdefault("VSI_CACHE", "TRUE")

SOURCES = [  # (label, bucket, name code), best first
    ("glo30", "https://copernicus-dem-30m.s3.amazonaws.com/", "10"),
    ("glo90", "https://copernicus-dem-90m.s3.amazonaws.com/", "30"),
]
NEAR = (1, 126)   # step arc-seconds, posts each side of the centre
MID = (3, 150)
MAGIC = b"VCH1"


def tile_name(code, la, lo):
    return "Copernicus_DSM_COG_%s_%s%02d_00_%s%03d_00_DEM" % (
        code, "N" if la >= 0 else "S", abs(la), "E" if lo >= 0 else "W", abs(lo))


def load_list(path):
    with open(path) as f:
        return {l.strip().split("/")[0] for l in f if l.strip()}


def grid_spec(lat, lon, step_as, half):
    s = step_as / 3600.0
    north = round(lat / s) * s + half * s
    west = round(lon / s) * s - half * s
    return north, west, s, 2 * half + 1


def read_tile(url, lats, lons, box):
    """Bilinear heights at the grid points inside one tile (box = 3x3 mean first)."""
    with rasterio.open("/vsicurl/" + url) as ds:
        t = ds.transform
        cols = (lons - t.c) / t.a - 0.5
        rows = (lats - t.f) / t.e - 0.5
        c0 = max(0, int(math.floor(cols.min())) - 2); c1 = min(ds.width, int(math.ceil(cols.max())) + 3)
        r0 = max(0, int(math.floor(rows.min())) - 2); r1 = min(ds.height, int(math.ceil(rows.max())) + 3)
        a = ds.read(1, window=Window(c0, r0, c1 - c0, r1 - r0)).astype(np.float32)
        nd = ds.nodata
    if nd is not None:
        a[a == nd] = np.nan
    a[a < -1000] = np.nan
    if box:
        p = np.pad(a, 1, mode="edge")
        a = sum(p[i:i + a.shape[0], j:j + a.shape[1]] for i in range(3) for j in range(3)) / 9.0
    rr = np.clip(rows - r0, 0, a.shape[0] - 1.001); cc = np.clip(cols - c0, 0, a.shape[1] - 1.001)
    ri = np.floor(rr).astype(int); ci = np.floor(cc).astype(int)
    fr = (rr - ri)[:, None]; fc = (cc - ci)[None, :]
    g = lambda i, j: a[np.ix_(i, j)]
    return (g(ri, ci) * (1 - fr) * (1 - fc) + g(ri, ci + 1) * (1 - fr) * fc +
            g(ri + 1, ci) * fr * (1 - fc) + g(ri + 1, ci + 1) * fr * fc)


def build_grid(lists, north, west, step, n, box):
    lats = north - np.arange(n) * step
    lons = west + np.arange(n) * step
    out = np.full((n, n), np.nan, np.float32)
    used = set()
    for la in range(int(math.floor(lats.min())), int(math.floor(lats.max())) + 1):
        rsel = np.where((lats >= la) & (lats < la + 1))[0]
        if rsel.size == 0:
            continue
        for lo in range(int(math.floor(lons.min())), int(math.floor(lons.max())) + 1):
            csel = np.where((lons >= lo) & (lons < lo + 1))[0]
            if csel.size == 0 or lo < -180 or lo > 179:
                continue
            for (label, base, code), names in zip(SOURCES, lists):
                name = tile_name(code, la, lo)
                if name not in names:
                    continue
                for attempt in range(4):
                    try:
                        v = read_tile(f"{base}{name}/{name}.tif", lats[rsel], lons[csel], box)
                        break
                    except Exception as e:  # network hiccup: retry, then give up on this source
                        if attempt == 3:
                            print("  read failed", name, e, flush=True); v = None
                        time.sleep(3 * (attempt + 1))
                if v is None:
                    continue
                cur = out[np.ix_(rsel, csel)]
                m = np.isnan(cur)
                cur[m] = v[m]
                out[np.ix_(rsel, csel)] = cur
                used.add(label)
                if not np.isnan(cur).any():
                    break
    # No tile in either set = open sea (Copernicus publishes land tiles only).
    out[np.isnan(out)] = 0.0
    return out, used


def build_airport(a, lists):
    lat, lon = a["lat"], a["lon"]
    blobs = [MAGIC, struct.pack(">hh", 1, 2)]
    used = set()
    for step_as, half in (NEAR, MID):
        north, west, step, n = grid_spec(lat, lon, step_as, half)
        h, u = build_grid(lists, north, west, step, n, box=step_as > 1)
        used |= u
        blobs.append(struct.pack(">ddii", north, west, step_as, n))
        blobs.append(np.clip(np.round(h * 4), -32768, 32767).astype(">i2").tobytes())
    if not used:
        return None
    src = "glo30" if used == {"glo30"} else ("glo90" if used == {"glo90"} else "glo30+glo90")
    return gzip.compress(b"".join(blobs), 6), src


def main():
    apt_csv, l30, l90, out = sys.argv[1:5]
    os.makedirs(out, exist_ok=True)
    lists = [load_list(l30), load_list(l90)]
    airports = []
    with open(apt_csv, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            if r["type"] != "large_airport":
                continue
            try:
                airports.append({"id": r["ident"], "lat": float(r["latitude_deg"]), "lon": float(r["longitude_deg"])})
            except ValueError:
                pass
    print(len(airports), "large airports", flush=True)
    t0 = time.time()
    results = {}

    def job(a):
        try:
            return a, build_airport(a, lists)
        except Exception as e:
            print("  failed", a["id"], e, flush=True)
            return a, None

    with ThreadPoolExecutor(24) as ex:
        for k, (a, r) in enumerate(ex.map(job, airports)):
            if r is not None:
                results[a["id"]] = (a, r)
            if k % 50 == 0:
                print(f"{k}/{len(airports)} {time.time() - t0:.0f}s", flush=True)
    blocks = {}
    for ident, (a, (blob, src)) in sorted(results.items()):
        b = "%d_%d" % (math.floor(a["lat"] / 10) * 10, math.floor(a["lon"] / 10) * 10)
        blocks.setdefault(b, []).append((ident, a, blob, src))
    index = {}
    for b, items in blocks.items():
        off = 0
        with open(os.path.join(out, f"hi30-{b}.bin"), "wb") as f:
            for ident, a, blob, src in items:
                f.write(blob)
                index[ident] = [round(a["lat"], 6), round(a["lon"], 6), f"hi30-{b}.bin", off, len(blob), src]
                off += len(blob)
    with open(os.path.join(out, "hi30-index.json"), "w") as f:
        json.dump({"source": "Copernicus GLO-30 (GLO-90 where no GLO-30 tile), average heights",
                   "version": 1, "units_m": 0.25, "near": {"step_as": NEAR[0], "n": 2 * NEAR[1] + 1},
                   "mid": {"step_as": MID[0], "n": 2 * MID[1] + 1}, "airports": index}, f, separators=(",", ":"))
    total = sum(len(r[1][0]) for r in results.values())
    print(f"{len(index)} airports in {len(blocks)} blocks, {total / 1e6:.0f} MB, {time.time() - t0:.0f}s")


if __name__ == "__main__":
    main()
