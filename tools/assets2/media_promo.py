"""Section 7 promo video: 3D shots rendered in Blender 4.2 (Eevee) from Virtual Cockpit kit assets only.

  blender -b --factory-startup --python tools/assets2/media_promo.py -- <shot> <out_dir> [res] [first] [last] [samples]

Shots (24 fps, square frames so one render serves both the 16:9 and the 9:16 crop):
  s1_airport  6.5 s  generic airport at sunset (terminal, jet bridges, tower, apron vehicles, trees)
  s2_taxi     5.5 s  cockpit-eye taxi along the connector and line-up on the runway
  s3_takeoff  6.5 s  take-off roll past the runway edge lights, rotation and initial climb
  s4_clouds   6.5 s  climb through a cumulus layer into the sunset above the clouds
  s5_city     7.0 s  night cruise over a lit city (facade-set blocks, landmarks, night-lights ground glow)

Kit assets used: assets/kit (airport, airport2, airside, nature, city facade sets, landmark + their day/night atlases),
assets/sky (clouds, sun, moon, stars), assets/terrain (grassland detail texture + class tint), assets/night (one
night-lights block for the distant ground glow). The kit has no aircraft model, so every flying shot is a cockpit-eye
camera. Runway / taxiway paint, ground planes and road strips are plain scene geometry, not kit models.
CC0 1.0 - original work for Virtual Cockpit.
"""
import json
import math
import os
import random
import sys

import bpy
from mathutils import Matrix, Vector

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
A = os.path.join(ROOT, "assets")
KIT = os.path.join(A, "kit")
MAN = json.load(open(os.path.join(KIT, "manifest.json")))
BY = {a["id"]: a for a in MAN["assets"]}
FPS = 24
SHOTS = {"s1_airport": 156, "s2_taxi": 132, "s3_takeoff": 156, "s4_clouds": 156, "s5_city": 168}
SUN_DIR = Vector((0.45, 1.0, 0.09)).normalized()       # towards the low sun: ahead-right of the runway heading (+Y)
random.seed(7)


# ------------------------------------------------------------------ scene basics
def reset(res, samples):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "BLENDER_EEVEE_NEXT"
    sc.eevee.taa_render_samples = samples
    sc.eevee.use_shadows = True
    sc.render.resolution_x = sc.render.resolution_y = res
    sc.render.fps = FPS
    sc.render.image_settings.file_format = "JPEG"
    sc.render.image_settings.quality = 94
    sc.view_settings.view_transform = "AgX"
    sc.view_settings.look = "AgX - Medium High Contrast"
    sc.render.film_transparent = False
    sc.view_layers[0].use_pass_mist = True
    return sc


def img(path, alpha="STRAIGHT", cs="sRGB"):
    im = bpy.data.images.load(path, check_existing=True)
    im.alpha_mode = alpha
    im.colorspace_settings.name = cs
    return im


_MAT = {}


def kit_mat(cat, night):
    key = (cat, round(night, 3))
    if key in _MAT:
        return _MAT[key]
    m = bpy.data.materials.new("kit_%s_%.2f" % key)
    m.use_nodes = True
    nt = m.node_tree
    b = nt.nodes["Principled BSDF"]
    b.inputs["Roughness"].default_value = 0.8
    t = nt.nodes.new("ShaderNodeTexImage")
    t.image = img(os.path.join(KIT, "atlas", cat + ".png"))
    nt.links.new(t.outputs[0], b.inputs["Base Color"])
    if cat == "nature":
        nt.links.new(t.outputs[1], b.inputs["Alpha"])
        m.surface_render_method = "DITHERED"
    npath = os.path.join(KIT, "atlas", cat + "_night.png")
    if night > 0 and os.path.isfile(npath):
        tn = nt.nodes.new("ShaderNodeTexImage")
        tn.image = img(npath)
        # separate Emission + Add Shader: Principled emission fed by an image gave inf pixels in Eevee Next 4.2 here
        em = nt.nodes.new("ShaderNodeEmission")
        nt.links.new(tn.outputs[0], em.inputs[0])
        em.inputs[1].default_value = night
        add = nt.nodes.new("ShaderNodeAddShader")
        out = nt.nodes["Material Output"]
        nt.links.new(b.outputs[0], add.inputs[0])
        nt.links.new(em.outputs[0], add.inputs[1])
        nt.links.new(add.outputs[0], out.inputs[0])
    _MAT[key] = m
    return m


_PROTO = {}


def proto(aid, lod="lod0"):
    k = (aid, lod)
    if k not in _PROTO:
        before = set(bpy.data.objects)
        bpy.ops.import_scene.gltf(filepath=os.path.join(KIT, BY[aid][lod]["path"]))
        objs = [o for o in bpy.data.objects if o not in before]
        me = [o for o in objs if o.type == "MESH"][0].data
        for o in objs:
            bpy.data.objects.remove(o)
        _PROTO[k] = me
    return _PROTO[k]


NIGHT = {}


def place(aid, loc, yaw=0.0, s=1.0, lod="lod0", M=None):
    """yaw in degrees about +Z. Kit glTF front (+Z) imports as Blender -Y."""
    me = proto(aid, lod)
    ob = bpy.data.objects.new(aid, me)
    bpy.context.scene.collection.objects.link(ob)
    cat = BY[aid]["category"]
    if not me.materials:
        me.materials.append(None)
    ob.material_slots[0].link = "OBJECT"
    ob.material_slots[0].material = kit_mat(cat, NIGHT.get(cat, 0.0))
    if M is not None:
        ob.matrix_world = M
    else:
        ob.location = loc
        ob.rotation_euler = (0, 0, math.radians(yaw))
        ob.scale = (s, s, s)
    return ob


def gl(v):
    """glTF local (x, y, z) -> Blender local (x, -z, y)."""
    return Vector((v[0], -v[2], v[1]))


def flat_mat(name, rgb, rough=0.9, emit=None, estr=0.0, noise=0.0):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    b = nt.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (*rgb, 1)
    b.inputs["Roughness"].default_value = rough
    if noise:
        n = nt.nodes.new("ShaderNodeTexNoise")
        n.inputs["Scale"].default_value = 0.08
        r = nt.nodes.new("ShaderNodeMixRGB")
        r.blend_type = "MULTIPLY"
        r.inputs[0].default_value = noise
        r.inputs[1].default_value = (*rgb, 1)
        nt.links.new(n.outputs["Fac"], r.inputs[2])
        nt.links.new(r.outputs[0], b.inputs["Base Color"])
    if emit:
        b.inputs["Emission Color"].default_value = (*emit, 1)
        b.inputs["Emission Strength"].default_value = estr
    return m


def quad_mesh(name, quads, mat, uvs=None):
    verts, faces, uvl = [], [], []
    for qi, q in enumerate(quads):
        base = len(verts)
        verts += [tuple(p) for p in q]
        faces.append((base, base + 1, base + 2, base + 3))
        if uvs:
            uvl += uvs[qi]
    me = bpy.data.meshes.new(name)
    me.from_pydata(verts, [], faces)
    if uvs:
        lay = me.uv_layers.new()
        for i, d in enumerate(lay.data):
            d.uv = uvl[i]
    me.materials.append(mat)
    ob = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(ob)
    return ob


def rect(x0, y0, x1, y1, z=0.0):
    return [(x0, y0, z), (x1, y0, z), (x1, y1, z), (x0, y1, z)]


def terrain_mat(code="30", scale_mul=1.0, dark=1.0):
    tc = json.load(open(os.path.join(A, "terrain", "terrain_classes.json")))["classes"][code]
    h = tc["tint"].lstrip("#")
    tint = [((int(h[i:i + 2], 16) / 255.0) ** 2.2) * dark for i in (0, 2, 4)]
    m = bpy.data.materials.new("terrain_" + code)
    m.use_nodes = True
    nt = m.node_tree
    b = nt.nodes["Principled BSDF"]
    b.inputs["Roughness"].default_value = 0.95
    tx = nt.nodes.new("ShaderNodeTexCoord")
    mp = nt.nodes.new("ShaderNodeMapping")
    s = 1.0 / (tc["tile_size_m"] * scale_mul)
    mp.inputs["Scale"].default_value = (s, s, s)
    nt.links.new(tx.outputs["Object"], mp.inputs[0])
    t = nt.nodes.new("ShaderNodeTexImage")
    t.image = img(os.path.join(A, "terrain", tc["texture"] + "_albedo.png"))
    nt.links.new(mp.outputs[0], t.inputs[0])
    mul = nt.nodes.new("ShaderNodeMixRGB")
    mul.blend_type = "MULTIPLY"
    mul.inputs[0].default_value = 1.0
    nt.links.new(t.outputs[0], mul.inputs[1])
    mul.inputs[2].default_value = (tint[0] * 2.2, tint[1] * 2.2, tint[2] * 2.2, 1)
    nt.links.new(mul.outputs[0], b.inputs["Base Color"])
    return m


def ground(size, mat, z=0.0, c=(0, 0)):
    return quad_mesh("ground", [rect(c[0] - size, c[1] - size, c[0] + size, c[1] + size, z)], mat)


def sky_world(kind="sunset", stars=False):
    w = bpy.data.worlds.new("w")
    w.use_nodes = True
    nt = w.node_tree
    bg = nt.nodes["Background"]
    tc = nt.nodes.new("ShaderNodeTexCoord")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    nt.links.new(tc.outputs["Generated"], sep.inputs[0])
    ramp = nt.nodes.new("ShaderNodeValToRGB")
    nt.links.new(sep.outputs["Z"], ramp.inputs[0])
    els = ramp.color_ramp.elements
    if kind == "sunset":
        cols = [(0.0, (0.10, 0.06, 0.05)), (0.5, (1.0, 0.42, 0.16)), (0.56, (0.85, 0.42, 0.30)), (0.68, (0.30, 0.26, 0.42)), (1.0, (0.03, 0.05, 0.14))]
    else:
        cols = [(0.0, (0.0, 0.0, 0.0)), (0.5, (0.035, 0.03, 0.045)), (0.53, (0.012, 0.014, 0.03)), (1.0, (0.002, 0.003, 0.008))]
    els[0].position, els[0].color = cols[0][0], (*cols[0][1], 1)
    els[1].position, els[1].color = cols[-1][0], (*cols[-1][1], 1)
    for p, c in cols[1:-1]:
        e = els.new(p)
        e.color = (*c, 1)
    # sun glow: dot(direction, sun)^n
    col = ramp.outputs[0]
    if kind == "sunset":
        dp = nt.nodes.new("ShaderNodeVectorMath")
        dp.operation = "DOT_PRODUCT"
        nt.links.new(tc.outputs["Generated"], dp.inputs[0])
        dp.inputs[1].default_value = tuple(SUN_DIR)
        pw = nt.nodes.new("ShaderNodeMath")
        pw.operation = "POWER"
        cl = nt.nodes.new("ShaderNodeMath")
        cl.operation = "MAXIMUM"
        cl.inputs[1].default_value = 0.0
        nt.links.new(dp.outputs["Value"], cl.inputs[0])
        nt.links.new(cl.outputs[0], pw.inputs[0])
        pw.inputs[1].default_value = 24.0
        mx = nt.nodes.new("ShaderNodeMixRGB")
        mx.blend_type = "ADD"
        nt.links.new(pw.outputs[0], mx.inputs[0])
        nt.links.new(col, mx.inputs[1])
        mx.inputs[2].default_value = (1.6, 0.7, 0.28, 1)
        col = mx.outputs[0]
    if stars:
        st = nt.nodes.new("ShaderNodeTexEnvironment")
        st.image = img(os.path.join(A, "sky", "stars_equirect.png"))
        ad = nt.nodes.new("ShaderNodeMixRGB")
        ad.blend_type = "ADD"
        ad.inputs[0].default_value = 0.8
        nt.links.new(col, ad.inputs[1])
        nt.links.new(st.outputs[0], ad.inputs[2])
        col = ad.outputs[0]
    nt.links.new(col, bg.inputs[0])
    bg.inputs[1].default_value = 1.0
    bpy.context.scene.world = w
    return w


def sun_lamp(energy=3.5, color=(1.0, 0.62, 0.38)):
    l = bpy.data.lights.new("sun", "SUN")
    l.energy = energy
    l.color = color
    l.angle = math.radians(1.0)
    o = bpy.data.objects.new("sun", l)
    bpy.context.scene.collection.objects.link(o)
    o.rotation_euler = (-SUN_DIR).to_track_quat("-Z", "Y").to_euler()
    amb = bpy.data.lights.new("fill", "SUN")
    amb.energy = energy * 0.18
    amb.color = (0.45, 0.5, 0.75)
    ao = bpy.data.objects.new("fill", amb)
    bpy.context.scene.collection.objects.link(ao)
    ao.rotation_euler = (math.radians(30), 0, math.radians(200))
    return o


def sprite(path, x, y, w, h, size, centre, mat_kind="premul", tint=(1, 1, 1), strength=1.0, face=None, base_v=0.5):
    """Billboard quad from a rect of a kit sprite atlas, facing the camera via a Track To constraint."""
    im = img(path, alpha="CHANNEL_PACKED")
    W, H = im.size
    m = bpy.data.materials.new("spr")
    m.use_nodes = True
    nt = m.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    t = nt.nodes.new("ShaderNodeTexImage")
    t.image = im
    t.extension = "CLIP"
    em = nt.nodes.new("ShaderNodeEmission")
    tn = nt.nodes.new("ShaderNodeMixRGB")
    tn.blend_type = "MULTIPLY"
    tn.inputs[0].default_value = 1.0
    nt.links.new(t.outputs[0], tn.inputs[1])
    tn.inputs[2].default_value = (*tint, 1)
    nt.links.new(tn.outputs[0], em.inputs[0])
    em.inputs[1].default_value = strength
    tr = nt.nodes.new("ShaderNodeBsdfTransparent")
    inv = nt.nodes.new("ShaderNodeMath")
    inv.operation = "SUBTRACT"
    inv.inputs[0].default_value = 1.0
    nt.links.new(t.outputs[1], inv.inputs[1])
    cr = nt.nodes.new("ShaderNodeCombineColor")
    for i in range(3):
        nt.links.new(inv.outputs[0], cr.inputs[i])
    nt.links.new(cr.outputs[0], tr.inputs[0])
    add = nt.nodes.new("ShaderNodeAddShader")
    nt.links.new(tr.outputs[0], add.inputs[0])
    nt.links.new(em.outputs[0], add.inputs[1])
    nt.links.new(add.outputs[0], out.inputs[0])
    m.surface_render_method = "BLENDED"
    m.use_backface_culling = False
    sw, sh = size
    v0 = -base_v * sh
    q = [(-sw / 2, 0, v0), (sw / 2, 0, v0), (sw / 2, 0, v0 + sh), (-sw / 2, 0, v0 + sh)]
    u0, u1 = x / W, (x + w) / W
    t0, t1 = 1 - (y + h) / H, 1 - y / H
    ob = quad_mesh("spr", [q], m, [[(u0, t0), (u1, t0), (u1, t1), (u0, t1)]])
    ob.location = centre
    ob.visible_shadow = False
    if face is not None:
        c = ob.constraints.new("TRACK_TO")
        c.target = face
        c.track_axis = "TRACK_NEGATIVE_Y"
        c.up_axis = "UP_Z"
    return ob


# ------------------------------------------------------------------ camera
def camera(lens=22):
    cd = bpy.data.cameras.new("cam")
    cd.lens = lens
    cd.sensor_width = 36
    cd.clip_start = 0.5
    cd.clip_end = 120000
    co = bpy.data.objects.new("cam", cd)
    bpy.context.scene.collection.objects.link(co)
    bpy.context.scene.camera = co
    return co


def key_cam(co, f, pos, heading, pitch=0.0, roll=0.0):
    """heading: degrees clockwise from +Y (north); pitch up positive."""
    co.location = pos
    co.rotation_euler = (math.radians(90 + pitch), math.radians(roll), math.radians(-heading))
    co.keyframe_insert("location", frame=f)
    co.keyframe_insert("rotation_euler", frame=f)


def look_cam(co, f, pos, target, roll=0.0):
    d = (Vector(target) - Vector(pos))
    hd = math.degrees(math.atan2(d.x, d.y))
    pt = math.degrees(math.atan2(d.z, math.hypot(d.x, d.y)))
    key_cam(co, f, pos, hd, pt, roll)


def smooth(t):
    return t * t * (3 - 2 * t)


def compositor(glare=True, mist_rgb=(0.9, 0.5, 0.3), mist_amt=0.6, mist_start=300, mist_depth=9000):
    sc = bpy.context.scene
    if os.environ.get("VC_NOGLARE"):
        glare = False
    if os.environ.get("VC_NOMIST"):
        mist_amt = 0
    sc.use_nodes = True
    nt = sc.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    rl = nt.nodes.new("CompositorNodeRLayers")
    comp = nt.nodes.new("CompositorNodeComposite")
    cur = rl.outputs["Image"]
    if sc.world:
        sc.world.mist_settings.start = mist_start
        sc.world.mist_settings.depth = mist_depth
        sc.world.mist_settings.falloff = "QUADRATIC"
    if mist_amt > 0:
        mm = nt.nodes.new("CompositorNodeMath")
        mm.operation = "MULTIPLY"
        nt.links.new(rl.outputs["Mist"], mm.inputs[0])
        mm.inputs[1].default_value = mist_amt
        mx = nt.nodes.new("CompositorNodeMixRGB")
        nt.links.new(mm.outputs[0], mx.inputs[0])
        nt.links.new(cur, mx.inputs[1])
        mx.inputs[2].default_value = (*mist_rgb, 1)
        cur = mx.outputs[0]
    if glare:
        g = nt.nodes.new("CompositorNodeGlare")
        g.glare_type = "FOG_GLOW"
        g.quality = "MEDIUM"
        g.threshold = 1.6
        g.size = 6
        g.mix = -0.55
        nt.links.new(cur, g.inputs[0])
        cur = g.outputs[0]
    nt.links.new(cur, comp.inputs[0])


# ------------------------------------------------------------------ airport set (shots 1-3)
RWY_W, RWY_L = 45.0, 3000.0


def airport(night_lights=2.5, buildings_night=0.0):
    if os.environ.get("VC_NONIGHT"):
        night_lights = buildings_night = 0.0
    NIGHT.update({"airside": night_lights, "airport": buildings_night, "airport2": buildings_night, "nature": 0.0})
    ground(15000, terrain_mat("30"), 0.0, (0, 1500))
    asph = flat_mat("asphalt", (0.035, 0.035, 0.037), 0.85, noise=0.4)
    conc = flat_mat("concrete", (0.20, 0.20, 0.19), 0.9, noise=0.3)
    white = flat_mat("paint_w", (0.75, 0.75, 0.72), 0.7)
    yellow = flat_mat("paint_y", (0.75, 0.55, 0.05), 0.7)
    quad_mesh("rwy", [rect(-RWY_W / 2, -60, RWY_W / 2, RWY_L + 60, 0.03)], asph)
    quad_mesh("twy_par", [rect(-191.5, 40, -168.5, RWY_L - 40, 0.03)], asph)
    for yc in (60.0, 1500.0, RWY_L - 60):
        quad_mesh("twy_con", [rect(-180, yc - 11.5, 0, yc + 11.5, 0.025)], asph)
    quad_mesh("apron", [rect(-420, 300, -230, 1300, 0.02)], conc)
    paint = []
    y = 120.0
    while y < RWY_L - 120:
        paint.append(rect(-0.45, y, 0.45, y + 30, 0.05))
        y += 50
    for sx in (-1, 1):
        paint.append(rect(sx * 21.6 - 0.45, 0, sx * 21.6 + 0.45, RWY_L, 0.05))
        for k in range(8):
            x0 = sx * (3.0 + k * 2.3)
            paint.append(rect(min(x0, x0 + sx * 1.8), 6, max(x0, x0 + sx * 1.8), 51, 0.05))
            paint.append(rect(min(x0, x0 + sx * 1.8), RWY_L - 51, max(x0, x0 + sx * 1.8), RWY_L - 6, 0.05))
        paint.append(rect(sx * 6 - 2, 400, sx * 6 + 2, 460, 0.05))
    quad_mesh("rwy_paint", paint, white)
    yl = [rect(-180.3, 60, -179.7, RWY_L - 60, 0.05), rect(-180, 59.7, -12, 60.3, 0.05)]
    for k in range(4):
        yl.append(rect(-62 + k * 1.2, 50, -61.6 + k * 1.2, 70, 0.05))
    quad_mesh("twy_paint", yl, yellow)
    # lights (kit)
    y = 0.0
    while y <= RWY_L:
        for sx in (-1, 1):
            place("runway_edge_light", (sx * 24.0, y, 0.03), 0)
        y += 30.0
    for x in range(-21, 22, 3):
        place("threshold_light", (x, -1.5, 0.03), 180)
        place("threshold_light", (x, RWY_L + 1.5, 0.03), 0)
    for k in range(1, 30):
        place("approach_light", (0, -30.0 * k, 0.0), 180)
    for k in range(4):
        place("papi_unit", (-32 - k * 9, 400, 0.0), 180)
    place("windsock", (60, 300, 0), 30)
    place("ils_localizer_array", (0, RWY_L + 300, 0), 0)
    # terminal along x = -420 (long axis along Y), jet bridges reaching east (+X)
    y = 380.0
    for k in range(18):
        aid = "terminal_glass_facade" if k % 3 == 1 else "terminal_straight"
        place(aid, (-445, y, 0), 0)
        y += 40.0
    place("terminal_pier_end", (-445, y + 0.0, 0), 0)
    for k in range(6):
        yb = 460 + k * 120.0
        root = Matrix.Translation((-430.5, yb, 0)) @ Matrix.Rotation(math.radians(90), 4, "Z")
        place("jb2_rotunda", None, M=root)
        at = BY["jb2_rotunda"]["attach_points_m"]
        T_out = root @ Matrix.Translation(gl(at["tunnel_outer_pivot"]))
        place("jb2_tunnel_outer", None, M=T_out)
        ao = BY["jb2_tunnel_outer"]["attach_points_m"]
        T_in = T_out @ Matrix.Translation(gl(ao["inner_rear_retracted"]).lerp(gl(ao["inner_rear_extended"]), 0.5))
        place("jb2_tunnel_inner", None, M=T_in)
        ai = BY["jb2_tunnel_inner"]["attach_points_m"]
        place("jb2_cab", None, M=T_in @ Matrix.Translation(gl(ai["cab_joint"])))
        mnt = T_in @ gl(ai["bogie_mount"])
        place("jb2_bogie", (mnt.x, mnt.y, 0.0), 90)
        place("stand_stop_board", (-372, yb + 6, 0), -90)
        for j, v in enumerate(("tug", "baggage_cart", "baggage_cart", "uld_dolly", "belt_loader", "gpu", "cone", "cone")):
            if (k + j) % 3 == 0 or v in ("cone",):
                place(v, (-395 + j * 6.5, yb - 28 + (j % 2) * 4, 0), random.choice((0, 90, 180, -90)))
        if k % 2 == 0:
            place("catering_truck", (-360, yb - 40, 0), 90)
        else:
            place("fuel_truck", (-350, yb - 45, 0), 0)
    place("bus", (-300, 380, 0), 90)
    place("control_tower_a", (-330, 1380, 0), 0)
    place("atc_radar_dome", (-300, 1500, 0), 0)
    place("hangar_large", (-420, 1700, 0), -90)
    place("hangar_large", (-420, 1820, 0), -90)
    place("hangar_small", (-330, 1760, 0), -90)
    place("cargo_shed", (-430, 2050, 0), 0)
    for k in range(3):
        place("fuel_farm_tank", (-560 - k * 40, 1450, 0), 0)
    trees = ("tree_palm", "tree_broadleaf", "tree_palm", "tree_shrub", "tree_conifer")
    for k in range(260):
        side = random.choice((-1, 1))
        x = side * random.uniform(260, 1600) if side > 0 else -random.uniform(620, 1800)
        yy = random.uniform(-900, 3800)
        place(trees[k % 5], (x, yy, 0), random.uniform(0, 360), random.uniform(0.8, 1.4), lod="lod1" if abs(x) > 900 else "lod0")
    for k in range(40):
        place(random.choice(("tree_palm", "tree_broadleaf")), (-480 - random.uniform(0, 60), random.uniform(350, 1150), 0), random.uniform(0, 360), random.uniform(0.9, 1.3))
    sun = sprite(os.path.join(A, "sky", "sun.png"), 0, 0, 512, 512, (7000, 7000), SUN_DIR * 60000, tint=(1.0, 0.75, 0.5), strength=6.0)
    return sun


def shot_s1(co, n):
    for f in range(1, n + 1):
        t = smooth((f - 1) / (n - 1))
        pos = (-330 + 20 * t, 520 + 300 * t, 9 + 16 * t)
        tgt = (-440, 640 + 300 * t, 9 + 2 * t)
        look_cam(co, f, pos, tgt)


def shot_s2(co, n):
    # straight east along the connector (y = 60), then a left turn onto the runway heading north
    pts = []
    L1, R = 95.0, 26.0
    total = L1 + math.pi * R / 2 + 40
    for f in range(1, n + 1):
        u = (f - 1) / (n - 1)
        s = total * (0.15 * u + 0.85 * smooth(u))
        if s <= L1:
            x, y, hd = -122 + s, 60.0, 90.0
        elif s <= L1 + math.pi * R / 2:
            a = (s - L1) / R
            x = -122 + L1 + R * math.sin(a)
            y = 60 + R * (1 - math.cos(a))
            hd = 90 - math.degrees(a)
        else:
            x, y, hd = -122 + L1 + R, 60 + R + (s - L1 - math.pi * R / 2), 0.0
        roll = 0.0
        key_cam(co, f, (x, y, 5.0), hd, -3.0, roll)


def shot_s3(co, n):
    y, v, z, pitch = 112.0, 0.0, 5.0, -3.0
    dt = 1.0 / FPS
    for f in range(1, n + 1):
        t = (f - 1) * dt
        if t < 3.6:
            v += 15.0 * dt
        else:
            v = min(v + 3 * dt, 70.0)
        if t > 3.6:
            pitch = min(pitch + 14 * dt, 10.0)
        gamma = max(0.0, min(9.0, (t - 3.9) * 12))
        y += v * dt * math.cos(math.radians(gamma))
        z += v * dt * math.sin(math.radians(gamma))
        key_cam(co, f, (0.0, y, z), 0.0, pitch, 0.0)


# ------------------------------------------------------------------ clouds (shot 4)
def shot_s4(n, res, samples):
    sc = reset(res, samples)
    sc.eevee.use_shadows = False
    sky_world("sunset")
    sun_lamp(3.0)
    ground(60000, terrain_mat("40", 1.0, 0.8))
    co = camera(22)
    cj = json.load(open(os.path.join(A, "sky", "clouds", "clouds.json")))
    cu = cj["atlases"]["cumulus"]
    sca = cj["atlases"]["stratocumulus"]
    speed, gam = 260.0, 22.0
    p0 = Vector((0, 0, 900))
    path = []
    for f in range(1, n + 1):
        t = (f - 1) / FPS
        g = gam * (1 - smooth(min(1, max(0, (t - 4.6) / 1.9)))) + 2
        path.append(p0 + Vector((0, speed * t * math.cos(math.radians(gam)), speed * t * math.sin(math.radians(gam)))))
    for f, p in enumerate(path, 1):
        t = (f - 1) / FPS
        pitch = gam * (1 - smooth(min(1, max(0, (t - 4.4) / 2.0)))) + 3
        key_cam(co, f, p, 8 * math.sin(t * 0.4), pitch, -4 * math.sin(t * 0.7))
    tgt = bpy.data.objects.new("look", None)
    sc.collection.objects.link(tgt)
    tgt.parent = co
    random.seed(11)
    for k in range(170):
        sp = random.choice(cu["sprites"])
        along = random.uniform(-500, 2600)
        side = random.uniform(-2200, 2200)
        if k < 26:
            side = random.uniform(-260, 260)
            along = random.uniform(150, 1500)
        base = random.uniform(1250, 1420)
        sz = random.uniform(0.6, 1.2)
        sprite(os.path.join(A, "sky", "clouds", cu["file"]), sp["x"], sp["y"], sp["w"], sp["h"],
               (sp["world_size_m"][0] * sz, sp["world_size_m"][1] * sz), (side, along, base), tint=(1.0, 0.80, 0.66),
               strength=1.15, face=co, base_v=sp["base_v"])
    for k in range(40):
        sp = random.choice(sca["sprites"])
        sprite(os.path.join(A, "sky", "clouds", sca["file"]), sp["x"], sp["y"], sp["w"], sp["h"],
               (sp["world_size_m"][0], sp["world_size_m"][1]), (random.uniform(-9000, 9000), random.uniform(2500, 16000), random.uniform(1200, 1500)),
               tint=(1.0, 0.72, 0.58), strength=1.0, face=co, base_v=sp["base_v"])
    sprite(os.path.join(A, "sky", "sun.png"), 0, 0, 512, 512, (7000, 7000), SUN_DIR * 60000, tint=(1.0, 0.75, 0.5), strength=6.0)
    compositor(True, (0.95, 0.55, 0.35), 0.55, 800, 20000)
    return sc, co


# ------------------------------------------------------------------ night city (shot 5)
def facade_mat(set_name, role):
    rg = json.load(open(os.path.join(KIT, "atlas", "city.json")))["regions"]["facade_%s%s" % (set_name, "_ground" if role == "ground" else "")]
    u0, v0, u1, v1 = rg["uv"]
    inset = 2.0 / 2048
    m = bpy.data.materials.new("fac_" + set_name + role)
    m.use_nodes = True
    nt = m.node_tree
    b = nt.nodes["Principled BSDF"]
    uvn = nt.nodes.new("ShaderNodeUVMap")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    nt.links.new(uvn.outputs[0], sep.inputs[0])

    def remap(ch, a, b_, flip):
        fr = nt.nodes.new("ShaderNodeMath")
        fr.operation = "FRACT"
        nt.links.new(sep.outputs[ch], fr.inputs[0])
        mu = nt.nodes.new("ShaderNodeMath")
        mu.operation = "MULTIPLY_ADD"
        nt.links.new(fr.outputs[0], mu.inputs[0])
        if not flip:
            mu.inputs[1].default_value = (b_ - a) - 2 * inset
            mu.inputs[2].default_value = a + inset
        else:
            mu.inputs[1].default_value = (b_ - a) - 2 * inset
            mu.inputs[2].default_value = 1 - b_ + inset
        return mu.outputs[0]
    cx = nt.nodes.new("ShaderNodeCombineXYZ")
    nt.links.new(remap("X", u0, u1, False), cx.inputs[0])
    nt.links.new(remap("Y", v0, v1, True), cx.inputs[1])
    for src, inp in (("city.png", "Base Color"), ("city_night.png", "Emission Color")):
        t = nt.nodes.new("ShaderNodeTexImage")
        t.image = img(os.path.join(KIT, "atlas", src))
        t.interpolation = "Closest"
        nt.links.new(cx.outputs[0], t.inputs[0])
        nt.links.new(t.outputs[0], b.inputs[inp])
    b.inputs["Emission Strength"].default_value = 1.3
    return m, rg["tile_m"]


def city_blocks():
    sets = ("highrise", "commercial", "residential", "commercial", "highrise")
    mats = {s: facade_mat(s, "upper") for s in set(sets)}
    roof = flat_mat("roof", (0.05, 0.05, 0.055), 0.9)
    quads = {s: ([], []) for s in mats}
    roofs = []
    random.seed(5)
    for bx in range(-14, 15):
        for by in range(0, 46):
            cx, cy = bx * 110.0, 300 + by * 110.0
            if abs(cx - 260) < 140:
                continue   # river corridor
            dc = math.hypot(cx * 0.8, cy - 2600) / 2600
            for k in range(random.choice((1, 2, 2, 3))):
                w = random.uniform(24, 46)
                d = random.uniform(24, 46)
                ox, oy = random.uniform(-30, 30), random.uniform(-30, 30)
                hmax = 30 + 190 * max(0.0, 1 - dc) ** 2
                h = random.uniform(10, max(14, hmax))
                s = "highrise" if h > 70 else ("commercial" if h > 25 else "residential")
                tw, th = mats[s][1]
                x0, x1, y0, y1 = cx + ox - w / 2, cx + ox + w / 2, cy + oy - d / 2, cy + oy + d / 2
                q, uv = quads[s]
                for (a, b) in (((x0, y0), (x1, y0)), ((x1, y0), (x1, y1)), ((x1, y1), (x0, y1)), ((x0, y1), (x0, y0))):
                    L = math.hypot(b[0] - a[0], b[1] - a[1])
                    q.append([(a[0], a[1], 0), (b[0], b[1], 0), (b[0], b[1], h), (a[0], a[1], h)])
                    uv.append([(0, 0), (L / tw, 0), (L / tw, h / th), (0, h / th)])
                roofs.append(rect(x0, y0, x1, y1, h))
    for s, (q, uv) in quads.items():
        quad_mesh("bld_" + s, q, mats[s][0], uv)
    quad_mesh("roofs", roofs, roof)
    # street lights along the grid
    lamp = flat_mat("street", (0.1, 0.07, 0.03), 0.8, (1.0, 0.5, 0.16), 1.6)
    strips = []
    for bx in range(-14, 16):
        x = bx * 110.0 - 55
        if abs(x - 260) < 120:
            continue
        strips.append(rect(x - 0.5, 250, x + 0.5, 5400, 0.4))
    for by in range(0, 47):
        y = 300 + by * 110.0 - 55
        strips.append(rect(-1600, y - 0.5, 120, y + 0.5, 0.4))
        strips.append(rect(400, y - 0.5, 1600, y + 0.5, 0.4))
    quad_mesh("streets", strips, lamp)


def shot_s5(n, res, samples):
    sc = reset(res, samples)
    sky_world("night", stars=True)
    NIGHT.update({"landmark": 3.0, "city": 2.0})
    ml = bpy.data.lights.new("moon", "SUN")
    ml.energy = 0.08
    ml.color = (0.6, 0.7, 1.0)
    mo = bpy.data.objects.new("moon", ml)
    sc.collection.objects.link(mo)
    mo.rotation_euler = (math.radians(40), 0, math.radians(150))
    ground(6000, flat_mat("night_ground", (0.012, 0.012, 0.014), 0.95), 0.0, (0, 3000))
    water = flat_mat("river", (0.003, 0.005, 0.009), 0.08)
    quad_mesh("river", [rect(200, -1000, 320, 9000, 0.2)], water)
    # distant ground glow: one kit night-lights block (assets/night), tinted sodium orange, on a 400 km plane
    gm = bpy.data.materials.new("glow")
    gm.use_nodes = True
    nt = gm.node_tree
    b = nt.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = (0, 0, 0, 1)
    t = nt.nodes.new("ShaderNodeTexImage")
    t.image = img(os.path.join(A, "night", "lights_N10_E070.png"), cs="Non-Color")
    mx = nt.nodes.new("ShaderNodeMixRGB")
    mx.blend_type = "MULTIPLY"
    mx.inputs[0].default_value = 1
    nt.links.new(t.outputs[0], mx.inputs[1])
    mx.inputs[2].default_value = (1.0, 0.55, 0.22, 1)
    nt.links.new(mx.outputs[0], b.inputs["Emission Color"])
    b.inputs["Emission Strength"].default_value = 6.0
    quad_mesh("glow", [rect(-200000, -150000, 200000, 250000, -2.0)], gm,
              [[(0, 0), (1, 0), (1, 1), (0, 1)]])
    city_blocks()
    place("stadium_large", (-700, 2400, 0), 20)
    place("monument_tower", (-120, 3300, 0), 0)
    place("worship_dome", (700, 1800, 0), 0)
    place("worship_spire", (-420, 1500, 0), 90)
    place("chimney", (1200, 4200, 0), 0)
    for k in range(-1, 2):
        place("bridge_truss_span", None, M=Matrix.Translation((260 + k * 60, 1300, 0)) @ Matrix.Rotation(math.radians(90), 4, "Z"))
    for k in range(-1, 2):
        place("bridge_cable_stay_span", None, M=Matrix.Translation((260 + k * 120, 3000, 0)) @ Matrix.Rotation(math.radians(90), 4, "Z"))
    for k in range(3):
        place("water_tower", (-900 + k * 900, 4600, 0), 0)
    co = camera(22)
    for f in range(1, n + 1):
        t = (f - 1) / FPS
        key_cam(co, f, (-60 + 30 * t, 0 + 120 * t, 400 - 5 * t), 4.0, -11.0, 3 * math.sin(t * 0.5))
    sprite(os.path.join(A, "sky", "moon.png"), 0, 0, 512, 512, (5200, 5200), Vector((-0.35, 1.0, 0.32)).normalized() * 90000, tint=(0.9, 0.92, 1.0), strength=2.0)
    compositor(True, (0.02, 0.02, 0.03), 0.5, 1500, 12000)
    return sc, co


# ------------------------------------------------------------------ main
def main():
    argv = sys.argv[sys.argv.index("--") + 1:]
    shot, out = argv[0], argv[1]
    res = int(argv[2]) if len(argv) > 2 else 1920
    n = SHOTS[shot]
    first = int(argv[3]) if len(argv) > 3 else 1
    last = min(n, int(argv[4])) if len(argv) > 4 else n
    samples = int(argv[5]) if len(argv) > 5 else 16
    os.makedirs(out, exist_ok=True)
    if shot in ("s1_airport", "s2_taxi", "s3_takeoff"):
        sc = reset(res, samples)
        sky_world("sunset")
        sun_lamp(3.6)
        airport(night_lights=2.0, buildings_night=0.25)
        co = camera(22 if shot != "s1_airport" else 32)
        {"s1_airport": shot_s1, "s2_taxi": shot_s2, "s3_takeoff": shot_s3}[shot](co, n)
        compositor(True, (0.95, 0.55, 0.36), 0.3, 900, 18000)
    elif shot == "s4_clouds":
        sc, co = shot_s4(n, res, samples)
    else:
        sc, co = shot_s5(n, res, samples)
    # Eevee Next 4.2 returned inf pixels when mip-mapped atlas lookups hit zero-area (swatch) UV triangles;
    # cubic filtering skips the mip path and TAA samples handle the anti-aliasing.
    for m in bpy.data.materials:
        if m.node_tree:
            for nd in m.node_tree.nodes:
                if nd.type == "TEX_IMAGE":
                    nd.interpolation = "Cubic"
    sc.frame_start, sc.frame_end = first, last
    sc.render.filepath = os.path.join(out, shot + "_")
    bpy.ops.render.render(animation=True)
    print("SHOT DONE", shot, first, last)


main()
