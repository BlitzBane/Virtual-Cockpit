"""City category: seamless facade wall-tile sets (atlas only) + three roof types.
  blender -b --factory-startup --python tools/assets/build_city.py
CC0 1.0 - see assets/kit/LICENSE.
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mathutils import Vector  # noqa: E402

from atlas import FACADES, build_atlas  # noqa: E402
from common import MB, S, T, Tex, load_regions, reset_scene, run_assets, update_manifest  # noqa: E402

CAT = "city"


def flat_parapet(R, lod):
    mb = MB(R)
    h, t, P = 5.0, 0.25, 1.0
    if lod:
        mb.quad((-h + t, -h + t, 0.02), (h - t, -h + t, 0.02), (h - t, h - t, 0.02), (-h + t, h - t, 0.02), S("coping"), out=(0, 0, 1))
        o = [(-h, -h), (h, -h), (h, h), (-h, h)]
        i_ = [(-h + t, -h + t), (h - t, -h + t), (h - t, h - t), (-h + t, h - t)]
        for k in range(4):
            a, b = o[k], o[(k + 1) % 4]
            ia, ib = i_[k], i_[(k + 1) % 4]
            mb.quad((a[0], a[1], 0), (b[0], b[1], 0), (b[0], b[1], P), (a[0], a[1], P), S("white"), out=(b[1] - a[1], -(b[0] - a[0]), 0))
            mb.quad((a[0], a[1], P), (b[0], b[1], P), (ib[0], ib[1], P), (ia[0], ia[1], P), S("coping"), out=(0, 0, 1))
            mb.quad((ia[0], ia[1], 0), (ib[0], ib[1], 0), (ib[0], ib[1], P), (ia[0], ia[1], P), S("white"), out=(-(b[1] - a[1]), b[0] - a[0], 0))
        mb.box(1.5, 1.0, 0, 4.0, 3.5, 2.6, S("white"), skip=("nz",))
        return [("roof_flat_parapet", mb, (0, 0, 0))]
    mb.quad((-h + t, -h + t, 0.02), (h - t, -h + t, 0.02), (h - t, h - t, 0.02), (-h + t, h - t, 0.02), T("roof_gravel", 5, 5), out=(0, 0, 1))
    wall = {"side": T("plaster", 4, 4), "pz": S("coping")}
    mb.box(-h, -h, 0, h, -h + t, P, wall, skip=("nz",))
    mb.box(-h, h - t, 0, h, h, P, wall, skip=("nz",))
    mb.box(-h, -h + t, 0, -h + t, h - t, P, wall, skip=("nz", "ny", "py"))
    mb.box(h - t, -h + t, 0, h, h - t, P, wall, skip=("nz", "ny", "py"))
    mb.box(1.5, 1.0, 0, 4.0, 3.5, 2.6, {"side": T("plaster", 4, 4), "pz": S("coping")}, skip=("nz",))
    mb.box(1.45, 0.95, 2.6, 4.05, 3.55, 2.72, S("coping"), skip=())
    mb.quad((2.2, 0.98, 0.02), (3.1, 0.98, 0.02), (3.1, 0.98, 2.1), (2.2, 0.98, 2.1), Tex("door_service"), out=(0, -1, 0))
    for x0, y0 in ((-3.8, -3.6), (-3.8, -1.6)):
        mb.box(x0, y0, 0.02, x0 + 1.6, y0 + 1.2, 1.0, {"side": Tex("louvre"), "pz": S("steel")}, skip=("nz",))
        mb.quad((x0 + 0.25, y0 + 0.1, 1.01), (x0 + 1.35, y0 + 0.1, 1.01), (x0 + 1.35, y0 + 1.1, 1.01), (x0 + 0.25, y0 + 1.1, 1.01), Tex("ac_fan"),
                out=(0, 0, 1))
    mb.lathe([(0.6, 0.02), (0.6, 1.1), (0.45, 1.25), (0, 1.27)], 10, S("black"), cx=-2.5, cy=2.8)
    mb.box(-3.2, 2.1, 0.02, -1.8, 3.5, 0.3, S("dark_metal"), skip=("nz",))
    for x, y in ((0.0, -3.5), (3.5, -3.0)):
        mb.tube((x, y, 0.02), (x, y, 0.8), 0.08, 6, S("dark_metal"), caps=True)
    return [("roof_flat_parapet", mb, (0, 0, 0))]


def gable(R, lod):
    mb = MB(R)
    W, D = 12.0, 8.0
    hw, hd = W / 2, D / 2
    pitch = math.radians(35)
    zr = hd * math.tan(pitch)
    eo, go, th = 0.4, 0.3, 0.15
    ze = -eo * math.tan(pitch)
    tiles = S("ridge_terracotta") if lod else T("roof_tiles_terracotta", 2, 2)
    gab = [(-hd, 0), (hd, 0), (0, zr)]
    for x, o in ((hw, 1), (-hw, -1)):
        mb.planar(gab, (x, 0, 0), (0, 1, 0), (0, 0, 1), S("white") if lod else T("plaster", 4, 4), out=(o, 0, 0))
    for s in (-1, 1):
        y = s * (hd + eo)
        mb.quad((-hw - go, y, ze), (hw + go, y, ze), (hw + go, 0, zr), (-hw - go, 0, zr), tiles, out=(0, 0, 1))
        if lod:
            continue
        mb.quad((-hw - go, y, ze - th), (hw + go, y, ze - th), (hw + go, 0, zr - th), (-hw - go, 0, zr - th), S("soffit"), out=(0, 0, -1))
        mb.quad((-hw - go, y, ze - th), (hw + go, y, ze - th), (hw + go, y, ze), (-hw - go, y, ze), S("white"), out=(0, s, 0))
        for x, o in ((-hw - go, -1), (hw + go, 1)):
            mb.quad((x, y, ze - th), (x, 0, zr - th), (x, 0, zr), (x, y, ze), S("white"), out=(o, 0, 0))
    if not lod:
        mb.beam((-hw - go, 0, zr + 0.02), (hw + go, 0, zr + 0.02), 0.22, S("ridge_terracotta"))
        cx, cy = 3.0, 1.2
        zb = cy * math.tan(pitch) * 0.0 + (hd - cy) * math.tan(pitch) - 0.3
        mb.box(cx - 0.35, cy - 0.35, zb, cx + 0.35, cy + 0.35, zr + 0.9, {"side": T("brick", 1, 1), "pz": S("coping")}, skip=("nz",))
        mb.box(cx - 0.42, cy - 0.42, zr + 0.9, cx + 0.42, cy + 0.42, zr + 1.0, S("coping"))
    return [("roof_gable", mb, (0, 0, 0))]


def hip(R, lod):
    mb = MB(R)
    W, D = 12.0, 8.0
    hw, hd = W / 2, D / 2
    pitch = math.radians(30)
    zr = hd * math.tan(pitch)
    eo, th = 0.4, 0.15
    ze = -eo * math.tan(pitch)
    rx = hw - hd
    ex, ey = hw + eo, hd + eo
    run = hd + eo
    L = math.hypot(run, zr - ze)
    tiles = S("ridge_slate") if lod else T("roof_tiles_slate", 2, 2)
    for s in (-1, 1):
        tv = Vector((0, -s * run, zr - ze)).normalized()
        mb.planar([(-ex, 0), (ex, 0), (rx, L), (-rx, L)], (0, s * ey, ze), (1, 0, 0), tv, tiles, out=(0, s, 1))
        tv2 = Vector((-s * run, 0, zr - ze)).normalized()
        mb.planar([(-ey, 0), (ey, 0), (0, L)], (s * ex, 0, ze), (0, 1, 0), tv2, tiles, out=(s, 0, 1))
    if lod:
        return [("roof_hip", mb, (0, 0, 0))]
    mb.quad((-ex, -ey, ze - th), (ex, -ey, ze - th), (ex, ey, ze - th), (-ex, ey, ze - th), S("soffit"), out=(0, 0, -1))
    corners = [(-ex, -ey), (ex, -ey), (ex, ey), (-ex, ey)]
    for k in range(4):
        a, b = corners[k], corners[(k + 1) % 4]
        mb.quad((a[0], a[1], ze - th), (b[0], b[1], ze - th), (b[0], b[1], ze), (a[0], a[1], ze), S("white"), out=(b[1] - a[1], -(b[0] - a[0]), 0))
    cap = S("ridge_slate")
    mb.beam((-rx, 0, zr + 0.02), (rx, 0, zr + 0.02), 0.2, cap)
    for sx in (-1, 1):
        for sy in (-1, 1):
            mb.beam((sx * ex, sy * ey, ze + 0.02), (sx * rx, 0, zr + 0.02), 0.16, cap)
    return [("roof_hip", mb, (0, 0, 0))]


ROOF_NOTE = ("Origin at the footprint centre with min y = 0 (eave underside). The wall-top plane the roof sits on is at "
             "y = design_origin_m[1]: place the roof so that plane meets the top of the walls. Scale X/Z non-uniformly to the building's oriented bounding "
             "rectangle (designed footprint %s). For irregular footprints the renderer should fall back to a procedural flat roof.")
SPECS = [
    {"name": "roof_flat_parapet", "build": flat_parapet, "anchor": "roof_base_center", "type": "roof",
     "tags": ["roof", "flat", "parapet", "rooftop_equipment"],
     "notes": ROOF_NOTE % "10 x 10 m" + " Includes stair housing, AC units and a rooftop water tank (common in India).",
     "extra": {"design_footprint_m": [10, 10]}},
    {"name": "roof_gable", "build": gable, "anchor": "roof_base_center", "type": "roof", "tags": ["roof", "pitched", "gable", "tiles"],
     "notes": ROOF_NOTE % "12 x 8 m, ridge along X, 35-degree pitch, 0.4 m eaves" + " Includes gable end walls and a chimney.",
     "extra": {"design_footprint_m": [12, 8]}},
    {"name": "roof_hip", "build": hip, "anchor": "roof_base_center", "type": "roof", "tags": ["roof", "pitched", "hip", "slate"],
     "notes": ROOF_NOTE % "12 x 8 m, ridge along X, 30-degree pitch, 0.4 m eaves",
     "extra": {"design_footprint_m": [12, 8]}},
]


def facade_entries():
    R = load_regions(CAT)
    out = []
    for fs, tags in (("residential", ["housing", "balcony"]), ("commercial", ["office", "retail"]),
                     ("industrial", ["warehouse", "corrugated"]), ("highrise", ["curtain_wall", "tower"])):
        up, gr = "facade_" + fs, "facade_%s_ground" % fs
        out.append({
            "id": "facade_" + fs, "name": "facade_" + fs, "category": CAT, "type": "facade_set",
            "tags": ["facade", "wall_tile", "seamless"] + tags,
            "atlas": "atlas/city.png",
            "regions": {"upper": up, "ground": gr},
            "tile_m": {"upper": R[up]["tile_m"], "ground": R[gr]["tile_m"]},
            "uv": {"upper": None, "ground": None},
            "notes": "Skin extruded footprints: ground tile once at the base (height %.2f m), then repeat the upper tile every %.2f m. "
                     "Both tiles repeat horizontally every %.2f / %.2f m. In the shader: uv = rect.xy + fract(vec2(s/tile_w, h/tile_h)) * rect.wh "
                     "using the region rect from atlas/city.json. At night add the same rect from atlas/city_night.png (lit windows)." % (R[gr]["tile_m"][1], R[up]["tile_m"][1], R[up]["tile_m"][0], R[gr]["tile_m"][0]),
        })
        out[-1].pop("uv")
    return out


def main():
    reset_scene()
    build_atlas(CAT)
    entries = run_assets(CAT, SPECS) + facade_entries()
    update_manifest(CAT, entries)


if __name__ == "__main__":
    main()
