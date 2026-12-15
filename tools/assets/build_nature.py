"""Nature category: palm, broadleaf, conifer and shrub - low-poly LOD0/LOD1 plus a
crossed-quad billboard impostor whose RGBA texture is rendered from LOD0 into the atlas.
  blender -b --factory-startup --python tools/assets/build_nature.py
CC0 1.0 - see assets/kit/LICENSE.
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bpy  # noqa: E402
import numpy as np  # noqa: E402
from mathutils import Vector  # noqa: E402

from atlas import IMPOSTORS, build_atlas  # noqa: E402
from common import (MAT_CUTOUT, MB, S, T, Tex, _uv, build_asset, load_png, make_materials, reset_scene,  # noqa: E402
                    run_assets, to_object, update_manifest, KIT)

CAT = "nature"
TMP = "/tmp/vc_kit_impostors"


def blob(mb, c, r, tex, subdiv, scale, seed, floor=None):
    n0 = len(mb.V)
    mb.blob(c, r, tex, subdiv=subdiv, scale=scale, jitter=0.14, seed=seed)
    if floor is not None:
        for i in range(n0, len(mb.V)):
            if mb.V[i].z < floor:
                mb.V[i].z = floor


def palm(R, lod):
    mb = MB(R)
    H = 7.5
    n = 2 if lod else 5
    rings = []
    for i in range(n + 1):
        z = H * i / n
        r = 0.34 if i == 0 and not lod else 0.28 - 0.1 * i / n
        rings.append((0.5 * (z / H) ** 2, 0.0, z, r))
    mb.loft(rings, 4 if lod else 6, S("palm_trunk") if lod else T("bark_palm", 1, 1.5), seg_per_tile=None if lod else 6)
    top = Vector((0.5, 0, H))
    if not lod:
        mb.lathe([(0.3, H - 0.2), (0.24, H + 0.4), (0, H + 0.55)], 6, S("frond_base"), cx=top.x, cy=0)
        for k, (dx, dy, dz) in enumerate(((0.22, 0.05, -0.25), (-0.05, 0.22, -0.3), (0.0, -0.2, -0.28))):
            blob(mb, (top.x + dx, dy, H + dz), 0.14, S("coconut"), 0, (1, 1, 1.1), 500 + k)
    nf = 5 if lod else 9
    segs = 2 if lod else 3
    rng = np.random.default_rng(7)
    reg = R["palm_frond"]
    for k in range(nf):
        az = 2 * math.pi * k / nf + rng.uniform(-0.15, 0.15)
        elev = [0.55, 0.25, -0.05][k % 3] + rng.uniform(-0.08, 0.08)
        Lf = 3.9 + rng.uniform(-0.3, 0.3)
        d = Vector((math.cos(az), math.sin(az), 0))
        side = Vector((-math.sin(az), math.cos(az), 0))
        base = top + Vector((0, 0, 0.35))
        pts = []
        for i in range(segs + 1):
            s = i / segs
            c = base + d * (Lf * s * math.cos(elev)) + Vector((0, 0, Lf * s * math.sin(elev) - 1.3 * Lf * 0.35 * s * s))
            w = 0.8 * math.sin(math.pi * (0.1 + 0.85 * s)) + 0.05
            pts.append((c, w, s))
        for i in range(segs):
            (c0, w0, s0), (c1, w1, s1) = pts[i], pts[i + 1]
            for sg, u_out in ((1, 0.0), (-1, 1.0)):
                e0 = c0 + side * (sg * w0) - Vector((0, 0, 0.18 * w0))
                e1 = c1 + side * (sg * w1) - Vector((0, 0, 0.18 * w1))
                mb.face([c0, c1, e1, e0], [_uv(reg, 0.5, s0), _uv(reg, 0.5, s1), _uv(reg, u_out, s1), _uv(reg, u_out, s0)], MAT_CUTOUT)
    return [("tree_palm", mb, (0, 0, 0))]


def broadleaf(R, lod):
    mb = MB(R)
    leaves = T("leaves_broadleaf", 2, 2)
    if lod:
        mb.loft([(0, 0, 0, 0.3), (0.1, 0, 3.6, 0.2)], 4, S("trunk_brown"))
        blob(mb, (0, 0, 6.4), 3.0, leaves, 0, (1, 1, 0.85), 11)
        blob(mb, (0.6, 0.3, 5.0), 2.4, leaves, 0, (1, 1, 0.8), 12)
        return [("tree_broadleaf", mb, (0, 0, 0))]
    mb.loft([(0, 0, 0, 0.32), (0.05, 0, 1.8, 0.26), (0.1, 0, 3.6, 0.2)], 6, T("bark_brown", 1, 1), seg_per_tile=6)
    for p in ((1.2, 0.6, 5.0), (-1.1, -0.7, 5.2), (0.0, 0.2, 6.0)):
        mb.tube((0.1, 0, 3.4), p, 0.12, 4, S("trunk_brown"), r1=0.06)
    blob(mb, (0, 0, 6.6), 2.9, leaves, 1, (1, 1, 0.85), 21)
    blob(mb, (1.4, 0.7, 5.4), 2.2, leaves, 1, (1, 1, 0.85), 22)
    blob(mb, (-1.3, -0.8, 5.6), 2.3, leaves, 1, (1, 1, 0.85), 23)
    return [("tree_broadleaf", mb, (0, 0, 0))]


def conifer(R, lod):
    mb = MB(R)
    nd = Tex("leaves_conifer")
    if lod:
        mb.loft([(0, 0, 0, 0.28), (0, 0, 3.0, 0.2)], 4, S("trunk_brown"))
        for zb, r, h in ((2.2, 2.8, 6.5), (6.4, 1.9, 6.8)):
            mb.lathe([(r, zb), (0, zb + h)], 6, S("dark_green"), cap_bot=S("dark_green"))
        return [("tree_conifer", mb, (0, 0, 0))]
    mb.loft([(0, 0, 0, 0.3), (0, 0, 4.0, 0.22), (0, 0, 12.5, 0.08)], 6, T("bark_brown", 1, 1), seg_per_tile=6)
    for i in range(5):
        zb = 2.2 + i * 2.0
        r = 2.8 * (1 - i / 5.6)
        mb.lathe([(0.25 * r, zb - 0.35), (r, zb), (0, zb + 3.4)], 8, nd, seg_per_tile=2, cap_bot=S("dark_green"), phase=i * 0.7)
    return [("tree_conifer", mb, (0, 0, 0))]


def shrub(R, lod):
    mb = MB(R)
    leaves = T("leaves_shrub", 1.5, 1.5)
    if lod:
        blob(mb, (0, 0, 0.72), 0.95, leaves, 0, (1, 1, 0.8), 31, floor=0.0)
        blob(mb, (0.55, 0.3, 0.5), 0.65, leaves, 0, (1, 1, 0.8), 32, floor=0.0)
        return [("tree_shrub", mb, (0, 0, 0))]
    blob(mb, (0, 0, 0.75), 0.9, leaves, 1, (1, 1, 0.8), 41, floor=0.0)
    blob(mb, (0.6, 0.3, 0.55), 0.65, leaves, 1, (1, 1, 0.8), 42, floor=0.0)
    blob(mb, (-0.55, -0.35, 0.5), 0.6, leaves, 1, (1, 1, 0.8), 43, floor=0.0)
    return [("tree_shrub", mb, (0, 0, 0))]


BUILD = {"palm": palm, "broadleaf": broadleaf, "conifer": conifer, "shrub": shrub}


# ------------------------------------------------------------ impostors

def bleed(a, iters=24):
    rgb = a[..., :3].copy()
    known = a[..., 3] > 0.5
    for _ in range(iters):
        acc = np.zeros_like(rgb)
        cnt = np.zeros(known.shape, np.float32)
        for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            k = np.roll(known, (dy, dx), (0, 1))
            acc += np.roll(rgb, (dy, dx), (0, 1)) * k[..., None]
            cnt += k
        new = (~known) & (cnt > 0)
        rgb[new] = acc[new] / cnt[new][:, None]
        known |= new
    out = a.copy()
    out[..., :3] = rgb
    return out


def render_impostor(R, name, mats):
    """Orthographic side render of LOD0. Returns (rgba array 512x512, square size m, x centre)."""
    parts = BUILD[name](R, 0)
    objs = [to_object(mb, nm, mats, loc) for nm, mb, loc in parts]
    bpy.context.view_layer.update()
    lo = Vector((1e9,) * 3)
    hi = -lo
    for o in objs:
        for c in o.bound_box:
            w = o.matrix_world @ Vector(c)
            lo, hi = Vector(map(min, lo, w)), Vector(map(max, hi, w))
    size = max(hi.z, hi.x - lo.x, hi.y - lo.y) * 1.03
    cx = (lo.x + hi.x) / 2
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = 48
    sc.cycles.use_denoising = True
    sc.render.film_transparent = True
    sc.render.resolution_x = sc.render.resolution_y = 512
    sc.view_settings.view_transform = "Standard"
    sc.render.image_settings.color_mode = "RGBA"
    w = bpy.data.worlds.new("imp_world")
    w.use_nodes = True
    w.node_tree.nodes["Background"].inputs["Color"].default_value = (0.75, 0.78, 0.82, 1)
    w.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.8
    sc.world = w
    sun = bpy.data.lights.new("imp_sun", "SUN")
    sun.energy = 2.5
    so = bpy.data.objects.new("imp_sun", sun)
    so.rotation_euler = (math.radians(55), 0, math.radians(-25))
    sc.collection.objects.link(so)
    cd = bpy.data.cameras.new("imp_cam")
    cd.type = "ORTHO"
    cd.ortho_scale = size
    cam = bpy.data.objects.new("imp_cam", cd)
    cam.location = (cx, -60, size / 2)
    cam.rotation_euler = (math.radians(90), 0, 0)
    sc.collection.objects.link(cam)
    sc.camera = cam
    os.makedirs(TMP, exist_ok=True)
    path = os.path.join(TMP, name + ".png")
    sc.render.filepath = path
    bpy.ops.render.render(write_still=True)
    for o in objs + [so, cam]:
        bpy.data.objects.remove(o)
    return bleed(load_png(path)), size, cx


def impostor_mesh(R, name, size):
    mb = MB(R)
    reg = R["impostor_" + name]
    h = size / 2
    uv = [_uv(reg, 0, 0), _uv(reg, 1, 0), _uv(reg, 1, 1), _uv(reg, 0, 1)]
    mb.face([(-h, 0, 0), (h, 0, 0), (h, 0, size), (-h, 0, size)], uv, MAT_CUTOUT, out=(0, -1, 0))
    mb.face([(0, h, 0), (0, -h, 0), (0, -h, size), (0, h, size)], uv, MAT_CUTOUT, out=(-1, 0, 0))
    return [("tree_%s_impostor" % name, mb, (0, 0, 0))]


SPECS = [
    {"name": "tree_palm", "build": palm, "type": "tree", "tags": ["tree", "palm", "tropical", "coastal"],
     "notes": "Coconut-style palm ~8.5 m with curved trunk; fronds are alpha-tested, so the whole mesh uses alphaMode MASK (cutoff 0.5) and is double-sided."},
    {"name": "tree_broadleaf", "build": broadleaf, "type": "tree", "tags": ["tree", "broadleaf", "deciduous", "rain_tree"],
     "notes": "Broadleaf shade tree ~9.5 m (rain tree / banyan-like canopy)."},
    {"name": "tree_conifer", "build": conifer, "type": "tree", "tags": ["tree", "conifer", "pine", "hill_station"],
     "notes": "Tiered conifer ~13 m."},
    {"name": "tree_shrub", "build": shrub, "type": "tree", "tags": ["shrub", "bush", "hedge"],
     "notes": "Shrub ~1.6 m; also usable as hedge segments."},
]


def main():
    reset_scene()
    A = build_atlas(CAT)
    from common import load_regions
    R = load_regions(CAT)
    mats = make_materials(CAT)
    sizes = {}
    for name in IMPOSTORS:
        img, size, cx = render_impostor(R, name, mats)
        A.put("impostor_" + name, img)
        A.regions["impostor_" + name]["size_m"] = round(size, 3)
        sizes[name] = size
    A.save()
    for img in list(bpy.data.images):
        img.reload()
    entries = run_assets(CAT, SPECS)
    R = load_regions(CAT)
    for e in entries:
        nm = e["name"].replace("tree_", "")
        # the impostor image is rendered centred on the tree's x-centre, which run_assets moved to the origin,
        # so the quads are built around the origin and need no extra offset
        path, st = build_asset(CAT, e["name"], impostor_mesh(R, nm, sizes[nm]), "impostor")
        e["impostor"] = {"path": os.path.relpath(path, KIT), "type": "crossed_quads", "atlas_region": "impostor_" + nm,
                         "size_m": round(sizes[nm], 3),
                         "note": "Use beyond LOD1 distance. Square quads, bottom edge on the ground; alpha MASK cutoff 0.5."}
    update_manifest(CAT, entries)


if __name__ == "__main__":
    main()
