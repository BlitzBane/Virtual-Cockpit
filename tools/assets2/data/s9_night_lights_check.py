#!/usr/bin/env python3
"""Section 9: night city lights from NASA Black Marble VNP46A4 (VIIRS DNB annual composite, public domain).

STATUS (16 Dec 2026): SKIPPED. Both allowed sources need a sign-in for the actual files:
  * NASA LAADS DAAC (VNP46A4 collection 5200): the directory listing is public, but every .h5 file
    download answers HTTP 303 to NASA Earthdata Login (urs.earthdata.nasa.gov). Needs a free
    NASA Earthdata account and an app/bearer token (EARTHDATA_TOKEN).
  * Earth Observation Group VIIRS annual VNL v2.2 (eogdata.mines.edu): redirects to the EOG Keycloak
    sign-in (eogauth.mines.edu). Needs a free EOG account.
This script re-checks access and, if EARTHDATA_TOKEN is set, builds the blocks:

  EARTHDATA_TOKEN=... python s9_night_lights_check.py --year 2024

Pipeline (when a token is available; NOT yet run end to end):
  - VNP46A4 tiles are 10x10 degree lat/lon tiles hHHvVV (2400x2400 px, 15 arc-seconds); SW corner =
    (lat 80 - 10*VV, lon -180 + 10*HH). Field: AllAngle_Composite_Snow_Free (nW cm-2 sr-1, scale 0.1,
    fill 65535).
  - Block-average to 1024x1024, value = 255 * (log10(1 + R) / log10(1 + 1000)) ** (1 / 2.2), R clipped
    to [0, 1000]; i.e. log-scaled radiance with display gamma 2.2 (decode: R = 10 ** ((v/255) ** 2.2 *
    log10(1001)) - 1).
  - Skip blocks whose maximum 8-bit value is < 8 (no lights). Write assets/night/lights_<S|N><lat>_<W|E><lon>.png
    + assets/night/index.json; if the total exceeds 40 MB, upload to the assets2-data release instead.
"""
import argparse
import json
import os
import sys
import urllib.error
import urllib.request

from common import WORK, REPO, get_logger, utcnow

log = get_logger("s9_night_lights")
LAADS = "https://ladsweb.modaps.eosdis.nasa.gov/archive/allData/5200/VNP46A4/{year}/001"
EOG = "https://eogdata.mines.edu/nighttime_light/annual/v22/2023/"
R_MAX, GAMMA, MIN_V = 1000.0, 2.2, 8


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def status(url, token=None):
    op = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, headers={"User-Agent": "virtual-cockpit-assets2/1.0", "Range": "bytes=0-0"})
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with op.open(req, timeout=60) as r:
            return r.status, r.headers.get("Location")
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get("Location")


def check(year, token):
    lst = json.load(urllib.request.urlopen(LAADS.format(year=year) + ".json", timeout=60))
    files = [c for c in lst.get("content", []) if c["name"].endswith(".h5")]
    s, loc = status(files[0]["downloadsLink"], token) if files else (None, None)
    e, eloc = status(EOG)
    res = {"checked_utc": utcnow(), "year": year, "laads_listing_files": len(files),
           "laads_file_status": s, "laads_redirect": loc, "eog_status": e, "eog_redirect": eloc}
    log.info("access check: %s", res)
    return res, files


def build(year, token, files):
    import h5py
    import numpy as np
    from PIL import Image
    out = os.path.join(REPO, "assets", "night")
    os.makedirs(out, exist_ok=True)
    index = []
    for f in files:
        name = f["name"]  # VNP46A4.A2024001.h00v01.002.<prod>.h5
        hv = name.split(".")[2]
        h, v = int(hv[1:3]), int(hv[4:6])
        lat0, lon0 = 80 - 10 * v, -180 + 10 * h
        dst = os.path.join(WORK, "night", name)
        if not os.path.exists(dst):
            req = urllib.request.Request(f["downloadsLink"], headers={"Authorization": "Bearer " + token})
            with urllib.request.urlopen(req, timeout=600) as r, open(dst + ".part", "wb") as fo:
                fo.write(r.read())
            os.replace(dst + ".part", dst)
        with h5py.File(dst, "r") as hf:
            ds = hf["HDFEOS/GRIDS/VIIRS_Grid_DNB_2d/Data Fields/AllAngle_Composite_Snow_Free"]
            a = ds[()].astype("float64")
        a[a == 65535] = 0
        a *= 0.1
        img = Image.fromarray(a.astype("float32"), mode="F").resize((1024, 1024), Image.BOX)
        r = np.clip(np.asarray(img, dtype="float64"), 0, R_MAX)
        val = np.round(255 * (np.log10(1 + r) / np.log10(1 + R_MAX)) ** (1 / GAMMA)).astype("uint8")
        if val.max() < MIN_V:
            continue
        fn = f"lights_{'N' if lat0 >= 0 else 'S'}{abs(lat0):02d}_{'E' if lon0 >= 0 else 'W'}{abs(lon0):03d}.png"
        Image.fromarray(val, mode="L").save(os.path.join(out, fn.lower() if False else fn), optimize=True)
        index.append({"file": fn, "sw": [lat0, lon0], "size_deg": 10, "px": 1024,
                      "bytes": os.path.getsize(os.path.join(out, fn)), "source": name})
    json.dump({"version": 1, "product": f"NASA Black Marble VNP46A4 collection 2, annual {year}, AllAngle_Composite_Snow_Free",
               "encoding": {"r_max_nw_cm2_sr": R_MAX, "gamma": GAMMA,
                            "decode": "R = 10**(((v/255)**2.2) * log10(1001)) - 1"},
               "blocks": index}, open(os.path.join(out, "index.json"), "w"), indent=1)
    log.info("blocks written: %d, bytes %d", len(index), sum(b["bytes"] for b in index))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--year", type=int, default=2024)
    a = ap.parse_args()
    token = os.environ.get("EARTHDATA_TOKEN")
    res, files = check(a.year, token)
    json.dump(res, open(os.path.join(WORK, "night", "access_check.json"), "w"), indent=1)
    if res["laads_file_status"] not in (200, 206) or not token:
        log.warning("Section 9 skipped: VNP46A4 file download needs NASA Earthdata Login (status %s -> %s); "
                    "EOG needs an EOG account (status %s -> %s).", res["laads_file_status"], res["laads_redirect"],
                    res["eog_status"], res["eog_redirect"])
        sys.exit(2)
    build(a.year, token, files)


if __name__ == "__main__":
    main()
