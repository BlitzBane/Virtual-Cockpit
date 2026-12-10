#!/usr/bin/env python3
"""
Worldwide terrain tiles for Virtual Cockpit from ETOPO 2022 30-arc-second surface elevation
(NOAA NCEI, public domain; land mostly from Copernicus GLO-30).

Each output cell is the MAXIMUM of 2 x 2 source cells (60 arc-seconds, about 1.85 km), which is
conservative for MORA-style values and terrain colours. Tiles are 10 x 10 degrees:
  dem60-<south>_<west>.bin = gzip of 600 x 600 big-endian int16 metres, rows north -> south,
  columns west -> east; sea and below-sea-level land are stored as 0.
All-sea tiles are skipped; dem60-index.json lists the tiles that exist.

Usage: build_dem.py <ETOPO_2022_v1_30s_N90W180_surface.nc> <out dir>
"""
import gzip, json, os, sys, time
import h5py
import numpy as np

TILE = 10
OUT_RES = 60           # cells per degree


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    f = h5py.File(src, "r")
    print("variables:", list(f.keys()))
    z = f["z"]
    lat = f["lat"][:]
    lon = f["lon"][:]
    print("z", z.shape, z.dtype, "lat", lat[0], "..", lat[-1], "lon", lon[0], "..", lon[-1])
    ny, nx = z.shape
    per_deg = int(round(ny / 180))          # 120 at 30"
    k = per_deg // OUT_RES                    # 2
    lat_asc = lat[0] < lat[-1]
    tiles = []
    t0 = time.time()
    for south in range(-90, 90, TILE):
        north = south + TILE
        # Row range in the source for [south, north).
        if lat_asc:
            r0, r1 = (south + 90) * per_deg, (north + 90) * per_deg
            band = z[r0:r1, :][::-1, :]       # make rows north -> south
        else:
            r0, r1 = (90 - north) * per_deg, (90 - south) * per_deg
            band = z[r0:r1, :]
        band = np.asarray(band, dtype=np.float32)
        h, w = band.shape
        band = band.reshape(h // k, k, w // k, k).max(axis=(1, 3))     # max pool -> 60"
        band = np.clip(np.nan_to_num(band, nan=0.0), 0, 9000).round().astype(">i2")
        cols_per_tile = TILE * OUT_RES
        for west in range(-180, 180, TILE):
            c0 = (west + 180) * OUT_RES
            t = band[:, c0:c0 + cols_per_tile]
            if t.max() <= 0:
                continue
            name = f"dem60-{south}_{west}.bin"
            with gzip.open(os.path.join(out, name), "wb", compresslevel=9) as g:
                g.write(t.tobytes())
            tiles.append({"s": south, "w": west, "max": int(t.max())})
        print(f"band {south}..{north}: {len(tiles)} tiles so far, {time.time() - t0:.0f} s", flush=True)
    with open(os.path.join(out, "dem60-index.json"), "w") as g:
        json.dump({"source": "ETOPO 2022 30s surface (NOAA NCEI, public domain), 60 arc-second max",
                   "tile": TILE, "res": OUT_RES, "tiles": [f"{t['s']}_{t['w']}" for t in tiles]}, g, separators=(",", ":"))
    total = sum(os.path.getsize(os.path.join(out, f"dem60-{t['s']}_{t['w']}.bin")) for t in tiles)
    print(f"tiles: {len(tiles)}, total {total / 1e6:.0f} MB")
    for name, la, lo in (("Everest", 27.988, 86.925), ("Chennai", 13.0, 80.17), ("Denver", 39.74, -104.99), ("Alps Mont Blanc", 45.833, 6.865)):
        s, w = int(np.floor(la / TILE) * TILE), int(np.floor(lo / TILE) * TILE)
        p = os.path.join(out, f"dem60-{s}_{w}.bin")
        if not os.path.exists(p):
            print(name, "no tile"); continue
        a = np.frombuffer(gzip.open(p).read(), dtype=">i2").reshape(TILE * OUT_RES, TILE * OUT_RES)
        r = int((s + TILE - la) * OUT_RES); c = int((lo - w) * OUT_RES)
        print(f"{name}: {a[r, c] * 3.28084:.0f} ft")


if __name__ == "__main__":
    main()
