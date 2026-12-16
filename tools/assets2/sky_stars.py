"""Star field and star list from the Yale Bright Star Catalogue (BSC5P via NASA HEASARC), J2000.

  python3 tools/assets2/sky_stars.py <path to heasarc_bsc5p.tdat.gz>

Source table: https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_bsc5p.tdat.gz (see
docs/licences/ASSETS2.md). Writes:
  assets/sky/stars_equirect.png  4096 x 2048 RGB, equirectangular in J2000 equatorial coordinates:
                                 u = ra_deg / 360 (RA increases to the right), v = (90 - dec_deg) / 180 (north up).
  assets/sky/stars.json          every star with V < 5.5: ra_deg, dec_deg, mag, bv_colour (+ hr, name).
Brightness: Gaussian splats whose peak and width grow with flux 10^(-0.4 m); colour from B-V via the Ballesteros
(2012) B-V -> temperature relation and an approximate blackbody RGB fit, desaturated 50 %. Stars with no B-V use 0.6.
"""
import gzip
import hashlib
import json
import math
import os
import sys

import numpy as np
from PIL import Image

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "assets", "sky")
W, H = 4096, 2048
MAG_JSON = 5.5


def load(path):
    lines = gzip.open(path, "rt").read().splitlines()
    fields = [l.split("=", 1)[1].split() for l in lines if l.startswith("line[1]")][0]
    i = lines.index("<DATA>")
    rows = []
    for l in lines[i + 1:]:
        if l.startswith("<END>"):
            break
        d = dict(zip(fields, l.split("|")))
        if not d["vmag"].strip() or not d["ra"].strip():
            continue
        rows.append({
            "hr": int(d["hr"]), "name": " ".join(d["alt_name"].split()) or None,
            "ra_deg": float(d["ra"]), "dec_deg": float(d["dec"]), "mag": float(d["vmag"]),
            "bv_colour": float(d["bv_color"]) if d["bv_color"].strip() else None,
        })
    return rows


def bv_to_rgb(bv):
    bv = min(max(bv, -0.4), 2.0)
    t = 4600.0 * (1.0 / (0.92 * bv + 1.7) + 1.0 / (0.92 * bv + 0.62))   # Ballesteros 2012
    t = t / 100.0                                                       # approximate blackbody -> sRGB fit
    if t <= 66:
        r = 1.0
        g = min(max(0.39008157876901960784 * math.log(t) - 0.63184144378862745098, 0), 1)
        b = 0.0 if t <= 19 else min(max(0.54320678911019607843 * math.log(t - 10) - 1.19625408914, 0), 1)
    else:
        r = min(max(1.29293618606274509804 * (t - 60) ** -0.1332047592, 0), 1)
        g = min(max(1.12989086089529411765 * (t - 60) ** -0.0755148492, 0), 1)
        b = 1.0
    c = np.array([r, g, b])
    c = c / c.max()
    return 0.5 * c + 0.5 * np.ones(3)                                   # desaturate: stars look mostly white


def render(rows):
    img = np.zeros((H, W, 3), np.float32)
    for s in sorted(rows, key=lambda r: -r["mag"]):
        f = 10 ** (-0.4 * (s["mag"] - 6.5))
        peak = 0.10 * f ** 0.5
        sig = 0.55 + 0.32 * math.log10(max(f, 1.0))
        x = s["ra_deg"] / 360.0 * W
        y = (90.0 - s["dec_deg"]) / 180.0 * H
        sx = sig / max(math.cos(math.radians(s["dec_deg"])), 1.0 / 16)
        sy = sig
        rx, ry = int(3 * sx) + 2, int(3 * sy) + 2
        yy = np.arange(int(y) - ry, int(y) + ry + 1)
        xx = np.arange(int(x) - rx, int(x) + rx + 1)
        gy = np.exp(-0.5 * ((yy + 0.5 - y) / sy) ** 2)
        gx = np.exp(-0.5 * ((xx + 0.5 - x) / sx) ** 2)
        k = (gy[:, None] * gx[None, :]) * peak
        col = bv_to_rgb(s["bv_colour"] if s["bv_colour"] is not None else 0.6)
        yy = np.clip(yy, 0, H - 1)
        xx = np.mod(xx, W)                                               # wrap in RA
        img[np.ix_(yy, xx)] += k[..., None] * col[None, None, :]
    img = 1 - np.exp(-img * 1.6)                                         # soft clip
    return img


def main(src):
    rows = load(src)
    os.makedirs(OUT, exist_ok=True)
    img = render(rows)
    Image.fromarray(np.round(np.clip(img, 0, 1) * 255).astype(np.uint8), "RGB").save(os.path.join(OUT, "stars_equirect.png"), optimize=True)
    bright = [r for r in rows if r["mag"] < MAG_JSON]
    bright.sort(key=lambda r: r["mag"])
    sha = hashlib.sha256(open(src, "rb").read()).hexdigest()
    doc = {
        "schema": "vc.sky.stars.v1",
        "source": {"catalogue": "Bright Star Catalogue, 5th Revised Ed. (preliminary, BSC5P), Hoffleit & Warren 1991",
                   "url": "https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_bsc5p.tdat.gz",
                   "doc_url": "https://heasarc.gsfc.nasa.gov/W3Browse/star-catalog/bsc5p.html",
                   "sha256": sha, "fetched": "2026-12-16"},
        "frame": "J2000 equatorial (catalogue ra/dec fields, epoch and equinox J2000); proper motion not applied",
        "fields": {"ra_deg": "right ascension, degrees", "dec_deg": "declination, degrees", "mag": "V magnitude",
                   "bv_colour": "B-V colour index (null when the catalogue has none)", "hr": "BSC (HR) number",
                   "name": "Bayer/Flamsteed designation from the catalogue"},
        "mag_limit": MAG_JSON,
        "count": len(bright),
        "stars": [{"hr": r["hr"], "name": r["name"], "ra_deg": round(r["ra_deg"], 4), "dec_deg": round(r["dec_deg"], 4),
                   "mag": r["mag"], "bv_colour": r["bv_colour"]} for r in bright],
    }
    with open(os.path.join(OUT, "stars.json"), "w") as fh:
        json.dump(doc, fh, separators=(",", ":"))
    print("stars in image", len(rows), "in json", len(bright))


if __name__ == "__main__":
    main(sys.argv[1])
