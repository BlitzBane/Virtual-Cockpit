"""Shared helpers for the assets2 offline data pipeline (sections 8a, 8b, 8c, 9).

All scripts write bulky intermediates to WORK (default /workspace/vc-data-work, override with
env VC_DATA_WORK) and final small outputs into the repo (REPO = two levels above this folder).
Every script appends to WORK/logs/<script>.log, including the input versions and fetch dates.
"""
import datetime as _dt
import hashlib
import json
import logging
import os
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
WORK = os.environ.get("VC_DATA_WORK", "/workspace/vc-data-work")
for sub in ("in", "logs", "osm", "out", "dem", "night"):
    os.makedirs(os.path.join(WORK, sub), exist_ok=True)

OURAIRPORTS_BASE = "https://davidmegginson.github.io/ourairports-data/"
PLANET_URL = "https://osm-pds.s3.amazonaws.com/planet-latest.osm.pbf"


def get_logger(name):
    log = logging.getLogger(name)
    if not log.handlers:
        log.setLevel(logging.INFO)
        fmt = logging.Formatter("%(asctime)s %(name)s %(levelname)s %(message)s")
        fh = logging.FileHandler(os.path.join(WORK, "logs", name + ".log"))
        fh.setFormatter(fmt)
        sh = logging.StreamHandler(sys.stdout)
        sh.setFormatter(fmt)
        log.addHandler(fh)
        log.addHandler(sh)
    return log


def utcnow():
    return _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch(url, dest, log, force=False):
    """Download url to dest (skip if present unless force). Records a provenance JSON next to it."""
    meta = dest + ".meta.json"
    if os.path.exists(dest) and os.path.exists(meta) and not force:
        log.info("reuse %s (%s)", dest, json.load(open(meta)).get("fetched_utc"))
        return json.load(open(meta))
    req = urllib.request.Request(url, headers={"User-Agent": "virtual-cockpit-assets2/1.0"})
    with urllib.request.urlopen(req, timeout=300) as r, open(dest + ".part", "wb") as f:
        last_mod = r.headers.get("Last-Modified")
        while True:
            b = r.read(1 << 20)
            if not b:
                break
            f.write(b)
    os.replace(dest + ".part", dest)
    info = {"url": url, "fetched_utc": utcnow(), "last_modified": last_mod,
            "bytes": os.path.getsize(dest), "sha256": sha256(dest)}
    json.dump(info, open(meta, "w"), indent=1)
    log.info("fetched %s -> %s %s", url, dest, info)
    return info


def airport_key(row):
    """Airport key rule (documented in README): icao_code; else gps_code; else ident. Upper-cased."""
    for col in ("icao_code", "gps_code", "ident"):
        v = (row.get(col) or "").strip().upper()
        if v:
            return v, col
    return None, None


def in_scope(row):
    return row["type"] in ("large_airport", "medium_airport") or row.get("scheduled_service") == "yes"
