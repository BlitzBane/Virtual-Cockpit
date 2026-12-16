#!/usr/bin/env python3
"""Section 9: night city lights from the public NASA "Earth at Night" Black Marble 2016 GRAYSCALE maps.

Source (no login): NASA Earth Observatory, "Earth at Night/Black Marble: Flat Map", 2016 Grayscale,
full resolution (500 m, 15 arc-seconds, 86400x43200 global) split into eight 90x90 degree GeoTIFF tiles
A1..D2 (21600x21600 each, 8-bit, stored as 3 identical RGB bands), WGS84 equirectangular.
  https://science.nasa.gov/earth/earth-observatory/earth-at-night/maps/
  https://assets.science.nasa.gov/content/dam/science/esd/eo/images/imagerecords/144000/144897/BlackMarble_2016_<Q>_geo_gray.tif

IMPORTANT: these are tone-mapped DISPLAY images (8-bit, saved from Adobe Photoshop), not radiance.
NASA does not publish the tone curve. The output therefore carries display brightness, not radiance,
and no inverse tone curve or gamma is applied (an inverse would be guesswork).

Conversion per 10x10 degree block:
  1. read the 2400x2400 source pixels of band 1 (240 px per degree; 10 deg = 2400 px exactly);
  2. area-average resample to 1024x1024 (Pillow BOX filter; 1024/2400 = 0.4267, ~0.98 km per pixel);
  3. round to the nearest integer, clip to 0..255, write an 8-bit greyscale PNG.
  So output value = source display value, spatially averaged. No log scaling, no gamma change.
  Blocks whose maximum output value is < MIN_V (2) are treated as "no lights" and skipped.

Outputs: REPO/assets/night/lights_<S|N><lat>_<W|E><lon>.png (south-west corner) and assets/night/index.json.
If the PNG total exceeds 40 MB the script stops and says so (then the blocks go to the release).
"""
import hashlib
import json
import os
import urllib.request

import numpy as np
import rasterio
from PIL import Image
from rasterio.windows import Window

from common import WORK, REPO, get_logger, utcnow

Image.MAX_IMAGE_PIXELS = None
log = get_logger("s9_night_lights_2016")
BASE = "https://assets.science.nasa.gov/content/dam/science/esd/eo/images/imagerecords/144000/144897/"
PAGE = "https://science.nasa.gov/earth/earth-observatory/earth-at-night/maps/"
QUADS = {"A1": (-180, 0), "B1": (-90, 0), "C1": (0, 0), "D1": (90, 0),
         "A2": (-180, -90), "B2": (-90, -90), "C2": (0, -90), "D2": (90, -90)}  # south-west corner
PPD = 240            # source pixels per degree (15 arc-seconds)
SRC = 2400           # source pixels per 10 degree block
OUT = 1024
MIN_V = 2
ND = os.path.join(WORK, "night")


def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for c in iter(lambda: f.read(1 << 20), b""):
            h.update(c)
    return h.hexdigest()


def fetch_tiles():
    meta = {}
    for q in QUADS:
        name = f"BlackMarble_2016_{q}_geo_gray.tif"
        dst = os.path.join(ND, "bm2016_" + q + "_gray.tif")
        url = BASE + name
        req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "virtual-cockpit-assets2/1.0"})
        with urllib.request.urlopen(req, timeout=60) as r:
            size, lm = int(r.headers["Content-Length"]), r.headers.get("Last-Modified")
        if not os.path.exists(dst) or os.path.getsize(dst) != size:
            for attempt in range(5):
                try:
                    urllib.request.urlretrieve(url, dst + ".part")
                    if os.path.getsize(dst + ".part") == size:
                        os.replace(dst + ".part", dst)
                        break
                except Exception as e:  # noqa: BLE001
                    log.warning("download %s failed: %s", name, e)
        meta[q] = {"url": url, "bytes": size, "last_modified": lm, "sha256": sha256(dst)}
        log.info("tile %s: %s", q, meta[q])
    return meta


def quad_for(lat0, lon0):
    for q, (w, s) in QUADS.items():
        if w <= lon0 < w + 90 and s <= lat0 < s + 90:
            return q
    raise ValueError((lat0, lon0))


def name_for(lat0, lon0):
    return (f"lights_{'N' if lat0 >= 0 else 'S'}{abs(lat0):02d}_"
            f"{'E' if lon0 >= 0 else 'W'}{abs(lon0):03d}.png")


def main():
    log.info("start %s; source page %s", utcnow(), PAGE)
    tiles = fetch_tiles()
    out = os.path.join(REPO, "assets", "night")
    os.makedirs(out, exist_ok=True)
    for f in os.listdir(out):
        if f.startswith("lights_") and f.endswith(".png"):
            os.remove(os.path.join(out, f))
    blocks, skipped = [], 0
    ds_cache = {}
    for lat0 in range(-90, 90, 10):
        for lon0 in range(-180, 180, 10):
            q = quad_for(lat0, lon0)
            if q not in ds_cache:
                ds_cache[q] = rasterio.open(os.path.join(ND, "bm2016_" + q + "_gray.tif"))
            ds = ds_cache[q]
            w, s = QUADS[q]
            col = (lon0 - w) * PPD
            row = (s + 90 - lat0 - 10) * PPD
            a = ds.read(1, window=Window(col, row, SRC, SRC))
            img = Image.fromarray(a).resize((OUT, OUT), Image.BOX)
            v = np.clip(np.rint(np.asarray(img, dtype=np.float64)), 0, 255).astype(np.uint8)
            if int(v.max()) < MIN_V:
                skipped += 1
                continue
            fn = name_for(lat0, lon0)
            Image.fromarray(v, mode="L").save(os.path.join(out, fn), optimize=True)
            blocks.append({"file": fn, "sw": [lat0, lon0], "ne": [lat0 + 10, lon0 + 10], "size_deg": 10,
                           "px": [OUT, OUT], "bytes": os.path.getsize(os.path.join(out, fn)),
                           "sha256": sha256(os.path.join(out, fn)), "max": int(v.max()),
                           "mean": round(float(v.mean()), 3), "lit_fraction": round(float((v > 0).mean()), 5),
                           "source_tile": f"BlackMarble_2016_{q}_geo_gray.tif"})
    total = sum(b["bytes"] for b in blocks)
    index = {
        "version": 1,
        "generated_utc": utcnow(),
        "source": {
            "product": "NASA Earth Observatory 'Earth at Night' Black Marble 2016, Grayscale maps, full resolution "
                       "(500 m / 15 arc-second), eight 90x90 degree GeoTIFF tiles A1-D2",
            "year": 2016,
            "page": PAGE,
            "tiles": tiles,
            "licence": "NASA imagery, generally not subject to copyright in the United States "
                       "(https://www.nasa.gov/nasa-brand-center/images-and-media/)",
            "attribution": "NASA Earth Observatory / Black Marble (Suomi NPP VIIRS), 2016",
            "is_radiance": False,
            "data_kind": "tone-mapped 8-bit display image, NOT radiance; NASA does not publish the tone curve. "
                         "Pixel values are display brightness and must not be converted to or read as radiance.",
        },
        "grid": {"projection": "WGS84 equirectangular (EPSG:4326)", "block_size_deg": 10, "block_px": OUT,
                 "px_per_deg": OUT / 10.0, "approx_m_per_px_equator": 111320.0 * 10.0 / OUT,
                 "pixel_registration": "area; block covers [sw_lon, sw_lon+10] x [sw_lat, sw_lat+10]; "
                                       "row 0 = north edge, column 0 = west edge",
                 "naming": "lights_<S|N><lat>_<W|E><lon>.png by south-west corner"},
        "conversion": {
            "steps": ["read band 1 of the 8-bit grayscale source (2400x2400 px per block)",
                      "area-average resample to 1024x1024 (Pillow BOX)",
                      "round to nearest integer, clip 0..255, save 8-bit greyscale PNG"],
            "log_scaling": "none (source is already tone-mapped for display)",
            "gamma": "none applied; output keeps the source display encoding (unknown tone curve)",
            "inverse_tone_curve": "not applied (tone curve unpublished)",
            "skip_rule": f"block skipped when its maximum output value < {MIN_V}",
        },
        "blocks_total": len(blocks),
        "blocks_skipped_no_lights": skipped,
        "bytes_total": total,
        "blocks": blocks,
    }
    with open(os.path.join(out, "index.json"), "w") as f:
        json.dump(index, f, indent=1)
    log.info("blocks written %d, skipped %d, png bytes %d, index bytes %d", len(blocks), skipped, total,
             os.path.getsize(os.path.join(out, "index.json")))
    if total > 40_000_000:
        log.error("PNG total over 40 MB: move blocks to the assets2-data release and commit only index.json")


if __name__ == "__main__":
    main()
