#!/usr/bin/env python3
"""8a step 2: stream the latest OSM planet (OpenStreetMap on AWS, osm-pds) once and keep only the
data inside the airport clip polygon, without ever storing the ~96 GB planet on disk.

  curl planet-latest.osm.pbf | osmium extract -s simple -p clip.geojson -F pbf - -o airports_clip.osm.pbf

Then, locally (small file, normal two-pass filters):
  osm/aeroway.osm.pbf    every aeroway=* object (+ referenced nodes/ways)
  osm/building.osm.pbf   every building=* object (+ referenced nodes/ways)
Writes osm/planet_info.json (planet URL, ETag, Last-Modified, osmosis replication timestamp).
"""
import json
import os
import subprocess
import urllib.request

from common import WORK, PLANET_URL, get_logger, utcnow

log = get_logger("s8a_02_planet_extract")
OSM = os.path.join(WORK, "osm")


def sh(cmd):
    log.info("run: %s", cmd)
    subprocess.run(cmd, shell=True, check=True, executable="/bin/bash")


def dated_planet(head):
    """osm-pds keeps dated copies (YYYY/planet-YYMMDD.osm.pbf); find the one identical to planet-latest."""
    import re
    year = head["fetched_utc"][:4]
    for y in (year, str(int(year) - 1)):
        url = f"https://osm-pds.s3.amazonaws.com/?list-type=2&prefix={y}/planet-"
        xml = urllib.request.urlopen(url, timeout=60).read().decode()
        for block in xml.split("<Contents>")[1:]:
            key = re.search(r"<Key>(.*?)</Key>", block).group(1)
            etag = re.search(r"<ETag>(.*?)</ETag>", block).group(1).replace("&quot;", '"')
            size = int(re.search(r"<Size>(\d+)</Size>", block).group(1))
            if key.endswith(".osm.pbf") and size == head["bytes"] and etag == head["etag"]:
                d = re.search(r"planet-(\d{6})", key).group(1)
                head["dated_key"] = key
                return f"20{d[:2]}-{d[2:4]}-{d[4:]}"
    return None


def main():
    req = urllib.request.Request(PLANET_URL, method="HEAD")
    with urllib.request.urlopen(req, timeout=60) as r:
        head = {"url": PLANET_URL, "etag": r.headers.get("ETag"), "last_modified": r.headers.get("Last-Modified"),
                "bytes": int(r.headers.get("Content-Length", 0)), "fetched_utc": utcnow()}
    log.info("planet: %s", head)
    clip = os.path.join(OSM, "clip.osm.pbf")
    if not os.path.exists(clip):
        sh(f"set -o pipefail; curl -sSfL --retry 3 '{PLANET_URL}' | "
           f"osmium extract -s simple --set-bounds -p {OSM}/clip.geojson -F pbf - -f pbf -O -o {clip}.part && mv {clip}.part {clip}")
    info = subprocess.run(["osmium", "fileinfo", "-g", "header.option.osmosis_replication_timestamp", clip],
                          capture_output=True, text=True).stdout.strip()
    head["osmosis_replication_timestamp"] = info or None
    head["osm_date"] = info[:10] if info else dated_planet(head)
    head["extract_finished_utc"] = utcnow()
    json.dump(head, open(os.path.join(OSM, "planet_info.json"), "w"), indent=1)
    log.info("planet replication timestamp: %s", info)
    sh(f"osmium tags-filter -O {clip} nwr/aeroway -o {OSM}/aeroway.osm.pbf")
    sh(f"osmium tags-filter -O {clip} nwr/building -o {OSM}/building.osm.pbf")
    for f in ("clip.osm.pbf", "aeroway.osm.pbf", "building.osm.pbf"):
        log.info("%s %.1f MB", f, os.path.getsize(os.path.join(OSM, f)) / 1e6)


if __name__ == "__main__":
    main()
