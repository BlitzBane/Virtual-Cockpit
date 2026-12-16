"""Render visual-QA contact sheets of every exported .glb (re-imported from disk).
Back faces are tinted magenta on single-sided materials so inverted normals stand out.

  blender -b --factory-startup --python tools/assets/render_previews.py -- [category ...] [--out DIR] [--samples N]

Writes <out>/<category>_sheet.png (full size) and assets/kit/previews/<category>_sheet.png (half size).
CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import bpy  # noqa: E402
import numpy as np  # noqa: E402
from mathutils import Vector  # noqa: E402

from common import CATEGORIES, KIT, MB, T, S, load_png, load_regions, make_materials, save_png, script_args, to_object  # noqa: E402

TILE = 512


def setup_scene(samples):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.render.resolution_x = sc.render.resolution_y = TILE
    sc.render.film_transparent = False
    sc.view_settings.view_transform = "Standard"
    w = bpy.data.worlds.new("w")
    w.use_nodes = True
    bg = w.node_tree.nodes["Background"]
    bg.inputs["Color"].default_value = (0.55, 0.62, 0.72, 1)
    bg.inputs["Strength"].default_value = 0.9
    sc.world = w
    sun = bpy.data.lights.new("sun", "SUN")
    sun.energy = 3.2
    sun.angle = math.radians(8)
    so = bpy.data.objects.new("sun", sun)
    so.rotation_euler = (math.radians(50), math.radians(10), math.radians(-35))
    sc.collection.objects.link(so)
    return sc


def tint_backfaces():
    for m in bpy.data.materials:
        if not m.use_nodes or "_cutout" in m.name or "kit_" not in m.name:
            continue
        nt = m.node_tree
        bsdf = next((n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if bsdf is None or not bsdf.inputs["Base Color"].is_linked:
            continue
        if bsdf.inputs["Alpha"].is_linked:  # alpha-masked, double-sided (palm fronds, impostors)
            continue
        src = bsdf.inputs["Base Color"].links[0].from_socket
        geo = nt.nodes.new("ShaderNodeNewGeometry")
        mix = nt.nodes.new("ShaderNodeMix")
        mix.data_type = "RGBA"
        nt.links.new(geo.outputs["Backfacing"], mix.inputs["Factor"])
        nt.links.new(src, mix.inputs[6])
        mix.inputs[7].default_value = (1, 0, 1, 1)
        nt.links.new(mix.outputs[2], bsdf.inputs["Base Color"])


def import_glb(path, offset):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=path)
    new = [o for o in bpy.data.objects if o not in before]
    roots = [o for o in new if o.parent is None]
    for o in roots:
        o.location = Vector(o.location) + Vector(offset)
    return new


def bbox(objs):
    lo = Vector((1e9, 1e9, 1e9))
    hi = -lo
    for o in objs:
        if o.type != "MESH":
            continue
        for c in o.bound_box:
            w = o.matrix_world @ Vector(c)
            lo = Vector(map(min, lo, w))
            hi = Vector(map(max, hi, w))
    return lo, hi


def frame_and_render(objs, label, path, sc):
    bpy.context.view_layer.update()
    lo, hi = bbox(objs)
    size = max((hi - lo).length, 1.0)
    ground = bpy.data.meshes.new("ground")
    g = size * 3
    c = (lo + hi) / 2
    ground.from_pydata([(c.x - g, c.y - g, 0), (c.x + g, c.y - g, 0), (c.x + g, c.y + g, 0), (c.x - g, c.y + g, 0)], [], [(0, 1, 2, 3)])
    gm = bpy.data.materials.new("ground")
    gm.use_nodes = True
    gm.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.36, 0.37, 0.36, 1)
    ground.materials.append(gm)
    go = bpy.data.objects.new("ground", ground)
    sc.collection.objects.link(go)
    cam_d = bpy.data.cameras.new("cam")
    cam_d.type = "ORTHO"
    cam = bpy.data.objects.new("cam", cam_d)
    sc.collection.objects.link(cam)
    d = Vector((0.75, -1.0, 0.62)).normalized()
    cam.location = c + d * size * 4
    cam.rotation_euler = (-d).to_track_quat("-Z", "Y").to_euler()
    cam_d.clip_end = size * 20
    bpy.context.view_layer.update()
    inv = cam.matrix_world.inverted()
    pts = []
    for o in objs:
        if o.type == "MESH":
            pts += [inv @ (o.matrix_world @ Vector(co)) for co in o.bound_box]
    xs = [p.x for p in pts]
    ys = [p.y for p in pts]
    s = max(max(xs) - min(xs), max(ys) - min(ys)) * 1.18
    cam_d.ortho_scale = s
    cx, cy = (max(xs) + min(xs)) / 2, (max(ys) + min(ys)) / 2
    cam_d.shift_x = cx / s
    cam_d.shift_y = cy / s - 0.03
    sc.camera = cam
    txt = bpy.data.curves.new("label", "FONT")
    txt.body = label
    txt.size = s * 0.04
    to = bpy.data.objects.new("label", txt)
    tm = bpy.data.materials.new("label")
    tm.use_nodes = True
    tm.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.02, 0.02, 0.02, 1)
    txt.materials.append(tm)
    sc.collection.objects.link(to)
    to.parent = cam
    to.location = (cx - s * 0.48, cy - s * 0.47 + s * 0.03 - s * 0.03, -1.0)
    sc.render.filepath = path
    bpy.ops.render.render(write_still=True)


def compose(tiles, out_full, out_half, cols=4):
    rows = math.ceil(len(tiles) / cols)
    sheet = np.ones((rows * TILE, cols * TILE, 4), np.float32)
    for i, p in enumerate(tiles):
        a = load_png(p)
        r, c = divmod(i, cols)
        sheet[r * TILE:(r + 1) * TILE, c * TILE:(c + 1) * TILE] = a
        sheet[r * TILE:(r + 1) * TILE, c * TILE:c * TILE + 2, :3] = 1
        sheet[r * TILE:r * TILE + 2, c * TILE:(c + 1) * TILE, :3] = 1
    os.makedirs(os.path.dirname(out_full), exist_ok=True)
    os.makedirs(os.path.dirname(out_half), exist_ok=True)
    save_png(sheet, out_full)
    h = sheet.reshape(rows * TILE // 2, 2, cols * TILE // 2, 2, 4).mean(axis=(1, 3))
    save_png(h, out_half, alpha=False)


def facade_building(R, mats, name, wall, ground, floors, w=18.0, d=12.0):
    mb = MB(R)
    rw, rg = R[wall], R[ground]
    gh = rg["tile_m"][1]
    fh = rw["tile_m"][1]
    H = gh + floors * fh
    corners = [(-w / 2, -d / 2), (w / 2, -d / 2), (w / 2, d / 2), (-w / 2, d / 2)]
    s0 = 0.0
    for i in range(4):
        a, b = corners[i], corners[(i + 1) % 4]
        L = math.hypot(b[0] - a[0], b[1] - a[1])
        outv = (b[1] - a[1], -(b[0] - a[0]), 0)
        mb.quad((a[0], a[1], 0), (b[0], b[1], 0), (b[0], b[1], gh), (a[0], a[1], gh), T(ground, *rg["tile_m"]), s0=s0, out=outv)
        mb.quad((a[0], a[1], gh), (b[0], b[1], gh), (b[0], b[1], H), (a[0], a[1], H), T(wall, *rw["tile_m"]), s0=s0, out=outv)
        s0 += L
    return to_object(mb, name, mats), H


def main():
    args = script_args()
    out = "/workspace/vc-studio/previews/kit"
    samples = 20
    cats = []
    i = 0
    while i < len(args):
        if args[i] == "--out":
            out = args[i + 1]
            i += 2
        elif args[i] == "--samples":
            samples = int(args[i + 1])
            i += 2
        else:
            cats.append(args[i])
            i += 1
    cats = cats or list(CATEGORIES)
    with open(os.path.join(KIT, "manifest.json")) as f:
        man = json.load(f)
    tmp = os.path.join(out, "tiles")
    os.makedirs(tmp, exist_ok=True)
    for cat in cats:
        tiles = []
        for a in [a for a in man["assets"] if a["category"] == cat]:
            sc = setup_scene(samples)
            o0 = import_glb(os.path.join(KIT, a["lod0"]["path"]), (0, 0, 0))
            lo, hi = bbox(o0)
            dx = (hi.x - lo.x) * 1.25 + 1.0
            o1 = import_glb(os.path.join(KIT, a["lod1"]["path"]), (dx, 0, 0))
            objs = o0 + o1
            label = "%s  LOD0 %d / LOD1 %d" % (a["id"], a["lod0"]["tris"], a["lod1"]["tris"])
            if "impostor" in a:
                oi = import_glb(os.path.join(KIT, a["impostor"]["path"]), (2 * dx, 0, 0))
                objs += oi
                label += " / imp %d" % a["impostor"]["tris"]
            tint_backfaces()
            p = os.path.join(tmp, "%s_%s.png" % (cat, a["id"]))
            frame_and_render(objs, label, p, sc)
            tiles.append(p)
        if cat == "city":
            R = load_regions("city")
            for fs, roof, floors in (("residential", "roof_gable", 3), ("commercial", "roof_flat_parapet", 3),
                                     ("industrial", "roof_flat_parapet", 1), ("highrise", "roof_flat_parapet", 9)):
                sc = setup_scene(samples)
                mats = make_materials("city")
                ob, H = facade_building(R, mats, fs, "facade_" + fs, "facade_%s_ground" % fs, floors)
                ra = next(x for x in man["assets"] if x["id"] == roof)
                rf = import_glb(os.path.join(KIT, ra["lod0"]["path"]), (0, 0, H - ra.get("design_origin_m", [0, 0, 0])[1]))
                for o in rf:
                    if o.parent is None:
                        o.scale = (18 / 12, 12 / 8, 1) if roof == "roof_gable" else (18 / 10, 12 / 10, 1)
                tint_backfaces()
                p = os.path.join(tmp, "city_facade_%s.png" % fs)
                frame_and_render([ob] + rf, "facade_%s (+ground) on 18x12 m footprint" % fs, p, sc)
                tiles.append(p)
        compose(tiles, os.path.join(out, cat + "_sheet.png"), os.path.join(KIT, "previews", cat + "_sheet.png"))
        print("SHEET", cat, len(tiles))


if __name__ == "__main__":
    main()
