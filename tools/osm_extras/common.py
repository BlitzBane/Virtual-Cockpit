"""Shared rules for the OSM scenery extras: tag -> kind mapping, height parsing, coordinate output.

Kind ids are asset ids from assets/kit/manifest.json (grok/assets2, landmark + airport categories) and
follow the table in docs/research/osm-landmark-mapping.md (the manifest's "osm_mapping" document).
Tag-based exclusions from that document are applied here; size minimums ("minimum to place") are NOT,
so the app can apply them using the footprint / height_m it gets.
"""
import math
import re

OSM_SOURCE = "https://osm-pds.s3.amazonaws.com/2026/planet-261207.osm.pbf"
OSM_DATE = "2026-12-07"
ATTRIBUTION = "\u00a9 OpenStreetMap contributors, ODbL 1.0 (https://www.openstreetmap.org/copyright)"
LICENCE = "ODbL-1.0"
RELEASE = "osm-extras"

LINEAR_KINDS = {"bridge_cable_stay_span", "bridge_truss_span", "dam_wall_segment"}
EXTRAS_KINDS = [
    "hangar_large", "hangar_small", "atc_radar_dome", "cooling_tower", "monument_tower", "chimney",
    "water_tower", "lighthouse", "oil_tank", "fuel_farm_tank", "container_crane",
    "wind_turbine_tower_nacelle", "stadium_large", "stadium_small", "worship_dome", "worship_spire",
    "worship_tiered_roof", "bridge_cable_stay_span", "bridge_truss_span", "dam_wall_segment",
    "container_stack", "power_plant_hall",
]
WOODS_KINDS = ["wood", "forest", "tree_row", "tree"]

# Size-based choice between two assets of one type (VC rule, documented in OSM-EXTRAS-SUMMARY.md)
HANGAR_LARGE_MIN_LONG_SIDE_M = 48.0     # geometric mean of hangar_small (25.2 m) and hangar_large (90.8 m) long sides
STADIUM_LARGE_MIN_LONG_SIDE_M = 220.0   # osm-landmark-mapping.md
STADIUM_LARGE_MIN_CAPACITY = 30000      # osm-landmark-mapping.md


def _num(s):
    try:
        return float(s.replace(",", ".").strip())
    except Exception:
        return None


def parse_height(v):
    """OSM height value -> metres (float, 0.1 m) or None. Handles '12', '12 m', '12.5m', '40 ft', '40'', 12'6"."""
    if not v:
        return None
    s = v.strip().lower()
    m = re.match(r"^\s*(\d+(?:[.,]\d+)?)\s*(m|meters?|metres?)?\s*$", s)
    if m:
        h = _num(m.group(1))
    else:
        m = re.match(r"^\s*(\d+(?:[.,]\d+)?)\s*(ft|feet|')\s*$", s)
        if m:
            h = _num(m.group(1)) * 0.3048
        else:
            m = re.match(r"^\s*(\d+)\s*'\s*(\d+(?:\.\d+)?)\s*\"\s*$", s)
            if m:
                h = float(m.group(1)) * 0.3048 + float(m.group(2)) * 0.0254
            else:
                return None
    if h is None or not (0.05 <= h < 1000):
        return None
    return round(h, 1)


def _vals(tags, key):
    v = tags.get(key)
    return [x.strip() for x in v.split(";")] if v else []


def extras_kind(tags, long_side_m=None):
    """Return (kind, reason) or (None, reason). tags: dict. long_side_m: oriented-bbox long side of the
    footprint in metres (None for points/lines). Order matters: the first rule that matches wins."""
    g = tags.get
    mm = g("man_made")
    tt = g("tower:type")
    # hangars
    if g("building") == "hangar" or g("aeroway") == "hangar":
        if long_side_m is not None and long_side_m >= HANGAR_LARGE_MIN_LONG_SIDE_M:
            return "hangar_large", "hangar"
        return "hangar_small", "hangar"
    # radar
    if mm == "radar" or tt == "radar":
        return "atc_radar_dome", "radar"
    if mm == "tower":
        if tt == "cooling":
            return "cooling_tower", "tower:type=cooling"
        if tt == "observation":
            return "monument_tower", "tower:type=observation"
        if tt == "communication":
            if g("tower:construction") == "lattice":
                return None, "communication tower, lattice (mapping doc: skip)"
            return "monument_tower", "tower:type=communication"
    if mm == "chimney":
        return "chimney", "man_made=chimney"
    if mm == "water_tower":
        return "water_tower", "man_made=water_tower"
    if mm == "lighthouse":
        return "lighthouse", "man_made=lighthouse"
    if mm == "storage_tank":
        if set(_vals(tags, "content")) & {"oil", "fuel"}:
            return "oil_tank", "storage_tank content=oil|fuel"
        return "fuel_farm_tank", "storage_tank (other/untagged content)"
    if mm == "crane":
        if g("crane:type") == "gantry_crane":
            return "container_crane", "crane:type=gantry_crane"
        return None, "crane, not gantry_crane (no asset)"
    if g("generator:source") == "wind" and g("power") == "generator":
        return "wind_turbine_tower_nacelle", "power=generator+generator:source=wind"
    if g("leisure") == "stadium" or g("building") == "stadium":
        cap = _num(g("capacity") or "") if g("capacity") else None
        if (cap is not None and cap >= STADIUM_LARGE_MIN_CAPACITY) or (
                long_side_m is not None and long_side_m >= STADIUM_LARGE_MIN_LONG_SIDE_M):
            return "stadium_large", "stadium"
        return "stadium_small", "stadium"
    if g("amenity") == "place_of_worship":
        if g("roof:shape") == "dome":
            return "worship_dome", "place_of_worship+roof:shape=dome"
        b = g("building")
        if b in ("church", "cathedral", "chapel"):
            return "worship_spire", "place_of_worship+building=church|cathedral|chapel"
        if b in ("temple", "pagoda"):
            return "worship_tiered_roof", "place_of_worship+building=temple|pagoda"
        return None, "place_of_worship without dome/church/temple building tags (mapping doc: none)"
    br = g("bridge")
    if br and br != "no" and (g("highway") or g("railway")):
        st = g("bridge:structure")
        if st == "cable-stayed":
            return "bridge_cable_stay_span", "bridge+bridge:structure=cable-stayed"
        if st == "truss":
            return "bridge_truss_span", "bridge+bridge:structure=truss"
    if g("waterway") == "dam":
        return "dam_wall_segment", "waterway=dam"
    if g("industrial") == "port" and "container" in _vals(tags, "cargo"):
        return "container_stack", "industrial=port+cargo=container"
    if g("power") == "plant":
        src = set(_vals(tags, "plant:source"))
        if src and src <= {"solar", "wind"}:
            return None, "power plant solar/wind (mapping doc: skip)"
        return "power_plant_hall", "power=plant"
    return None, "no mapping"


def woods_kind(tags):
    if tags.get("natural") == "wood":
        return "wood"
    if tags.get("landuse") == "forest":
        return "forest"
    if tags.get("natural") == "tree_row":
        return "tree_row"
    if tags.get("natural") == "tree":
        return "tree"
    return None


def tile_key(lat, lon):
    lat, lon = round(lat, 6), round(lon, 6)  # tile from the coordinates as written (6 decimals)
    la = min(89, max(-90, math.floor(lat)))
    lo = min(179, max(-180, math.floor(lon)))
    return f"{la}_{lo}"


def f6(x):
    s = f"{x:.6f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def coords_json(c):
    """Nested coordinate list/tuple -> JSON text with 6 decimals."""
    if isinstance(c[0], (int, float)):
        return "[" + f6(c[0]) + "," + f6(c[1]) + "]"
    return "[" + ",".join(coords_json(x) for x in c) + "]"


def geom_json(gtype, coords):
    return '{"type":"' + gtype + '","coordinates":' + coords_json(coords) + "}"


def m_per_deg(lat):
    p = math.radians(lat)
    return (111412.84 * math.cos(p) - 93.5 * math.cos(3 * p),
            111132.954 - 559.822 * math.cos(2 * p) + 1.175 * math.cos(4 * p))
