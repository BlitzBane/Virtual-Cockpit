"""Airside category: runway / threshold / approach lights, PAPI, windsock, ILS localizer
array and ground vehicles (tug, fuel truck, bus, stairs truck).
Directional items face glTF +Z (built facing Blender -Y).
  blender -b --factory-startup --python tools/assets/build_airside.py
CC0 1.0 - see assets/kit/LICENSE.
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mathutils import Matrix, Vector  # noqa: E402

from atlas import build_atlas  # noqa: E402
from common import MAT_EMISSIVE, MB, S, T, Tex, reset_scene, run_assets, update_manifest  # noqa: E402

CAT = "airside"


def F(name):
    return Tex(name)


def disc(mb, center, normal, r, seg, tex, mat=0):
    c, n = Vector(center), Vector(normal).normalized()
    u = n.orthogonal().normalized()
    v = n.cross(u)
    pts = [c + (u * math.cos(2 * math.pi * i / seg) + v * math.sin(2 * math.pi * i / seg)) * r for i in range(seg)]
    from common import _uv
    reg = mb.R[tex.name]
    uvs = [_uv(reg, .5 + .5 * math.cos(2 * math.pi * i / seg), .5 + .5 * math.sin(2 * math.pi * i / seg)) for i in range(seg)]
    mb.face(pts, uvs, mat, out=n)


def wheel(mb, x, y, r, w, lod, side=1):
    if lod:
        return
    mb.tube((x - w / 2, y, r), (x + w / 2, y, r), r, 12, S("rubber"), caps=True, cap_tex=F("wheel_hub"))


def axle_box(mb, y, r, half_w):
    mb.box(-half_w, y - r, 0, half_w, y + r, 2 * r, S("rubber"), skip=("nz",))


# ------------------------------------------------------------ light fixtures

def runway_edge_light(R, lod):
    mb = MB(R)
    if lod:
        mb.lathe([(0.08, 0), (0.06, 0.27)], 6, S("fixture_yellow"))
        mb.lathe([(0.07, 0.27), (0, 0.345)], 6, F("lens_white"), mat=MAT_EMISSIVE)
        return [("runway_edge_light", mb, (0, 0, 0))]
    mb.lathe([(0.11, 0), (0.11, 0.03), (0.03, 0.035)], 12, S("dark_grey"))
    mb.lathe([(0.03, 0.035), (0.03, 0.22)], 12, S("fixture_yellow"))
    mb.lathe([(0.03, 0.22), (0.075, 0.23), (0.075, 0.27)], 12, S("fixture_yellow"))
    mb.lathe([(0.075, 0.27), (0.07, 0.3), (0.05, 0.33), (0, 0.345)], 12, F("lens_white"), mat=MAT_EMISSIVE)
    return [("runway_edge_light", mb, (0, 0, 0))]


def threshold_light(R, lod):
    mb = MB(R)
    if lod:
        mb.lathe([(0.06, 0), (0.04, 0.2)], 4, S("fixture_yellow"))
        mb.box(-0.08, -0.09, 0.2, 0.08, 0.09, 0.34, S("fixture_yellow"), skip=("ny", "py"))
        mb.quad((-0.08, -0.09, 0.2), (0.08, -0.09, 0.2), (0.08, -0.09, 0.34), (-0.08, -0.09, 0.34), F("lens_green"), MAT_EMISSIVE, out=(0, -1, 0))
        mb.quad((-0.08, 0.09, 0.2), (0.08, 0.09, 0.2), (0.08, 0.09, 0.34), (-0.08, 0.09, 0.34), F("lens_red"), MAT_EMISSIVE, out=(0, 1, 0))
        return [("threshold_light", mb, (0, 0, 0))]
    mb.lathe([(0.11, 0), (0.11, 0.03), (0.03, 0.035)], 12, S("dark_grey"))
    mb.lathe([(0.03, 0.035), (0.03, 0.19)], 12, S("fixture_yellow"))
    mb.lathe([(0.03, 0.19), (0.05, 0.2)], 12, S("fixture_yellow"))
    p0, p1 = Vector((0, -0.1, 0.27)), Vector((0, 0.1, 0.27))
    q = (p1 - p0).normalized().to_track_quat("Z", "X")
    with mb.xf(Matrix.Translation(p0) @ q.to_matrix().to_4x4()):
        mb.lathe([(0.075, 0.0), (0.075, 0.2)], 12, S("fixture_yellow"), cap_bot=F("lens_green"), cap_top=F("lens_red"), cap_mat=MAT_EMISSIVE)
        mb.lathe([(0.083, -0.03), (0.083, 0.0)], 12, S("dark_grey"), a0=0, a1=math.pi, inside=False)
        mb.lathe([(0.083, -0.03), (0.083, 0.0)], 12, S("dark_grey"), a0=0, a1=math.pi, inside=True)
    mb.box(-0.05, -0.06, 0.18, 0.05, 0.06, 0.2, S("fixture_yellow"), skip=("nz",))
    return [("threshold_light", mb, (0, 0, 0))]


def approach_light(R, lod):
    mb = MB(R)
    xs = (-2.0, -1.0, 0.0, 1.0, 2.0)
    H = 3.0
    if lod:
        mb.beam((0, 0, 0), (0, 0, H), 0.12, S("light_grey"))
        mb.box(-2.15, -0.06, H - 0.06, 2.15, 0.12, H + 0.25, S("dark_grey"), skip=("nz",))
        for x in xs:
            mb.quad((x - 0.1, -0.075, H - 0.03), (x + 0.1, -0.075, H - 0.03), (x + 0.1, -0.075, H + 0.2), (x - 0.1, -0.075, H + 0.2),
                    F("lens_white"), MAT_EMISSIVE, out=(0, -1, 0))
        return [("approach_light", mb, (0, 0, 0))]
    mb.box(-0.3, -0.3, 0, 0.3, 0.3, 0.12, S("concrete"), skip=("nz",))
    mb.tube((0, 0, 0.12), (0, 0, H), 0.07, 8, S("light_grey"))
    mb.lathe([(0.1, 0.12), (0.1, 0.35), (0.07, 0.38)], 8, S("orange"))
    mb.box(-2.15, -0.04, H - 0.04, 2.15, 0.04, H + 0.04, S("steel"))
    mb.beam((-1.2, 0, H - 0.04), (0, 0, H - 0.9), 0.04, S("steel"))
    mb.beam((1.2, 0, H - 0.04), (0, 0, H - 0.9), 0.04, S("steel"))
    for x in xs:
        p0, p1 = Vector((x, 0.12, H + 0.12)), Vector((x, -0.1, H + 0.12))
        q = (p1 - p0).normalized().to_track_quat("Z", "X")
        with mb.xf(Matrix.Translation(p0) @ q.to_matrix().to_4x4()):
            mb.lathe([(0.08, 0.0), (0.1, 0.06), (0.1, 0.22)], 10, S("dark_grey"), cap_bot=S("dark_grey"))
        disc(mb, (x, -0.1, H + 0.12), (0, -1, 0), 0.09, 10, F("lens_white"), MAT_EMISSIVE)
        mb.box(x - 0.02, -0.02, H + 0.04, x + 0.02, 0.06, H + 0.06, S("steel"), skip=("nz",))
    return [("approach_light", mb, (0, 0, 0))]


def papi_unit(R, lod):
    mb = MB(R)
    if lod:
        mb.box(-0.55, -0.25, 0.45, 0.55, 0.35, 0.95, S("fixture_yellow"), skip=("nz",))
        mb.box(-0.5, -0.1, 0, 0.5, 0.2, 0.45, S("dark_grey"), skip=("nz", "pz"))
        for x in (-0.25, 0.25):
            mb.quad((x - 0.12, -0.26, 0.6), (x + 0.12, -0.26, 0.6), (x + 0.12, -0.26, 0.84), (x - 0.12, -0.26, 0.84),
                    F("lens_white"), MAT_EMISSIVE, out=(0, -1, 0))
        return [("papi_unit", mb, (0, 0, 0))]
    mb.box(-0.55, -0.25, 0.48, 0.55, 0.35, 0.95, {"side": S("fixture_yellow"), "pz": S("fixture_yellow"), "nz": S("dark_grey")})
    mb.box(-0.58, -0.45, 0.95, 0.58, 0.38, 1.0, S("fixture_yellow"))
    for x in (-0.57, 0.53):
        mb.quad((x, -0.45, 0.95), (x, -0.25, 0.95), (x, -0.25, 0.75), (x, -0.45, 0.95), S("fixture_yellow"), out=(-1 if x < 0 else 1, 0, 0))
    for x in (-0.25, 0.25):
        p0, p1 = Vector((x, -0.25, 0.72)), Vector((x, -0.36, 0.72))
        q = (p1 - p0).normalized().to_track_quat("Z", "X")
        with mb.xf(Matrix.Translation(p0) @ q.to_matrix().to_4x4()):
            mb.lathe([(0.13, 0.0), (0.13, 0.11)], 12, S("dark_grey"))
        disc(mb, (x, -0.36, 0.72), (0, -1, 0), 0.115, 12, F("lens_white"), MAT_EMISSIVE)
    for (x, y) in ((-0.42, 0.22), (0.42, 0.22), (0.0, -0.15)):
        mb.tube((x, y, 0.0), (x, y, 0.48), 0.035, 6, S("orange"))
        mb.box(x - 0.12, y - 0.12, 0, x + 0.12, y + 0.12, 0.08, S("concrete"), skip=("nz",))
    mb.box(0.3, 0.35, 0.55, 0.5, 0.45, 0.8, S("dark_grey"), skip=("ny",))
    return [("papi_unit", mb, (0, 0, 0))]


def windsock(R, lod):
    mast, sock = MB(R), MB(R)
    H = 6.0
    if lod:
        mast.beam((0, 0, 0), (0, 0, H), 0.12, S("white"))
    else:
        mast.box(-0.8, -0.8, 0, 0.8, 0.8, 0.15, S("concrete"), skip=("nz",))
        mast.lathe([(0.14, 0.15), (0.06, 0.6), (0.06, H - 0.15)], 8, S("white"))
        mast.lathe([(0.1, H - 0.15), (0.1, H), (0, H + 0.05)], 8, S("dark_grey"))
        mast.box(-0.25, -0.12, 1.0, -0.06, 0.12, 1.4, S("mid_grey"), skip=())
    with sock.xf(Matrix.Rotation(math.radians(98), 4, "Y")):
        prof = [(0.45, 0.35), (0.21, 4.05)] if lod else [(0.45, 0.35), (0.43, 1.09), (0.39, 1.83), (0.33, 2.57), (0.27, 3.31), (0.21, 4.05)]
        seg = 6 if lod else 10
        sock.lathe(prof, seg, F("windsock"))
        sock.lathe([(r * 0.96, z) for r, z in prof], seg, F("windsock"), inside=True)
        if not lod:
            sock.lathe([(0.47, 0.3), (0.47, 0.38)], seg, S("dark_grey"))
    if not lod:
        sock.beam((0, 0, 0), (0.35, 0, -0.04), 0.04, S("dark_grey"))
    return [("windsock_mast", mast, (0, 0, 0)), ("windsock_sock", sock, (0, 0, H))]


def ils_localizer_array(R, lod):
    parts = _ils(R, lod)
    return parts


def _ils(R, lod):
    mb = MB(R)
    with mb.xf(Matrix.Translation((0, 0.8, 0))):
        _ils_geom(mb, lod)
    return [("ils_localizer_array", mb, (0, 0, 0))]


def _ils_geom(mb, lod):
    n, pitch = 14, 1.9
    xs = [(i - (n - 1) / 2) * pitch for i in range(n)]
    span = xs[-1] - xs[0]
    if lod:
        mb.box(xs[0] - 0.1, -0.05, 0, xs[-1] + 0.1, 0.05, 2.4, S("light_grey"), skip=("nz", "pz"))
        for x in xs:
            mb.box(x - 0.5, -1.7, 2.4, x + 0.5, 0.1, 2.48, S("white"), skip=("nz",))
        return
    mb.beam((xs[0] - 0.4, 0, 2.0), (xs[-1] + 0.4, 0, 2.0), 0.1, S("light_grey"))
    mb.beam((xs[0] - 0.4, 0, 0.35), (xs[-1] + 0.4, 0, 0.35), 0.1, S("light_grey"))
    for x in xs:
        mb.box(x - 0.25, -0.25, 0, x + 0.25, 0.25, 0.15, S("concrete"), skip=("nz",))
        mb.beam((x, 0, 0.15), (x, 0, 2.4), 0.09, S("light_grey"))
        mb.box(x - 0.035, -1.8, 2.4, x + 0.035, 0.2, 2.47, S("white"), skip=("nz",))
        for k in range(6):
            y = -0.05 - k * 0.32
            L = 1.3 - k * 0.17
            mb.box(x - L / 2, y - 0.02, 2.415, x + L / 2, y + 0.02, 2.455, S("white"), skip=("nz",))
    mb.box(span / 2 + 0.8, -0.4, 0, span / 2 + 1.6, 0.4, 1.2, S("light_grey"), skip=("nz",))
    mb.box(-span / 2 - 1.6, -0.4, 0, -span / 2 - 0.8, 0.4, 1.2, S("light_grey"), skip=("nz",))


# ------------------------------------------------------------ vehicles

def tug(R, lod):
    mb = MB(R)
    Y = S("safety_yellow")
    if lod:
        mb.box(-1.3, -3.25, 0.3, 1.3, 3.2, 1.3, Y, skip=("nz",))
        mb.box(-0.9, -0.6, 1.3, 0.9, 1.15, 2.45, {"side": S("glass_dark"), "pz": Y}, skip=("nz",))
        axle_box(mb, -2.0, 0.5, 1.32)
        axle_box(mb, 2.0, 0.5, 1.32)
        return [("tug", mb, (0, 0, 0))]
    prof = [(-3.2, 0.35), (3.2, 0.35), (3.2, 0.95), (2.8, 1.3), (-2.9, 1.3), (-3.25, 0.95)]
    mb.xprism(prof, -1.3, 1.3, Y, Y)
    for y0, y1 in ((-3.45, -3.2), (3.2, 3.45)):
        mb.box(-1.3, y0, 0.4, 1.3, y1, 0.85, {"side": S("black"), "ny": T("hazard_stripes", 1, 1), "py": T("hazard_stripes", 1, 1)},
               skip=())
    mb.box(-0.2, -3.75, 0.5, 0.2, -3.45, 0.7, S("dark_grey"), skip=("py",))
    mb.box(-0.9, -0.6, 1.3, 0.9, 1.1, 1.75, Y, skip=("nz",))
    mb.box(-0.85, -0.55, 1.75, 0.85, 1.05, 2.35, F("cab_window"), skip=("nz", "pz"))
    mb.box(-0.95, -0.65, 2.35, 0.95, 1.15, 2.45, Y)
    mb.lathe([(0.08, 2.45), (0.08, 2.58), (0, 2.6)], 8, S("amber"), cx=0.6, cy=0.8)
    for y in (-2.0, 2.0):
        for x in (-1.1, 1.1):
            wheel(mb, x, y, 0.5, 0.42, lod)
    return [("tug", mb, (0, 0, 0))]


def fuel_truck(R, lod):
    mb = MB(R)
    W = S("white")
    cab = {"ny": F("truck_front"), "px": F("truck_side"), "nx": F("truck_side"), "py": W, "pz": W, "nz": S("dark_grey")}
    tank_xf = Matrix.Translation((0, -2.9, 2.15)) @ Matrix.Rotation(math.radians(-90), 4, "X")
    if lod:
        mb.box(-1.25, -5.0, 0.9, 1.25, -3.2, 3.1, {"ny": S("glass_dark"), "side": W, "pz": W}, skip=("nz",))
        mb.box(-0.6, -3.2, 0.7, 0.6, 5.0, 1.2, S("dark_grey"), skip=("nz",))
        with mb.xf(tank_xf):
            mb.lathe([(0, 0), (1.0, 0.3), (1.0, 7.0), (0, 7.3)], 6, S("light_grey"), sx=1.2, sy=0.95)
        for y in (-4.0, 3.2):
            axle_box(mb, y, 0.5, 1.25)
        return [("fuel_truck", mb, (0, 0, 0))]
    mb.box(-1.25, -5.0, 0.9, 1.25, -3.2, 3.1, cab)
    mb.box(-1.25, -5.15, 0.45, 1.25, -4.95, 0.9, S("dark_grey"), skip=("nz",))
    mb.box(-1.26, -5.0, 3.1, 1.26, -3.3, 3.3, W, skip=("nz",))
    mb.box(-0.5, -3.2, 0.7, 0.5, 4.8, 1.05, S("dark_grey"), skip=("nz",))
    with mb.xf(tank_xf):
        mb.lathe([(0, 0), (0.75, 0.06), (0.97, 0.25), (1.0, 0.6), (1.0, 6.7), (0.97, 7.05), (0.75, 7.24), (0, 7.3)], 14,
                 F("tank_truck_shell"), sx=1.2, sy=0.95)
    for x in (-0.5, 0.5):
        mb.beam((x, -2.0, 3.25), (x, 4.0, 3.25), 0.04, S("safety_yellow"))
        for y in (-2.0, 1.0, 4.0):
            mb.beam((x, y, 3.0), (x, y, 3.25), 0.04, S("safety_yellow"))
    mb.box(-1.2, 4.45, 0.9, 1.2, 5.05, 2.4, {"side": S("light_grey"), "py": S("mid_grey")}, skip=("nz",))
    mb.tube((-0.9, 4.75, 1.9), (0.9, 4.75, 1.9), 0.35, 10, S("dark_grey"), caps=True, cap_tex=S("red"))
    for x in (-0.25, 0.25):
        mb.beam((x, 5.08, 1.0), (x, 4.45, 3.0), 0.04, S("steel"))
    for y in (-4.0, 2.6, 3.8):
        for x in (-1.0, 1.0):
            wheel(mb, x, y, 0.5, 0.42 if y < 0 else 0.55, lod)
    for y in (2.6, 3.8):
        mb.box(-1.3, y - 0.65, 1.1, 1.3, y + 0.65, 1.15, S("dark_grey"))
    return [("fuel_truck", mb, (0, 0, 0))]


def bus(R, lod):
    mb = MB(R)
    if lod:
        mb.box(-1.5, -6.55, 0.3, 1.5, 6.55, 3.1, {"side": S("white"), "ny": S("glass_dark")}, skip=("nz",))
        for y in (-4.15, 4.15):
            axle_box(mb, y, 0.48, 1.52)
        return [("bus", mb, (0, 0, 0))]
    prof = [(-6.55, 0.35), (6.55, 0.35), (6.55, 2.85), (6.3, 3.1), (-6.3, 3.1), (-6.55, 2.85)]
    edges = [S("dark_grey"), F("bus_rear"), S("light_grey"), S("white"), S("light_grey"), F("bus_front")]
    mb.xprism(prof, -1.5, 1.5, None, F("bus_side"), edge_texs=edges)
    mb.box(-1.0, -2.2, 3.1, 1.0, 2.2, 3.38, {"side": S("light_grey"), "pz": S("white")}, skip=("nz",))
    for y in (-4.15, 4.15):
        for x in (-1.35, 1.35):
            wheel(mb, x, y, 0.48, 0.35, lod)
    for s in (-1, 1):
        mb.beam((s * 1.5, -6.4, 2.4), (s * 1.75, -6.6, 2.3), 0.04, S("black"))
        mb.box(s * 1.75 - 0.05, -6.65, 1.9, s * 1.75 + 0.05, -6.55, 2.3, S("black"))
    return [("bus", mb, (0, 0, 0))]


def stairs_truck(R, lod):
    mb = MB(R)
    W, G = S("white"), S("light_grey")
    y_bot, z_bot, y_top, z_top = 2.2, 1.3, -2.6, 3.8
    if lod:
        mb.box(-1.2, -4.0, 0.9, 1.2, -2.5, 2.7, {"ny": S("glass_dark"), "side": W, "pz": W}, skip=("nz",))
        mb.box(-1.2, -2.5, 0.7, 1.2, 3.8, 1.3, G, skip=("nz",))
        zt, zb = 0.35, -0.2
        mb.quad((-0.7, y_bot, z_bot + zt), (0.7, y_bot, z_bot + zt), (0.7, y_top, z_top + zt), (-0.7, y_top, z_top + zt), S("steel"), out=(0, 0, 1))
        mb.quad((-0.7, y_bot, z_bot + zb), (0.7, y_bot, z_bot + zb), (0.7, y_top, z_top + zb), (-0.7, y_top, z_top + zb), G, out=(0, 0, -1))
        for x, o in ((-0.7, -1), (0.7, 1)):
            mb.quad((x, y_bot, z_bot + zb), (x, y_top, z_top + zb), (x, y_top, z_top + zt), (x, y_bot, z_bot + zt), G, out=(o, 0, 0))
        for y, z, o in ((y_bot, z_bot, 1), (y_top, z_top, -1)):
            mb.quad((-0.7, y, z + zb), (0.7, y, z + zb), (0.7, y, z + zt), (-0.7, y, z + zt), G, out=(0, o, 0))
        mb.box(-0.8, -4.4, z_top - 0.2, 0.8, y_top, z_top, S("steel"))
        for y in (-3.2, 2.8):
            axle_box(mb, y, 0.48, 1.2)
        return [("stairs_truck", mb, (0, 0, 0))]
    cab = {"ny": F("truck_front"), "px": F("truck_side"), "nx": F("truck_side"), "py": W, "pz": W, "nz": S("dark_grey")}
    mb.box(-1.2, -4.0, 0.9, 1.2, -2.5, 2.7, cab)
    mb.box(-1.2, -4.15, 0.45, 1.2, -3.95, 0.9, S("dark_grey"), skip=("nz",))
    mb.box(-0.55, -2.5, 0.7, 0.55, 3.8, 1.0, S("dark_grey"), skip=("nz",))
    mb.box(-1.2, -2.4, 1.0, 1.2, 3.8, 1.3, {"side": G, "pz": T("tread_plate", 1, 1)}, skip=("nz",))
    n = 12
    run, rise = (y_bot - y_top) / n, (z_top - z_bot) / n
    hw = 0.6
    for i in range(n):
        ya, yb = y_bot - i * run, y_bot - (i + 1) * run
        za, zb = z_bot + i * rise, z_bot + (i + 1) * rise
        mb.quad((-hw, ya, za), (hw, ya, za), (hw, ya, zb), (-hw, ya, zb), S("dark_grey"), out=(0, 1, 0))
        mb.quad((-hw, ya, zb), (hw, ya, zb), (hw, yb, zb), (-hw, yb, zb), T("tread_plate", 1, 1), out=(0, 0, 1))
    for s in (-1, 1):
        x0, x1 = s * hw, s * (hw + 0.08)
        poly = [(y_bot + 0.1, z_bot - 0.35), (y_top - 0.1, z_top - 0.35), (y_top - 0.1, z_top + 0.15), (y_bot + 0.1, z_bot + 0.15)]
        for x, o in ((x1, s), (x0, -s)):
            mb.planar(poly, (x, 0, 0), (0, 1, 0), (0, 0, 1), G, out=(o, 0, 0))
        mb.quad((x0, poly[1][0], poly[1][1]), (x1, poly[1][0], poly[1][1]), (x1, poly[0][0], poly[0][1]), (x0, poly[0][0], poly[0][1]), G,
                out=(0, 0, -1))
        mb.quad((x0, poly[3][0], poly[3][1]), (x1, poly[3][0], poly[3][1]), (x1, poly[2][0], poly[2][1]), (x0, poly[2][0], poly[2][1]), G,
                out=(0, 0, 1))
        for (pa, pb, o) in ((poly[0], poly[3], 1), (poly[1], poly[2], -1)):
            mb.quad((x0, pa[0], pa[1]), (x1, pa[0], pa[1]), (x1, pb[0], pb[1]), (x0, pb[0], pb[1]), G, out=(0, o, 0))
        xr = s * (hw + 0.04)
        mb.beam((xr, y_bot, z_bot + 1.0), (xr, y_top, z_top + 1.0), 0.05, S("steel"))
        for k in range(4):
            t = k / 3
            yy, zz = y_bot + (y_top - y_bot) * t, z_bot + (z_top - z_bot) * t
            mb.beam((xr, yy, zz + 0.1), (xr, yy, zz + 1.0), 0.04, S("steel"))
        mb.beam((s * 0.75, y_top, z_top + 1.0), (s * 0.75, -4.4, z_top + 1.0), 0.05, S("steel"))
        mb.beam((s * 0.75, -4.4, z_top), (s * 0.75, -4.4, z_top + 1.0), 0.04, S("steel"))
        mb.beam((s * 0.55, -2.6, 1.3), (s * 0.55, -3.0, z_top - 0.2), 0.08, S("mid_grey"))
    mb.box(-0.8, -4.4, z_top - 0.2, 0.8, y_top, z_top, {"side": G, "pz": T("tread_plate", 1, 1)})
    mb.box(-0.85, -4.5, z_top - 0.25, 0.85, -4.4, z_top, S("rubber"))
    for y in (-3.2, 2.8):
        for x in (-1.0, 1.0):
            wheel(mb, x, y, 0.48, 0.4, lod)
    return [("stairs_truck", mb, (0, 0, 0))]


LAMP = "Lamp lenses sample emissive atlas regions (see emissive_regions); they are lit in airside_night.png."
SPECS = [
    {"name": "runway_edge_light", "build": runway_edge_light, "emissive": True, "tags": ["light", "runway", "elevated", "omni"],
     "notes": "Elevated runway edge light, 0.35 m. White lens; renderer may tint yellow in the caution zone. " + LAMP},
    {"name": "threshold_light", "build": threshold_light, "forward": "+Z", "emissive": True, "tags": ["light", "runway", "threshold", "bidirectional"],
     "notes": "Elevated bidirectional threshold/runway-end light: green lens faces +Z (approach), red lens faces -Z (runway end). " + LAMP},
    {"name": "approach_light", "build": approach_light, "forward": "+Z", "emissive": True, "tags": ["light", "approach", "crossbar", "frangible"],
     "notes": "5-lamp approach crossbar (4.3 m wide) on a 3.0 m frangible mast; lamps aim +Z towards approaching aircraft. "
              "Scale the mast in Y for terrain. " + LAMP},
    {"name": "papi_unit", "build": papi_unit, "forward": "+Z", "emissive": True, "tags": ["light", "papi", "lha", "approach_slope"],
     "notes": "Single PAPI light housing unit (two lamps) on frangible legs; place 4 units abeam the touchdown zone. Lens texture is white - "
              "the renderer chooses red/white per unit from the viewing angle vs the unit's setting angle. " + LAMP},
    {"name": "windsock", "build": windsock, "anchor": "mast_base", "tags": ["windsock", "wind"],
     "notes": "6 m mast with the sock streaming along +X. Single static mesh: to show wind direction, yaw the whole asset about the "
              "vertical mast axis through attach_points_m.mast_base (= design_origin_m) so +X points downwind.",
     "extra": {"attach_points_m": {"mast_base": [0, 0, 0], "sock_pivot": [0, 6.0, 0]}}},
    {"name": "ils_localizer_array", "build": ils_localizer_array, "tags": ["ils", "localizer", "navaid", "antenna"],
     "notes": "14-element log-periodic localizer array (24.7 m span) across X; booms point +Z towards the approach. The mast line is at "
              "z=-0.8 m (glTF). Place beyond the stop end of the runway, centred on the extended centreline."},
    {"name": "tug", "build": tug, "forward": "+Z", "tags": ["vehicle", "gse", "pushback"],
     "notes": "Conventional pushback tug 6.9 x 2.6 m, tow coupling at the front. Roof beacon is base colour only (no emissive)."},
    {"name": "fuel_truck", "build": fuel_truck, "forward": "+Z", "tags": ["vehicle", "gse", "fuel"],
     "notes": "Cab-over refueller, ~10.2 m, elliptical aluminium tank, rear hose reel cabinet."},
    {"name": "bus", "build": bus, "forward": "+Z", "tags": ["vehicle", "gse", "apron_bus"],
     "notes": "Low-floor apron bus 13.1 x 3.0 m, doors both sides, no livery."},
    {"name": "stairs_truck", "build": stairs_truck, "forward": "+Z", "tags": ["vehicle", "gse", "passenger_stairs"],
     "notes": "Self-propelled passenger stairs; top platform at 3.8 m over the cab, overhanging the front (+Z)."},
]


def main():
    reset_scene()
    build_atlas(CAT)
    entries = run_assets(CAT, SPECS)
    update_manifest(CAT, entries)


if __name__ == "__main__":
    main()
