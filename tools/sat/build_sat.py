#!/usr/bin/env python3
"""Satellite imagery cells for the 3D spot view.

Source: ESA WorldCover Sentinel-2 RGBNIR yearly median composite 2021 (CC BY 4.0),
public bucket s3://esa-worldcover-s2 (no sign-in). Each 1x1 degree COG is read at an
overview into a SIZE x SIZE true-colour JPEG (north up, west left). Pixels with no data
(sea, persistent cloud or snow masks) are pure black so the app falls back to its own tint.

Cells are packed into 10x10 degree blocks "sat-<south>_<west>.bin" (big-endian):
  b"VCSAT1\\0\\0", int32 count, count x (int16 lat, int16 lon, int32 offset, int32 length),
  then the JPEG bytes. offset is from the start of the file, so the app can fetch the header
  and then one cell with an HTTP Range request.

usage: build_sat.py <band south, multiple of 10> <out dir> [workers]
"""
import io, os, re, struct, sys, time, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import rasterio
from rasterio.enums import Resampling
from PIL import Image, ImageEnhance

BUCKET = "https://esa-worldcover-s2.s3.eu-central-1.amazonaws.com"
PREFIX = "rgbnir/2021/"
SIZE = int(os.environ.get("SAT_SIZE", "1024"))
QUALITY = 78
MAGIC = b"VCSAT1\0\0"

os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
os.environ.setdefault("GDAL_HTTP_MAX_RETRY", "5")
os.environ.setdefault("GDAL_HTTP_RETRY_DELAY", "3")
os.environ.setdefault("CPL_VSIL_CURL_ALLOWED_EXTENSIONS", ".tif")


def lat_folder(lat):
    return f"N{lat:02d}" if lat >= 0 else f"S{-lat:02d}"


def list_keys(lat):
    keys, token = [], None
    while True:
        url = f"{BUCKET}/?list-type=2&prefix={PREFIX}{lat_folder(lat)}/&max-keys=1000"
        if token:
            url += "&continuation-token=" + urllib.parse.quote(token)
        for i in range(5):
            try:
                xml = urllib.request.urlopen(url, timeout=60).read().decode()
                break
            except Exception as e:  # noqa: BLE001
                print("list retry", lat, e, flush=True)
                time.sleep(5 * (i + 1))
        else:
            raise RuntimeError(f"listing failed for {lat}")
        keys += re.findall(r"<Key>([^<]+S2RGBNIR\.tif)</Key>", xml)
        m = re.search(r"<NextContinuationToken>([^<]+)</NextContinuationToken>", xml)
        if not m:
            return keys
        token = m.group(1)


def cell_of(key):
    m = re.search(r"_([NS])(\d\d)([EW])(\d\d\d)_S2RGBNIR", key)
    lat = int(m.group(2)) * (1 if m.group(1) == "N" else -1)
    lon = int(m.group(4)) * (1 if m.group(3) == "E" else -1)
    return lat, lon


def render(a):
    """a: float32 (3, h, w) R, G, B surface reflectance x 10000."""
    nod = a.sum(0) == 0
    if nod.all():
        return None
    off = np.array([300, 380, 480], np.float32)[:, None, None]
    x = np.clip((a - off) / 1500.0, 0, 1) ** (1 / 1.25)
    img = Image.fromarray((x * 255).astype(np.uint8).transpose(1, 2, 0))
    img = ImageEnhance.Color(img).enhance(1.35)
    arr = np.array(img)
    # Keep real pixels off pure black so the app's "no data" test only hits masked pixels.
    dark = (arr.max(2) < 14) & ~nod
    arr[dark] = np.maximum(arr[dark], 14)
    arr[nod] = 0
    buf = io.BytesIO()
    Image.fromarray(arr).save(buf, "JPEG", quality=QUALITY, optimize=True)
    return buf.getvalue()


def build(key):
    lat, lon = cell_of(key)
    for i in range(4):
        try:
            with rasterio.open("/vsicurl/" + BUCKET + "/" + key) as ds:
                a = ds.read([3, 2, 1], out_shape=(3, SIZE, SIZE), resampling=Resampling.average)
            return lat, lon, render(a.astype(np.float32))
        except Exception as e:  # noqa: BLE001
            print("retry", key, e, flush=True)
            time.sleep(10 * (i + 1))
    print("FAILED", key, flush=True)
    return lat, lon, None


def main():
    south, out = int(sys.argv[1]), sys.argv[2]
    workers = int(sys.argv[3]) if len(sys.argv) > 3 else 8
    os.makedirs(out, exist_ok=True)
    keys = []
    for lat in range(south, south + 10):
        if -90 <= lat < 90:
            keys += list_keys(lat)
    print(f"band {south}: {len(keys)} cells", flush=True)
    blocks, done, t0 = {}, 0, time.time()
    with ThreadPoolExecutor(workers) as ex:
        for lat, lon, jpg in ex.map(build, keys):
            done += 1
            if done % 100 == 0:
                print(f"{done}/{len(keys)} {time.time() - t0:.0f}s", flush=True)
            if jpg:
                blocks.setdefault((lat // 10 * 10, lon // 10 * 10), []).append((lat, lon, jpg))
    total = 0
    for (bs, bw), cells in sorted(blocks.items()):
        cells.sort()
        head = len(MAGIC) + 4 + 12 * len(cells)
        offs, pos = [], head
        for _, _, j in cells:
            offs.append(pos)
            pos += len(j)
        with open(os.path.join(out, f"sat-{bs}_{bw}.bin"), "wb") as f:
            f.write(MAGIC + struct.pack(">i", len(cells)))
            for (la, lo, j), o in zip(cells, offs):
                f.write(struct.pack(">hhii", la, lo, o, len(j)))
            for _, _, j in cells:
                f.write(j)
        total += pos
    print(f"band {south}: {len(blocks)} blocks, {sum(len(c) for c in blocks.values())} cells, "
          f"{total / 1e6:.0f} MB, {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
