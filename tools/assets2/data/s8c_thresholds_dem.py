#!/usr/bin/env python3
"""8c: runway threshold elevations from Copernicus DEM.

Input : REPO/data/ourairports_clean/runways.csv (8b), WORK/in/airports.csv (for the airport key)
DEM   : Copernicus DEM GLO-30 COGs, public AWS bucket s3://copernicus-dem-30m (no sign-in), with
        GLO-90 (s3://copernicus-dem-90m) where a GLO-30 tile does not exist. Only the 1x1 degree
        tiles that contain a threshold are opened, and only the internal COG blocks around each
        threshold are fetched (HTTP range reads through GDAL /vsicurl/), never whole tiles.
        Sampling: nearest pixel (pixel-is-area centre). Heights are EGM2008 geoid heights (~MSL)
        of the DSM surface.
Output: REPO/data/thresholds.csv  icao,runway,lat,lon,elev_m,elev_ft,dem,note
        icao = airport key (icao_code, else gps_code, else ident); dem = glo30|glo90|none.
        note: blank, "closed", "displaced_threshold_ft=<n> (sampled at runway end)",
              "ourairports_elev_ft=<n> differs by <d> ft" when |DEM - OurAirports| > 100 ft, or "no_dem_tile".
"""
import csv
import json
import math
import os
import urllib.request
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor

os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
os.environ.setdefault("CPL_VSIL_CURL_ALLOWED_EXTENSIONS", ".tif")
os.environ.setdefault("GDAL_HTTP_MAX_RETRY", "4")
os.environ.setdefault("GDAL_HTTP_RETRY_DELAY", "2")
import rasterio  # noqa: E402

from common import WORK, REPO, get_logger, airport_key, utcnow  # noqa: E402

log = get_logger("s8c_thresholds_dem")
B30 = "https://copernicus-dem-30m.s3.amazonaws.com/"
B90 = "https://copernicus-dem-90m.s3.amazonaws.com/"


def tile_name(lat, lon, res):
    la, lo = math.floor(lat), math.floor(lon)
    ns = f"N{la:02d}" if la >= 0 else f"S{-la:02d}"
    ew = f"E{lo:03d}" if lo >= 0 else f"W{-lo:03d}"
    return f"Copernicus_DSM_COG_{res}_{ns}_00_{ew}_00_DEM"


def tile_list(base, log_name):
    path = os.path.join(WORK, "dem", log_name)
    if not os.path.exists(path):
        urllib.request.urlretrieve(base + "tileList.txt", path)
    return set(x.strip() for x in open(path) if x.strip())


def sample_tile(args):
    url, pts = args
    out = {}
    try:
        with rasterio.open("/vsicurl/" + url) as ds:
            for (i, lat, lon), v in zip(pts, ds.sample([(lon, lat) for _, lat, lon in pts], indexes=1)):
                val = float(v[0])
                out[i] = None if (ds.nodata is not None and val == ds.nodata) or val < -1000 else val
    except Exception as e:  # noqa: BLE001
        log.warning("tile %s failed: %s", url, e)
    return out


def main():
    airports = {r["ident"]: r for r in csv.DictReader(open(os.path.join(WORK, "in", "airports.csv"), encoding="utf-8"))}
    t30, t90 = tile_list(B30, "tileList_30m.txt"), tile_list(B90, "tileList_90m.txt")
    log.info("GLO-30 tiles listed %d, GLO-90 tiles listed %d (fetched %s)", len(t30), len(t90), utcnow())
    pts = []
    for r in csv.DictReader(open(os.path.join(REPO, "data", "ourairports_clean", "runways.csv"), encoding="utf-8")):
        a = airports.get(r["airport_ident"])
        key = airport_key(a)[0] if a else r["airport_ident"]
        for end in ("le", "he"):
            try:
                lat, lon = float(r[end + "_latitude_deg"]), float(r[end + "_longitude_deg"])
            except ValueError:
                continue
            notes = []
            if r["closed"] == "1":
                notes.append("closed")
            if (r[end + "_displaced_threshold_ft"] or "0") not in ("", "0"):
                notes.append(f"displaced_threshold_ft={r[end + '_displaced_threshold_ft']} (sampled at runway end)")
            pts.append({"icao": key, "runway": r[end + "_ident"], "lat": lat, "lon": lon,
                        "oa_elev": r[end + "_elevation_ft"], "notes": notes})
    log.info("threshold points: %d", len(pts))
    jobs = defaultdict(list)
    dem_of = {}
    for i, p in enumerate(pts):
        n30 = tile_name(p["lat"], p["lon"], "10")
        n90 = tile_name(p["lat"], p["lon"], "30")
        if n30 in t30:
            jobs[(B30 + f"{n30}/{n30}.tif", "glo30")].append((i, p["lat"], p["lon"]))
        elif n90 in t90:
            jobs[(B90 + f"{n90}/{n90}.tif", "glo90")].append((i, p["lat"], p["lon"]))
        else:
            dem_of[i] = ("none", None)
    log.info("tiles to read: %d", len(jobs))
    keys = list(jobs)
    with ThreadPoolExecutor(8) as ex:
        for (url, dem), res in zip(keys, ex.map(sample_tile, [(k[0], jobs[k]) for k in keys])):
            for i, v in res.items():
                dem_of[i] = (dem, v)
    with open(os.path.join(REPO, "data", "thresholds.csv"), "w", newline="", encoding="utf-8") as fo:
        w = csv.writer(fo)
        w.writerow(["icao", "runway", "lat", "lon", "elev_m", "elev_ft", "dem", "note"])
        nn = 0
        for i, p in enumerate(pts):
            dem, v = dem_of.get(i, ("none", None))
            notes = list(p["notes"])
            if v is None:
                dem = "none" if dem == "none" else dem
                notes.append("no_dem_tile" if dem == "none" else "dem_nodata")
                nn += 1
                em = ef = ""
            else:
                em, ef = f"{v:.1f}", f"{v / 0.3048:.0f}"
                try:
                    oa = float(p["oa_elev"])
                    if abs(oa - v / 0.3048) > 100:
                        notes.append(f"ourairports_elev_ft={p['oa_elev']} differs by {v / 0.3048 - oa:+.0f} ft")
                except ValueError:
                    pass
            w.writerow([p["icao"], p["runway"], f"{p['lat']:.6f}", f"{p['lon']:.6f}", em, ef, dem, "; ".join(notes)])
    c = defaultdict(int)
    for d, _ in dem_of.values():
        c[d] += 1
    log.info("written %d rows; by dem %s; without elevation %d; finished %s", len(pts), dict(c), nn, utcnow())


if __name__ == "__main__":
    main()
