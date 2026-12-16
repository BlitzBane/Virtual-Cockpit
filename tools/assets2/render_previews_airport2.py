"""QA preview sheet for section 6 (Blender 4.2 LTS, headless, Cycles CPU).

  blender -b --factory-startup --python tools/assets2/render_previews_airport2.py -- <out_dir>

Renders every airport2 asset (LOD0 large, LOD1 inset) with the day atlas, back faces in MAGENTA so open or
inverted geometry stands out, plus an assembled jet bridge (parts snapped by their manifest attach points) and a
night tile row (night atlas as emission). Tiles are composited into PNG sheets with Pillow-free Blender image ops
by the companion step in build_section6.py.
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
OUT = argv[0] if argv else "/tmp/airport2_tiles"
os.makedirs(OUT, exist_ok=True)
man = json.load(open(os.path.join(KIT, "manifest.json")))
assets = [a for a in man["assets"] if a["category"] == "airport2"]
byid = {a["id"]: a for a in assets}


def reset():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.device = "CPU"
    sc.cycles.samples = 24
    sc.cycles.use_denoising = False
    sc.render.film_transparent = False
    sc.view_settings.view_transform = "Standard"
    w = bpy.data.worlds.new("w")
    w.use_nodes = True
    w.node_tree.nodes["Background"].inputs[0].default_value = (0.42, 0.46, 0.52, 1)
    w.node_tree.nodes["Background"].inputs[1].default_value = 0.6
    sc.world = w
    return sc


def material(night=False):
    m = bpy.data.materials.new("atlas_night" if night else "atlas")
    m.use_nodes = True
    nt = m.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    tex = nt.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.load(os.path.join(KIT, "atlas", "airport2_night.png" if night else "airport2.png"))
    tex.interpolation = "Closest" if night else "Linear"
    geo = nt.nodes.new("ShaderNodeNewGeometry")
    mix = nt.nodes.new("ShaderNodeMixShader")
    back = nt.nodes.new("ShaderNodeEmission")
    back.inputs[0].default_value = (1, 0, 1, 1)
    if night:
        day = nt.nodes.new("ShaderNodeTexImage")
        day.image = bpy.data.images.load(os.path.join(KIT, "atlas", "airport2.png"))
        bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
        nt.links.new(day.outputs[0], bsdf.inputs["Base Color"])
        bsdf.inputs["Emission Strength"].default_value = 3.0
        nt.links.new(tex.outputs[0], bsdf.inputs["Emission Color"])
        surf = bsdf
    else:
        surf = nt.nodes.new("ShaderNodeBsdfPrincipled")
        surf.inputs["Roughness"].default_value = 0.85
        nt.links.new(tex.outputs[0], surf.inputs["Base Color"])
    # magenta only for camera rays, so hidden internal back faces do not tint neighbours via bounce light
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


def load(path, mat, mw=None):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=path)
    objs = [o for o in bpy.data.objects if o not in before and o.type == "MESH"]
    for o in objs:
        o.data.materials.clear()
        o.data.materials.append(mat)
        if mw is not None:
            o.matrix_world = mw @ o.matrix_world
    return objs


def bbox(objs):
    pts = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
    mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
    return mn, mx


def ground(sc, mn, mx, night=False):
    s = max((mx - mn).length, 2.0) * 3
    bpy.ops.mesh.primitive_plane_add(size=s, location=((mn.x + mx.x) / 2, (mn.y + mx.y) / 2, 0))
    g = bpy.context.object
    gm = bpy.data.materials.new("g")
    gm.use_nodes = True
    gm.node_tree.nodes["Principled BSDF"].inputs["Base Color"].default_value = (0.05, 0.05, 0.055, 1) if night else (0.33, 0.33, 0.32, 1)
    g.data.materials.append(gm)


def camera_light(sc, mn, mx, res, night=False, az=35, el=22):
    c = (mn + mx) / 2
    r = max((mx - mn).length / 2, 0.3)
    cam = bpy.data.cameras.new("c")
    cam.lens = 50
    co = bpy.data.objects.new("c", cam)
    sc.collection.objects.link(co)
    # Blender is Z-up; glTF +Z (front) imports as Blender -Y. View from front-right: Blender (+X, -Y).
    d = Vector((math.sin(math.radians(az)) * math.cos(math.radians(el)), -math.cos(math.radians(az)) * math.cos(math.radians(el)), math.sin(math.radians(el))))
    dist = r / math.tan(math.radians(36 / 2 * 0.95)) * 1.08
    co.location = c + d * dist
    co.rotation_euler = (-d).to_track_quat("-Z", "Y").to_euler()
    sc.camera = co
    sun = bpy.data.lights.new("s", "SUN")
    sun.energy = 0.25 if night else 3.2
    so = bpy.data.objects.new("s", sun)
    so.rotation_euler = Euler((math.radians(50), math.radians(10), math.radians(30)))
    sc.collection.objects.link(so)
    if night:
        sc.world.node_tree.nodes["Background"].inputs[0].default_value = (0.01, 0.012, 0.02, 1)
        sc.world.node_tree.nodes["Background"].inputs[1].default_value = 0.3
    sc.render.resolution_x = sc.render.resolution_y = res


def render(path):
    bpy.context.scene.render.filepath = path
    bpy.ops.render.render(write_still=True)


def gl2bl(v):
    """glTF (x, y, z) -> Blender (x, -z, y)."""
    return Vector((v[0], -v[2], v[1]))


def tile(aid, lod, res, night=False):
    sc = reset()
    mat = material(night)
    objs = load(os.path.join(KIT, byid[aid][lod]["path"]), mat)
    mn, mx = bbox(objs)
    ground(sc, mn, mx, night)
    camera_light(sc, mn, mx, res, night)
    render(os.path.join(OUT, "%s_%s%s.png" % (aid, lod, "_night" if night else "")))


def jet_bridge(night=False):
    """Assemble the parts with the manifest attach points (yaw 0, pitch +1.5 deg up toward the cab, inner 60 % extended)."""
    sc = reset()
    mat = material(night)
    A = lambda i: byid[i]["attach_points_m"]
    objs = load(os.path.join(KIT, byid["jb2_rotunda"]["lod0"]["path"]), mat)
    pitch = math.radians(1.5)
    # world (glTF coords) transforms
    T_out = Matrix.Translation(Vector(A("jb2_rotunda")["tunnel_outer_pivot"])) @ Matrix.Rotation(-pitch, 4, "X")
    a, b = Vector(A("jb2_tunnel_outer")["inner_rear_retracted"]), Vector(A("jb2_tunnel_outer")["inner_rear_extended"])
    T_in = T_out @ Matrix.Translation(a.lerp(b, 0.6))
    T_cab = T_in @ Matrix.Translation(Vector(A("jb2_tunnel_inner")["cab_joint"])) @ Matrix.Rotation(pitch, 4, "X")
    mount = T_in @ Vector(A("jb2_tunnel_inner")["bogie_mount"])
    T_bog = Matrix.Translation(Vector((mount.x, 0.0, mount.z)))
    T_slv = Matrix.Translation(mount - Vector((0, A("jb2_column_sleeve")["tunnel_mount"][1], 0)))
    conv = Matrix(((1, 0, 0, 0), (0, 0, -1, 0), (0, 1, 0, 0), (0, 0, 0, 1)))   # glTF -> Blender
    for pid, T in (("jb2_tunnel_outer", T_out), ("jb2_tunnel_inner", T_in), ("jb2_cab", T_cab), ("jb2_bogie", T_bog), ("jb2_column_sleeve", T_slv)):
        # importer already converts the file's own coords; wrap our glTF-space transform in the axis change
        objs += load(os.path.join(KIT, byid[pid]["lod0"]["path"]), mat, conv @ T @ conv.inverted())
    mn, mx = bbox(objs)
    ground(sc, mn, mx, night)
    camera_light(sc, mn, mx, 1024, night, az=55, el=18)
    render(os.path.join(OUT, "jet_bridge_assembled%s.png" % ("_night" if night else "")))
    return {"tunnel_underside_at_mount_m": round(mount.y, 3), "cab_joint_m": [round(v, 3) for v in (T_cab @ Vector((0, 0, 0)))]}


if __name__ == "__main__":
    info = jet_bridge()
    jet_bridge(night=True)
    for a in assets:
        tile(a["id"], "lod0", 384)
        tile(a["id"], "lod1", 160)
    for aid in ("jb2_cab", "stand_stop_board", "twy_sign_3", "catering_truck", "als_light_bar", "stand_number_sign"):
        tile(aid, "lod0", 384, night=True)
    json.dump(info, open(os.path.join(OUT, "jet_bridge_info.json"), "w"))
    print("TILES DONE", OUT, info)
