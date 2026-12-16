"""Build the osmium extract region for woods: a square of +-BOX_KM around every airport in
data/ground/index.json (assets2 8a), unioned, split at the antimeridian. Woods are later
clipped to 10 km; the wider box only decides which OSM objects are pulled from the planet."""
import json, math, sys
from shapely.geometry import box, mapping
from shapely.ops import unary_union

BOX_KM = 20.0
idx, out = sys.argv[1], sys.argv[2]
aps = json.load(open(idx))["airports"]
boxes = []
for a in aps:
    lat, lon = a["lat"], a["lon"]
    dlat = BOX_KM / 111.32
    c = math.cos(math.radians(min(abs(lat), 89.0)))
    dlon = min(180.0, BOX_KM / (111.32 * c))
    s, n = max(-90.0, lat - dlat), min(90.0, lat + dlat)
    w, e = lon - dlon, lon + dlon
    if dlon >= 180.0:
        boxes.append(box(-180, s, 180, n)); continue
    if w < -180: boxes += [box(w + 360, s, 180, n), box(-180, s, e, n)]
    elif e > 180: boxes += [box(w, s, 180, n), box(-180, s, e - 360, n)]
    else: boxes.append(box(w, s, e, n))
u = unary_union(boxes)
json.dump({"type": "Feature", "properties": {"box_km": BOX_KM, "airports": len(aps)}, "geometry": mapping(u)}, open(out, "w"))
print(len(aps), "airports", u.geom_type, len(getattr(u, "geoms", [u])), "parts", "area deg2", round(u.area, 1))
