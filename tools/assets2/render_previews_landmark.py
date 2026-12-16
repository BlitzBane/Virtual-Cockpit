"""QA preview tiles for section 3 (landmark kit). Blender 4.2 LTS, headless, Cycles CPU.

  blender -b --factory-startup --python tools/assets2/render_previews_landmark.py -- <tiles_dir>
  python3 tools/assets2/compose_previews_landmark.py <tiles_dir> <out_dir> --repo-copy

Renders every landmark asset (LOD0 large, LOD1 inset) with the day atlas and back faces in MAGENTA (camera rays
only) so open or inverted geometry stands out; the crane and wind turbine assembled from their parts through the
manifest attach points; three copies of each tileable span laid end to end (overall view + close-up on a joint);
and night tiles (night atlas as emission over the day atlas).
"""
import json
import math
import os
import sys

import bpy
from mathutils import Euler, Matrix, Vector

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KIT = os.path.join(ROOT, "assets", "kit")
argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else []
OUT = argv[0] if argv else "/tmp/landmark_tiles"
ONLY = argv[1].split(",") if len(argv) > 1 else None
os.makedirs(OUT, exist_ok=True)
man = json.load(open(os.path.join(KIT, "manifest.json")))
assets = [a for a in man["assets"] if a["category"] == "landmark"]
byid = {a["id"]: a for a in assets}
CONV = Matrix(((1, 0, 0, 0), (0, 0, -1, 0), (0, 1, 0, 0), (0, 0, 0, 1)))   # glTF -> Blender


def reset():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = 24
    sc.cycles.use_denoising = False
    sc.view_settings.view_transform = "Standard"
    w = bpy.data.worlds.new("w")
    w.use_nodes = True
    w.node_tree.nodes["Background"].inputs[0].default_value = (0.50, 0.58, 0.68, 1)
    w.node_tree.nodes["Background"].inputs[1].default_value = 0.7
    sc.world = w
    return sc


def material(night=False):
    m = bpy.data.materials.new("atlas_night" if night else "atlas")
    m.use_nodes = True
    nt = m.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    day = nt.nodes.new("ShaderNodeTexImage")
    day.image = bpy.data.images.load(os.path.join(KIT, "atlas", "landmark.png"))
    surf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    surf.inputs["Roughness"].default_value = 0.85
    nt.links.new(day.outputs[0], surf.inputs["Base Color"])
    if night:
        tex = nt.nodes.new("ShaderNodeTexImage")
        tex.image = bpy.data.images.load(os.path.join(KIT, "atlas", "landmark_night.png"))
        surf.inputs["Emission Strength"].default_value = 3.0
        nt.links.new(tex.outputs[0], surf.inputs["Emission Color"])
    geo = nt.nodes.new("ShaderNodeNewGeometry")
    mix = nt.nodes.new("ShaderNodeMixShader")
    back = nt.nodes.new("ShaderNodeEmission")
    back.inputs[0].default_value = (1, 0, 1, 1)
    lp = nt.nodes.new("ShaderNodeLightPath")
    mul = nt.nodes.new("ShaderNodeMath")
    mul.operation = "MULTIPLY"
    nt.links.new(geo.outputs["Backfacing"], mul.inputs[0])
    nt.links.new(lp.outputs["Is Camera Ray"], mul.inputs[1])
    nt.links.new(mul.outputs[0], mix.inputs[0])
    nt.links.new(surf.outputs[0], mix.inputs[1])
    nt.links.new(back.outputs[0], mix.inputs[2])
    nt.links.new(mix.outputs[0], out.inputs[0])
    return m


def load(aid, mat, T=None, lod="lod0"):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=os.path.join(KIT, byid[aid][lod]["path"]))
    objs = [o for o in bpy.data.objects if o not in before and o.type == "MESH"]
    for o in objs:
        o.data.materials.clear()
        o.data.materials.append(mat)
        if T is not None:
            o.matrix_world = CONV @ T @ CONV.inverted() @ o.matrix_world
    return objs


def bbox(objs):
    pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def ground(mn, mx, night=False):
    s = max((mx - mn).length, 2.0) * 4
    bpy.ops.mesh.primitive_plane_add(size=s, location=((mn.x + mx.x) / 2, (mn.y + mx.y) / 2, -0.02))
    g = bpy.context.object
    gm = bpy.data.materials.new("g")
    gm.use_nodes = True
    gm.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.04, 0.045, 0.05, 1) if night else (0.30, 0.33, 0.28, 1)
    g.data.materials.append(gm)


def camera_light(sc, c, r, res, night=False, az=35, el=22, lens=50):
    cam = bpy.data.cameras.new("c")
    cam.lens = lens
    co = bpy.data.objects.new("c", cam)
    sc.collection.objects.link(co)
    d = Vector((math.sin(math.radians(az)) * math.cos(math.radians(el)), -math.cos(math.radians(az)) * math.cos(math.radians(el)), math.sin(math.radians(el))))
    fov = 2 * math.atan(18.0 / lens)
    dist = r / math.tan(fov / 2 * 0.95) * 1.05
    co.location = c + d * dist
    co.rotation_euler = (-d).to_track_quat("-Z", "Y").to_euler()
    cam.clip_start = max(0.1, dist * 0.002)
    cam.clip_end = dist * 6
    sc.camera = co
    sun = bpy.data.lights.new("s", "SUN")
    sun.energy = 0.15 if night else 3.2
    so = bpy.data.objects.new("s", sun)
    so.rotation_euler = Euler((math.radians(50), math.radians(10), math.radians(30)))
    sc.collection.objects.link(so)
    if night:
        sc.world.node_tree.nodes["Background"].inputs[0].default_value = (0.01, 0.012, 0.025, 1)
        sc.world.node_tree.nodes["Background"].inputs[1].default_value = 0.25
    sc.render.resolution_x = sc.render.resolution_y = res


def frame(objs, sc, res, night=False, az=35, el=22):
    mn, mx = bbox(objs)
    ground(mn, mx, night)
    camera_light(sc, (mn + mx) / 2, max((mx - mn).length / 2, 0.3), res, night, az, el)


def render(name):
    bpy.context.scene.render.filepath = os.path.join(OUT, name)
    bpy.ops.render.render(write_still=True)


def V(v):
    return Vector(v)


def tile(aid, lod, res, night=False, az=35, el=22):
    sc = reset()
    objs = load(aid, material(night), lod=lod)
    frame(objs, sc, res, night, az, el)
    render("%s_%s%s.png" % (aid, lod, "_night" if night else ""))


def crane(night=False):
    sc = reset()
    mat = material(night)
    objs = load("container_crane", mat)
    hinge = V(byid["container_crane"]["attach_points_m"]["boom_hinge"])
    objs += load("container_crane_boom", mat, Matrix.Translation(hinge))
    # second crane 40 m along the quay with the boom stowed (80 deg)
    off = Vector((40, 0, 0))
    objs += load("container_crane", mat, Matrix.Translation(off))
    objs += load("container_crane_boom", mat, Matrix.Translation(off + hinge) @ Matrix.Rotation(math.radians(-80), 4, "X"))
    frame(objs, sc, 768, night, az=60, el=20)
    render("assembly_crane%s.png" % ("_night" if night else ""))


def turbine(night=False):
    sc = reset()
    mat = material(night)
    objs = load("wind_turbine_tower_nacelle", mat)
    hub = V(byid["wind_turbine_tower_nacelle"]["attach_points_m"]["rotor_hub"])
    hc = V(byid["wind_turbine_rotor"]["attach_points_m"]["hub_centre"])
    objs += load("wind_turbine_rotor", mat, Matrix.Translation(hub) @ Matrix.Rotation(math.radians(20), 4, "Z") @ Matrix.Translation(-hc))
    frame(objs, sc, 768, night, az=25, el=12)
    render("assembly_turbine%s.png" % ("_night" if night else ""))


def tiling(aid, night=False):
    a = byid[aid]
    step = V(a["attach_points_m"]["next_segment_origin"])
    sc = reset()
    mat = material(night)
    objs = []
    for k in (-1, 0, 1):
        objs += load(aid, mat, Matrix.Translation(step * k))
    az = 70 if a["tileable_axis"] == "+Z" else 20
    frame(objs, sc, 768, night, az=az, el=18)
    render("tiling_%s%s.png" % (aid, "_night" if night else ""))
    if night:
        return
    # close-up on the joint between copy 0 and copy 1
    sc = reset()
    mat = material(False)
    for k in (0, 1):
        load(aid, mat, Matrix.Translation(step * k))
    L = a["segment_length_m"]
    jt = step * 0.5
    y = a.get("deck_height_m", a.get("crest_height_m", 10))
    c = CONV @ Vector((jt.x, y, jt.z))
    c = Vector((c.x, c.y, c.z))
    ground(c - Vector((L, L, 0)), c + Vector((L, L, 0)))
    camera_light(sc, c, max(L * 0.12, 8.0), 512, False, az=az + 25, el=32)
    render("tiling_%s_joint.png" % aid)


if __name__ == "__main__":
    jobs = []
    for a in assets:
        jobs.append(("tile", a["id"], "lod0", 384))
        jobs.append(("tile", a["id"], "lod1", 160))
    for t in ("bridge_cable_stay_span", "bridge_truss_span", "dam_wall_segment"):
        jobs.append(("tiling", t, False))
    jobs.append(("tiling", "bridge_cable_stay_span", True))
    jobs += [("crane", False), ("crane", True), ("turbine", False)]
    for aid in ("stadium_large", "worship_dome", "monument_tower", "worship_tiered_roof", "lighthouse", "power_plant_hall"):
        jobs.append(("tile", aid, "lod0", 384, True))
    for j in jobs:
        if ONLY and not any(o in str(j) for o in ONLY):
            continue
        {"tile": tile, "tiling": tiling, "crane": crane, "turbine": turbine}[j[0]](*j[1:])
    print("TILES DONE", OUT)
