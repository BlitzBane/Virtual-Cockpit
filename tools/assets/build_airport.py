"""Airport category: terminal modules, jet bridge kit, hangars, towers, fuel tank,
cargo shed, ATC radar dome.  Run via build_all.py or:
  blender -b --factory-startup --python tools/assets/build_airport.py
CC0 1.0 - see assets/kit/LICENSE.
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mathutils import Matrix  # noqa: E402

from atlas import build_atlas  # noqa: E402
from common import MAT_EMISSIVE, MB, S, T, reset_scene, run_assets, update_manifest  # noqa: E402

CAT = "airport"

# ------------------------------------------------------------ terminal modules
# Shared cross-section: wall line at +-15 m, lower level 0-5.5 m, upper glazing leaning
# out to 1.6 m at 13 m, 3 m roof overhang, flat roof at 14 m. Modules join on open ends.
PROF0 = [(0, 0), (0, 5.5), (1.6, 13.0), (3.0, 13.0), (3.0, 14.0)]
PROF1 = [(0, 0), (0, 5.5), (1.6, 13.0), (3.0, 14.0)]
ROOF_Z = 14.0


def wall_texs(side, lod):
    if lod:
        return [S("panel_grey") if side == "air" else S("glass_dark"), S("glass_dark"), S("white")]
    lower = {"air": T("terminal_lower", 8), "land": T("terminal_landside", 8), "glass": T("glass_curtain", 6, 4.5)}[side]
    return [lower, T("glass_curtain", 6, 4.5), S("white"), S("white")]


def prof(lod):
    return PROF1 if lod else PROF0


def roof_tex(lod):
    return S("roof_grey") if lod else T("roof_membrane", 12, 12)


def section(pr, north=True, vault=None):
    """Closed cross-section polygon (y, z) of a terminal module, for joint end caps."""
    south = [(-15 - d, z) for d, z in pr]
    northp = [(15 + d, z) for d, z in pr] if north else [(15, 0), (15, ROOF_Z)]
    top = [(y, z) for y, z in reversed(vault)] if vault else []
    return [south[0]] + northp + top + south[::-1][:-1]


def end_cap(mb, poly, at, axis):
    """Swatch end wall at a module joint (hidden inside a joined chain)."""
    o = 1 if at > 0 else -1
    at = 0.0 if abs(at) < 1e-6 else at
    if axis == "x":
        mb.planar(poly, (at, 0, 0), (0, 1, 0), (0, 0, 1), S("white"), out=(o, 0, 0))
    else:
        mb.planar(poly, (0, at, 0), (1, 0, 0), (0, 0, 1), S("white"), out=(0, o, 0))


def hvac(mb, x, y):
    mb.box(x - 2, y - 1.4, ROOF_Z, x + 2, y + 1.4, ROOF_Z + 1.8, {"side": S("panel_grey"), "pz": S("steel")}, skip=("nz",))


def clerestory(mb, x0, x1, ends=()):
    skip = ["nz"] + [e for e in ("px", "nx") if e not in ends]
    mb.box(x0, -3, ROOF_Z, x1, 3, ROOF_Z + 1.6, {"ny": T("glass_curtain", 6, 4.5), "py": T("glass_curtain", 6, 4.5),
                                                  "pz": S("roof_grey"), "px": S("white"), "nx": S("white")}, skip=skip)


def landside_canopy(mb, x0, x1, lod, cols):
    mb.box(x0, 15, 5.6, x1, 22, 6.1, {"side": S("white"), "pz": S("roof_grey"), "nz": S("white")})
    if not lod:
        for x in cols:
            mb.tube((x, 21.4, 0), (x, 21.4, 5.6), 0.3, 8, S("white"))


def terminal_straight(R, lod):
    mb = MB(R)
    L = 12
    mb.sweep([(-L, -15), (L, -15)], prof(lod), wall_texs("air", lod))
    mb.sweep([(L, 15), (-L, 15)], prof(lod), wall_texs("land", lod))
    mb.quad((-L, -18, ROOF_Z), (L, -18, ROOF_Z), (L, 18, ROOF_Z), (-L, 18, ROOF_Z), roof_tex(lod), out=(0, 0, 1))
    landside_canopy(mb, -L, L, lod, (-9, -3, 3, 9))
    for x in (-L, L):
        end_cap(mb, section(prof(lod)), x, "x")
    if not lod:
        clerestory(mb, -L, L, ends=("px", "nx"))
        hvac(mb, -6, 9)
        hvac(mb, 6, -9)
    return [("terminal_straight", mb, (0, 0, 0))]


def terminal_glass_facade(R, lod):
    mb = MB(R)
    L = 12
    side = "glass" if not lod else "land"
    mb.sweep([(-L, -15), (L, -15)], prof(lod), wall_texs(side, lod))
    mb.sweep([(L, 15), (-L, 15)], prof(lod), wall_texs(side, lod))
    mb.quad((-L, -18, ROOF_Z), (L, -18, ROOF_Z), (L, 18, ROOF_Z), (-L, 18, ROOF_Z), roof_tex(lod), out=(0, 0, 1))
    # vaulted glazed skylight over the atrium
    n = 2 if lod else 8
    arc = [(-9 + 18 * i / n, ROOF_Z + 4.5 * math.sin(math.pi * i / n)) for i in range(n + 1)]
    g = S("glass_dark") if lod else T("glass_curtain", 6, 4.5)
    for i in range(n):
        (y0, z0), (y1, z1) = arc[i], arc[i + 1]
        mb.quad((-L, y0, z0), (L, y0, z0), (L, y1, z1), (-L, y1, z1), g, out=(0, 0, 1))
    for x in (-L, L):
        end_cap(mb, section(prof(lod), vault=arc), x, "x")
    if not lod:
        # vertical sun fins on the airside glazing
        for x in (-9, -3, 3, 9):
            mb.box(x - 0.15, -18.2, 0, x + 0.15, -15, 13.0, S("white"), skip=("nz", "py"))
    landside_canopy(mb, -L, L, lod, (-9, -3, 3, 9))
    return [("terminal_glass_facade", mb, (0, 0, 0))]


def terminal_corner(R, lod):
    mb = MB(R)
    mb.sweep([(-15, 15), (-15, -15), (15, -15)], prof(lod), wall_texs("air", lod))
    mb.quad((-18, -18, ROOF_Z), (15, -18, ROOF_Z), (15, 15, ROOF_Z), (-18, 15, ROOF_Z), roof_tex(lod), out=(0, 0, 1))
    end_cap(mb, section(prof(lod), north=False), 15, "x")
    end_cap(mb, section(prof(lod), north=False), 15, "y")
    if not lod:
        g = T("glass_curtain", 6, 4.5)
        mb.box(-3, -3, ROOF_Z, 15, 3, ROOF_Z + 1.6, {"ny": g, "py": g, "nx": g, "px": S("white"), "pz": S("roof_grey")}, skip=("nz",))
        mb.box(-3, 3, ROOF_Z, 3, 15, ROOF_Z + 1.6, {"nx": g, "px": g, "py": S("white"), "pz": S("roof_grey")}, skip=("nz", "ny"))
        hvac(mb, -9, 8)
    return [("terminal_corner", mb, (0, 0, 0))]


def terminal_pier_end(R, lod):
    mb = MB(R)
    n = 5 if lod else 12
    pts = [(15 * math.cos(-math.pi / 2 + math.pi * i / n), 15 * math.sin(-math.pi / 2 + math.pi * i / n)) for i in range(n + 1)]
    with mb.xf(Matrix.Translation((-7.5, 0, 0))):
        mb.sweep(pts, prof(lod), wall_texs("air", lod))
        rr = [18.0 if i in (0, n) else 15 + 3 / math.cos(math.pi / (2 * n)) for i in range(n + 1)]
        roof = [(rr[i] * math.cos(-math.pi / 2 + math.pi * i / n), rr[i] * math.sin(-math.pi / 2 + math.pi * i / n)) for i in range(n + 1)]
        mb.planar(roof, (0, 0, ROOF_Z), (1, 0, 0), (0, 1, 0), roof_tex(lod), out=(0, 0, 1))
        end_cap(mb, section(prof(lod)), -1e-9, "x")
        if not lod:
            mb.box(0, -3, ROOF_Z, 9, 3, ROOF_Z + 1.6, {"ny": T("glass_curtain", 6, 4.5), "py": T("glass_curtain", 6, 4.5),
                                                       "px": T("glass_curtain", 6, 4.5), "nx": S("white"), "pz": S("roof_grey")}, skip=("nz",))
    return [("terminal_pier_end", mb, (0, 0, 0))]


# ------------------------------------------------------------ jet bridge kit
FLOOR_Z = 4.0


def rect_ring(mb, y, outer, inner, out_y, tex):
    ox0, oz0, ox1, oz1 = outer
    ix0, iz0, ix1, iz1 = inner
    o = (0, out_y, 0)
    mb.quad((ox0, y, oz0), (ox1, y, oz0), (ix1, y, iz0), (ix0, y, iz0), tex, out=o)
    mb.quad((ox1, y, oz0), (ox1, y, oz1), (ix1, y, iz1), (ix1, y, iz0), tex, out=o)
    mb.quad((ox1, y, oz1), (ox0, y, oz1), (ix0, y, iz1), (ix1, y, iz1), tex, out=o)
    mb.quad((ox0, y, oz1), (ox0, y, oz0), (ix0, y, iz0), (ix0, y, iz1), tex, out=o)


def tunnel(mb, L, hw, h, lod):
    side = S("panel_grey") if lod else T("jetbridge_side", 6)
    mb.quad((hw, 0, 0), (hw, L, 0), (hw, L, h), (hw, 0, h), side, out=(1, 0, 0))
    mb.quad((-hw, L, 0), (-hw, 0, 0), (-hw, 0, h), (-hw, L, h), side, out=(-1, 0, 0))
    mb.quad((-hw, 0, h), (hw, 0, h), (hw, L, h), (-hw, L, h), S("steel"), out=(0, 0, 1))
    mb.quad((-hw, 0, 0), (hw, 0, 0), (hw, L, 0), (-hw, L, 0), S("dark_metal"), out=(0, 0, -1))
    if lod:
        for y, o in ((0, -1), (L, 1)):
            mb.quad((-hw, y, 0), (hw, y, 0), (hw, y, h), (-hw, y, h), S("dark_metal"), out=(0, o, 0))
        return
    t = 0.08
    ix0, ix1, iz0, iz1 = -hw + t, hw - t, t, h - t
    # interior (visible through the open ends while telescoping)
    mb.quad((ix0, 0, iz0), (ix1, 0, iz0), (ix1, L, iz0), (ix0, L, iz0), S("concrete_dark"), out=(0, 0, 1))
    mb.quad((ix0, 0, iz1), (ix1, 0, iz1), (ix1, L, iz1), (ix0, L, iz1), S("white"), out=(0, 0, -1))
    mb.quad((ix1, 0, iz0), (ix1, L, iz0), (ix1, L, iz1), (ix1, 0, iz1), S("panel_grey"), out=(-1, 0, 0))
    mb.quad((ix0, 0, iz0), (ix0, L, iz0), (ix0, L, iz1), (ix0, 0, iz1), S("panel_grey"), out=(1, 0, 0))
    for y, o in ((0, -1), (L, 1)):
        rect_ring(mb, y, (-hw, 0, hw, h), (ix0, iz0, ix1, iz1), o, S("dark_metal"))
    # stiffening collars at both ends
    c = 0.1
    for y0 in (0.0, L - 0.35):
        y1 = y0 + 0.35
        mb.box(-hw - c, y0, -c, hw + c, y1, h + c, S("dark_metal"), skip=("ny", "py"))
        rect_ring(mb, y0, (-hw - c, -c, hw + c, h + c), (-hw, 0, hw, h), -1, S("dark_metal"))
        rect_ring(mb, y1, (-hw - c, -c, hw + c, h + c), (-hw, 0, hw, h), 1, S("dark_metal"))


def jetbridge_tunnel_a(R, lod):
    mb = MB(R)
    tunnel(mb, 14.0, 1.5, 3.0, lod)
    return [("jetbridge_tunnel_a", mb, (0, 0, 0))]


def jetbridge_tunnel_b(R, lod):
    mb = MB(R)
    tunnel(mb, 14.0, 1.3, 2.7, lod)
    return [("jetbridge_tunnel_b", mb, (0, 0, 0))]


def jetbridge_rotunda(R, lod):
    mb = MB(R)
    seg = 6 if lod else 16
    with mb.xf(Matrix.Translation((0, 0.5, 0))):
        mb.tube((0, 0, 0), (0, 0, FLOOR_Z), 0.55, 4 if lod else 12, S("panel_grey"))
        mb.lathe([(2.4, FLOOR_Z), (2.4, FLOOR_Z + 3.2)], seg, S("panel_grey") if lod else T("cladding_grey", 4, 4),
                 seg_per_tile=None if lod else 4, cap_bot=None if lod else S("dark_metal"))
        mb.lathe([(2.4, FLOOR_Z + 3.2), (0, FLOOR_Z + 3.7)] if lod else [(2.4, FLOOR_Z + 3.2), (2.5, FLOOR_Z + 3.35), (0, FLOOR_Z + 3.7)],
                 seg, S("steel"))
        mb.box(-1.6, -3.9, FLOOR_Z, 1.6, -1.8, FLOOR_Z + 3.1,
               {"side": S("panel_grey") if lod else T("jetbridge_side", 6), "pz": S("steel"), "nz": S("dark_metal")},
               skip=("nz",) if lod else ())
        if not lod:
            mb.box(-1.2, -1.2, 0, 1.2, 1.2, 0.3, S("concrete_dark"), skip=("nz",))
            for a in range(4):
                ang = a * math.pi / 2 + math.pi / 4
                mb.beam((0.5 * math.cos(ang), 0.5 * math.sin(ang), 2.6), (1.7 * math.cos(ang), 1.7 * math.sin(ang), FLOOR_Z), 0.18, S("panel_grey"))
    return [("jetbridge_rotunda", mb, (0, 0, 0))]


def jetbridge_cab(R, lod):
    mb = MB(R)
    fz = 4.2
    with mb.xf(Matrix.Translation((0, -2.0, 0))):
        side = S("panel_grey") if lod else T("jetbridge_side", 6)
        mb.box(-1.8, 0, fz, 1.8, 3.2, fz + 3.2, {"side": side, "ny": S("dark_metal"), "pz": S("steel"), "nz": S("dark_metal")})
        mb.box(-1.95, 3.2, fz - 0.1, 1.95, 4.0, fz + 3.3, S("bellows"))
        if lod:
            mb.box(-1.4, 0.2, 0, 1.4, 0.9, fz, S("dark_metal"), skip=("nz", "pz"))
        else:
            mb.box(-1.6, 3.2, fz - 0.15, 1.6, 3.95, fz, S("safety_yellow"), skip=("ny", "pz"))
            for x in (-0.9, 0.9):
                mb.tube((x, 0.6, 0.75), (x, 0.6, fz), 0.18, 8, S("panel_grey"))
            mb.box(-1.4, 0.2, 0.35, 1.4, 1.0, 0.85, S("dark_metal"), skip=("nz",))
            for x in (-1.15, 1.15):
                mb.tube((x - 0.18 * (1 if x > 0 else -1), 0.6, 0.45), (x + 0.18 * (1 if x > 0 else -1), 0.6, 0.45), 0.45, 12, S("rubber"),
                        caps=True)
            mb.box(-1.6, 3.0, fz + 3.2, 1.6, 3.4, fz + 3.5, S("steel"), skip=("nz",))
    return [("jetbridge_cab", mb, (0, 0, 0))]


# ------------------------------------------------------------ hangars, shed

def gable_building(mb, W, D, eave, ridge, wall_tex, roof_tex, lod, ridge_axis="y", overhang=(0.4, 0.3), roof_t=0.2):
    """Box walls + symmetric gable roof. ridge_axis 'y': gables face +-y."""
    hw, hd = W / 2, D / 2
    if ridge_axis == "y":
        gab = [(-hw, 0), (hw, 0), (hw, eave), (0, ridge), (-hw, eave)]
        mb.planar(gab, (0, -hd, 0), (1, 0, 0), (0, 0, 1), wall_tex, out=(0, -1, 0))
        mb.planar(gab, (0, hd, 0), (1, 0, 0), (0, 0, 1), wall_tex, out=(0, 1, 0))
        mb.quad((hw, -hd, 0), (hw, hd, 0), (hw, hd, eave), (hw, -hd, eave), wall_tex, out=(1, 0, 0))
        mb.quad((-hw, hd, 0), (-hw, -hd, 0), (-hw, -hd, eave), (-hw, hd, eave), wall_tex, out=(-1, 0, 0))
        eo, go = overhang
        slope = (ridge - eave) / hw
        ze = eave - eo * slope
        for s in (1, -1):
            e = (s * (hw + eo), ze)
            mb.quad((e[0], -hd - go, e[1]), (e[0], hd + go, e[1]), (0, hd + go, ridge), (0, -hd - go, ridge), roof_tex, out=(0, 0, 1))
            if not lod:
                mb.quad((e[0], -hd - go, e[1] - roof_t), (e[0], hd + go, e[1] - roof_t), (0, hd + go, ridge - roof_t), (0, -hd - go, ridge - roof_t),
                        S("panel_grey"), out=(0, 0, -1))
                mb.quad((e[0], -hd - go, e[1] - roof_t), (e[0], hd + go, e[1] - roof_t), (e[0], hd + go, e[1]), (e[0], -hd - go, e[1]),
                        S("white"), out=(s, 0, 0))
                for y, o in ((-hd - go, -1), (hd + go, 1)):
                    mb.quad((e[0], y, e[1] - roof_t), (0, y, ridge - roof_t), (0, y, ridge), (e[0], y, e[1]), S("white"), out=(0, o, 0))
    else:
        gab = [(-hd, 0), (hd, 0), (hd, eave), (0, ridge), (-hd, eave)]
        mb.planar(gab, (hw, 0, 0), (0, 1, 0), (0, 0, 1), wall_tex, out=(1, 0, 0))
        mb.planar(gab, (-hw, 0, 0), (0, 1, 0), (0, 0, 1), wall_tex, out=(-1, 0, 0))
        mb.quad((-hw, -hd, 0), (hw, -hd, 0), (hw, -hd, eave), (-hw, -hd, eave), wall_tex, out=(0, -1, 0))
        mb.quad((hw, hd, 0), (-hw, hd, 0), (-hw, hd, eave), (hw, hd, eave), wall_tex, out=(0, 1, 0))
        eo, go = overhang
        slope = (ridge - eave) / hd
        ze = eave - eo * slope
        for s in (1, -1):
            y = s * (hd + eo)
            mb.quad((-hw - go, y, ze), (hw + go, y, ze), (hw + go, 0, ridge), (-hw - go, 0, ridge), roof_tex, out=(0, 0, 1))
            if not lod:
                mb.quad((-hw - go, y, ze - roof_t), (hw + go, y, ze - roof_t), (hw + go, 0, ridge - roof_t), (-hw - go, 0, ridge - roof_t),
                        S("panel_grey"), out=(0, 0, -1))
                mb.quad((-hw - go, y, ze - roof_t), (hw + go, y, ze - roof_t), (hw + go, y, ze), (-hw - go, y, ze), S("white"), out=(0, s, 0))
                for x, o in ((-hw - go, -1), (hw + go, 1)):
                    mb.quad((x, y, ze - roof_t), (x, 0, ridge - roof_t), (x, 0, ridge), (x, y, ze), S("white"), out=(o, 0, 0))


def hangar_small(R, lod):
    mb = MB(R)
    ridge = 8 + 12 * math.tan(math.radians(10))
    wall = S("blue_grey") if lod else T("cladding_blue", 4, 4)
    roof = S("panel_grey") if lod else T("cladding_grey", 6, 6)
    gable_building(mb, 24, 20, 8, ridge, wall, roof, lod)
    door = S("panel_grey") if lod else T("hangar_door", 6)
    mb.quad((-10, -10.05, 0), (10, -10.05, 0), (10, -10.05, 6.6), (-10, -10.05, 6.6), door, out=(0, -1, 0))
    if not lod:
        mb.box(-10.6, -10.6, 6.6, 10.6, -10.0, 7.2, S("panel_grey"), skip=("py",))
        mb.quad((12.03, -6, 0), (12.03, -5, 0), (12.03, -5, 2.2), (12.03, -6, 2.2), Tdoor(), out=(1, 0, 0))
        mb.box(-12.6, -10.4, 0, 12.6, -10.05, 0.15, S("concrete_dark"), skip=("nz",))
    return [("hangar_small", mb, (0, 0, 0))]


def Tdoor():
    from common import Tex
    return Tex("door_personnel")


def hangar_large(R, lod):
    mb = MB(R)
    hw, hd, eave, rise = 40.0, 32.0, 22.0, 6.0
    n = 4 if lod else 10
    arc = [(-hw + 2 * hw * i / n, eave + rise * (1 - ((-hw + 2 * hw * i / n) / hw) ** 2)) for i in range(n + 1)]
    with mb.xf(Matrix.Translation((-5, 0, 0))):
        wall = S("panel_grey") if lod else T("cladding_grey", 8, 8)
        poly = [(-hw, 0), (hw, 0)] + [(x, z) for x, z in reversed(arc)]
        mb.planar(poly, (0, -hd, 0), (1, 0, 0), (0, 0, 1), wall, out=(0, -1, 0))
        mb.planar(poly, (0, hd, 0), (1, 0, 0), (0, 0, 1), wall, out=(0, 1, 0))
        mb.quad((hw, -hd, 0), (hw, hd, 0), (hw, hd, eave), (hw, -hd, eave), wall, out=(1, 0, 0))
        mb.quad((-hw, hd, 0), (-hw, -hd, 0), (-hw, -hd, eave), (-hw, hd, eave), wall, out=(-1, 0, 0))
        roof = S("roof_grey") if lod else T("roof_membrane", 12)
        ov = 0.8
        rarc = [(x * (hw + ov) / hw, z - (0.3 if abs(x) == hw else 0)) for x, z in arc]
        for i in range(n):
            (x0, z0), (x1, z1) = rarc[i], rarc[i + 1]
            mb.quad((x0, -hd - ov, z0), (x0, hd + ov, z0), (x1, hd + ov, z1), (x1, -hd - ov, z1), roof, out=(0, 0, 1))
            if not lod:
                for y, o in ((-hd - ov, -1), (hd + ov, 1)):
                    mb.quad((x0, y, z0 - 0.4), (x1, y, z1 - 0.4), (x1, y, z1), (x0, y, z0), S("white"), out=(0, o, 0))
        if not lod:
            for x0, z0 in (rarc[0], rarc[-1]):
                mb.quad((x0, -hd - ov, z0 - 0.4), (x0, hd + ov, z0 - 0.4), (x0, hd + ov, z0), (x0, -hd - ov, z0), S("white"),
                        out=(1 if x0 > 0 else -1, 0, 0))
                mb.quad((x0, -hd - ov, z0 - 0.4), (x0, hd + ov, z0 - 0.4), (x0 * hw / (hw + ov), hd + ov, z0 - 0.4),
                        (x0 * hw / (hw + ov), -hd - ov, z0 - 0.4), S("panel_grey"), out=(0, 0, -1))
        door = S("steel") if lod else T("hangar_door", 6)
        mb.quad((-36, -hd - 0.6, 0), (36, -hd - 0.6, 0), (36, -hd - 0.6, 20), (-36, -hd - 0.6, 20), door, out=(0, -1, 0))
        if not lod:
            mb.box(-38, -hd - 2.5, 20, 38, -hd, 24, {"side": T("cladding_grey", 8, 8), "pz": S("roof_grey"), "nz": S("panel_grey")}, skip=("py",))
            for x0 in (-40, 36):
                mb.box(x0, -hd - 2.5, 0, x0 + 4, -hd, 20, T("cladding_grey", 8, 8), skip=("py", "nz"))
        ann = S("white") if lod else T("office_windows", 6, 4)
        mb.box(hw, -hd, 0, hw + 10, hd, 8, {"side": ann, "pz": S("roof_grey"), "nx": ann}, skip=("nz", "nx"))
    return [("hangar_large", mb, (0, 0, 0))]


def cargo_shed(R, lod):
    mb = MB(R)
    ridge = 10 + 18 * math.tan(math.radians(5))
    with mb.xf(Matrix.Translation((5, 0, 0))):
        wall = S("sand") if lod else T("cladding_sand", 6, 6)
        roof = S("roof_grey") if lod else T("roof_membrane", 12, 12)
        gable_building(mb, 60, 36, 10, ridge, wall, roof, lod, ridge_axis="x", overhang=(0.5, 0.4))
        dock_t = {"side": S("concrete_dark"), "pz": S("concrete_light")}
        mb.box(-30, -21, 0, 30, -18, 1.2, dock_t, skip=("nz", "py"))
        if lod:
            mb.quad((-28, -18.05, 1.2), (28, -18.05, 1.2), (28, -18.05, 6.2), (-28, -18.05, 6.2), S("panel_grey"), out=(0, -1, 0))
        else:
            for xc in (-25, -15, -5, 5, 15, 25):
                mb.quad((xc - 2.25, -18.05, 1.2), (xc + 2.25, -18.05, 1.2), (xc + 2.25, -18.05, 6.2), (xc - 2.25, -18.05, 6.2),
                        Troller(), out=(0, -1, 0))
            mb.box(-30, -23, 7.0, 30, -18, 7.4, {"side": S("white"), "pz": S("roof_grey"), "nz": S("white")}, skip=("py",))
            for xc in (-20, 0, 20):
                mb.beam((xc, -18, 5.5), (xc, -22.6, 7.0), 0.2, S("panel_grey"))
        off = S("white") if lod else T("office_windows", 6, 4)
        mb.box(-40, -18, 0, -30, -4, 8, {"side": off, "pz": S("roof_grey")}, skip=("nz", "px"))
    return [("cargo_shed", mb, (0, 0, 0))]


def Troller():
    from common import Tex
    return Tex("roller_door")


# ------------------------------------------------------------ towers etc.

def obstruction_light(mb, z, lod):
    if lod:
        mb.lathe([(0.25, z), (0, z + 0.4)], 4, S("lamp_red"), mat=MAT_EMISSIVE)
    else:
        mb.lathe([(0.22, z), (0.22, z + 0.18), (0.15, z + 0.36), (0, z + 0.43)], 8, S("lamp_red"), mat=MAT_EMISSIVE)


def control_tower_a(R, lod):
    mb = MB(R)
    if lod:
        mb.lathe([(3.0, 0), (2.4, 30)], 6, S("concrete_light"))
        mb.lathe([(2.4, 30), (5.6, 34.0)], 6, S("concrete_light"))
        mb.lathe([(5.6, 34.0), (6.2, 38.6)], 6, S("glass_dark"))
        mb.lathe([(6.2, 38.6), (6.8, 39.5), (0, 40.0)], 6, S("white"))
        mb.box(-9, -7, 0, 9, 7, 6.5, {"side": S("white"), "pz": S("roof_grey")}, skip=("nz",))
        obstruction_light(mb, 40.0, 1)
        return [("control_tower_a", mb, (0, 0, 0))]
    conc = T("concrete", 6, 6)
    mb.lathe([(3.2, 0), (2.6, 4), (2.55, 10), (2.5, 16), (2.45, 22), (2.4, 28), (2.4, 30)], 12, conc, seg_per_tile=3)
    mb.lathe([(2.4, 30.0), (4.0, 32.6), (5.6, 34.0)], 12, Tfit("concrete"), seg_per_tile=3)
    mb.lathe([(5.6, 34.0), (5.6, 34.5)], 12, S("white"))
    mb.lathe([(5.6, 34.5), (6.2, 38.6)], 12, Tfit("tower_glass"), seg_per_tile=1)
    mb.lathe([(6.2, 38.6), (6.8, 38.8), (6.8, 39.5), (5.0, 39.8)], 12, S("white"))
    mb.lathe([(5.0, 39.8), (0, 40.0)], 12, S("roof_grey"))
    mb.box(1.8, -1.2, 0, 4.0, 1.2, 31.0, {"side": conc, "pz": S("roof_grey")}, skip=("nz", "nx"))
    mb.tube((0, 0, 40.0), (0, 0, 44.6), 0.12, 6, S("red_white_mast"))
    for x, y, h in ((3.0, 1.0, 2.5), (-2.5, -2.0, 1.8)):
        mb.tube((x, y, 39.8), (x, y, 39.8 + h), 0.05, 4, S("steel"))
    obstruction_light(mb, 44.6, 0)
    off = T("office_windows", 6, 4)
    mb.box(-9, -7, 0, 9, 7, 6.5, {"side": off, "pz": S("roof_grey")}, skip=("nz",))
    mb.box(-9.2, -7.2, 6.5, 9.2, 7.2, 6.9, S("white"), skip=("nz",))
    return [("control_tower_a", mb, (0, 0, 0))]


def Tfit(name):
    from common import Tex
    return Tex(name)


def control_tower_b(R, lod):
    mb = MB(R)
    if lod:
        mb.lathe([(10, 0), (10, 6)], 8, S("white"), cap_top=S("roof_grey"))
        mb.lathe([(4.6, 6), (3.4, 27)], 4, S("concrete_light"), phase=math.pi / 4)
        mb.lathe([(3.4, 27), (5.4, 28.5), (5.4, 31)], 6, S("panel_grey"))
        mb.lathe([(5.4, 31), (6.6, 35.2)], 6, S("glass_dark"))
        mb.lathe([(6.6, 35.2), (7.1, 36.0), (0, 37.7)], 6, S("white"))
        obstruction_light(mb, 37.7, 1)
        return [("control_tower_b", mb, (0, 0, 0))]
    mb.lathe([(10, 0), (10, 4), (10, 6)], 20, T("office_windows", 6, 4), seg_per_tile=2, cap_top=S("roof_grey"))
    mb.lathe([(10.2, 6), (10.2, 6.4), (0, 6.45)], 20, S("white"))
    mb.lathe([(4.6, 6.4), (4.3, 12), (4.0, 18), (3.7, 24), (3.4, 27)], 4, T("concrete", 6, 6), seg_per_tile=1, phase=math.pi / 4)
    mb.tube((5.4, 0, 6.4), (5.4, 0, 28.5), 1.0, 12, S("white"), caps=True)
    for z in (12.0, 20.0):
        mb.box(2.5, -0.6, z, 4.6, 0.6, z + 2.4, {"side": S("glass_dark"), "pz": S("white"), "nz": S("white")}, skip=("nx", "px"))
    p8 = math.pi / 8
    mb.lathe([(3.4, 27), (5.4, 28.5)], 8, S("panel_grey"), phase=p8)
    mb.lathe([(5.4, 28.5), (5.4, 31.0)], 8, T("cladding_grey", 4), seg_per_tile=1, phase=p8)
    mb.lathe([(5.4, 31.0), (5.7, 31.0)], 8, S("white"), phase=p8)
    mb.lathe([(5.7, 31.0), (6.6, 35.2)], 8, Tfit("tower_glass"), seg_per_tile=1, phase=p8)
    mb.lathe([(6.6, 35.2), (7.1, 35.4), (7.1, 36.0), (4.0, 36.2)], 8, S("white"), phase=p8)
    mb.lathe([(4.0, 36.2), (4.0, 37.6)], 8, S("panel_grey"), phase=p8)
    mb.lathe([(4.0, 37.6), (0, 37.7)], 8, S("roof_grey"), phase=p8)
    mb.tube((0, 0, 37.7), (0, 0, 42.0), 0.12, 6, S("red_white_mast"))
    obstruction_light(mb, 42.0, 0)
    for ang in (0.6, 2.8):
        x, y = 2.6 * math.cos(ang), 2.6 * math.sin(ang)
        mb.tube((x, y, 37.6), (x, y, 38.6), 0.06, 4, S("steel"))
        mb.lathe([(0.05, 0), (0.45, 0.25)], 8, S("white"), cx=0, cy=0) if False else None
        with mb.xf(Matrix.Translation((x, y, 38.6)) @ Matrix.Rotation(math.radians(70), 4, "X")):
            mb.lathe([(0.0, -0.05), (0.5, 0.0), (0.5, 0.06), (0.0, 0.25)], 8, S("white"))
    return [("control_tower_b", mb, (0, 0, 0))]


def fuel_farm_tank(R, lod):
    mb = MB(R)
    if lod:
        mb.lathe([(10, 0), (10, 12), (0, 13.6)], 10, S("white"))
        for (x0, y0, x1, y1) in ((-14, -14, 14, -13.6), (-14, 13.6, 14, 14), (-14, -13.6, -13.6, 13.6), (13.6, -13.6, 14, 13.6)):
            mb.box(x0, y0, 0, x1, y1, 1.4, S("concrete_light"), skip=("nz",))
        return [("fuel_farm_tank", mb, (0, 0, 0))]
    mb.lathe([(10, 0), (10, 12)], 20, T("tank_shell", 6.28), seg_per_tile=2)
    mb.lathe([(10, 12), (10.12, 12.02), (0, 13.6)], 20, S("white"))
    # roof handrail
    n = 20
    ring = [(9.7 * math.cos(2 * math.pi * i / n), 9.7 * math.sin(2 * math.pi * i / n)) for i in range(n)]
    for i in range(n):
        a, b = ring[i], ring[(i + 1) % n]
        za = 12.05 + (10 - 9.7) * 0.13 + 1.0
        mb.beam((a[0], a[1], za), (b[0], b[1], za), 0.05, S("safety_yellow"))
        if i % 2 == 0:
            mb.beam((a[0], a[1], za - 1.0), (a[0], a[1], za), 0.05, S("safety_yellow"))
    # spiral stair
    steps = 12
    a0, a1 = math.radians(200), math.radians(320)
    for i in range(steps):
        t0, t1 = i / steps, (i + 1) / steps
        A0, A1 = a0 + (a1 - a0) * t0, a0 + (a1 - a0) * t1
        z0, z1 = 12.0 * t0, 12.0 * t1
        p = lambda r, A, z: (r * math.cos(A), r * math.sin(A), z)
        mb.quad(p(10.0, A0, z0), p(11.0, A0, z0), p(11.0, A1, z1), p(10.0, A1, z1), S("steel"), out=(0, 0, 1))
        u0, u1 = max(z0 - 0.25, 0.0), max(z1 - 0.25, 0.0)
        mb.quad(p(10.0, A0, u0), p(11.0, A0, u0), p(11.0, A1, u1), p(10.0, A1, u1), S("dark_metal"), out=(0, 0, -1))
        mb.quad(p(11.0, A0, u0), p(11.0, A1, u1), p(11.0, A1, z1), p(11.0, A0, z0), S("dark_metal"),
                out=(math.cos((A0 + A1) / 2), math.sin((A0 + A1) / 2), 0))
        mb.beam(p(11.0, A0, z0 + 1.0), p(11.0, A1, z1 + 1.0), 0.05, S("safety_yellow"))
        if i % 3 == 0:
            mb.beam(p(11.0, A0, z0), p(11.0, A0, z0 + 1.0), 0.05, S("safety_yellow"))
    for (x0, y0, x1, y1) in ((-14, -14, 14, -13.6), (-14, 13.6, 14, 14), (-14, -13.6, -13.6, 13.6), (13.6, -13.6, 14, 13.6)):
        mb.box(x0, y0, 0, x1, y1, 1.4, {"side": T("concrete", 6, 6), "pz": S("concrete_light")}, skip=("nz",))
    for x in (-1.2, 1.2):
        mb.tube((x, -9.9, 0.8), (x, -15.5, 0.8), 0.3, 8, S("steel"))
        mb.box(x - 0.5, -12.4, 0, x + 0.5, -11.6, 1.4, S("safety_yellow"), skip=("nz",))
    return [("fuel_farm_tank", mb, (0, 0, 0))]


def atc_radar_dome(R, lod):
    mb = MB(R)
    top = 16.0
    rc = 4.5
    cz = top + 0.4 + rc * 0.6
    if lod:
        mb.box(-4, -4, 0, 4, 4, 3.5, {"side": S("panel_grey"), "pz": S("roof_grey")}, skip=("nz",))
        mb.lathe([(2.6 * 1.414, 3.5), (1.5 * 1.414, top)], 4, S("white"), phase=math.pi / 4)
        prof = [(rc * math.cos(a), cz + rc * math.sin(a)) for a in (math.asin(-0.6), -0.2, 0.5, 1.1, math.pi / 2)]
        mb.lathe(prof, 8, S("radome_white"), cap_bot=S("radome_white"))
        obstruction_light(mb, cz + rc, 1)
        return [("atc_radar_dome", mb, (0, 0, 0))]
    clad = T("cladding_grey", 4, 4)
    mb.box(-4, -4, 0, 4, 4, 3.5, {"side": clad, "pz": S("roof_grey")}, skip=("nz",))
    mb.quad((-0.6, -4.03, 0), (0.6, -4.03, 0), (0.6, -4.03, 2.2), (-0.6, -4.03, 2.2), Tdoor(), out=(0, -1, 0))
    levels = [3.5, 7.67, 11.83, top]

    def half(z):
        return 2.6 + (1.5 - 2.6) * (z - 3.5) / (top - 3.5)
    corners = [(1, 1), (-1, 1), (-1, -1), (1, -1)]
    W = S("white")
    for sx, sy in corners:
        mb.beam((sx * 2.6, sy * 2.6, 3.5), (sx * 1.5, sy * 1.5, top), 0.22, W)
    for li, z in enumerate(levels):
        h = half(z)
        if li > 0:
            for k in range(4):
                a, b = corners[k], corners[(k + 1) % 4]
                mb.beam((a[0] * h, a[1] * h, z), (b[0] * h, b[1] * h, z), 0.12, W)
        if li < 3:
            z1 = levels[li + 1]
            h1 = half(z1)
            for k in range(4):
                a, b = corners[k], corners[(k + 1) % 4]
                mb.beam((a[0] * h, a[1] * h, z), (b[0] * h1, b[1] * h1, z1), 0.08, W)
                mb.beam((b[0] * h, b[1] * h, z), (a[0] * h1, a[1] * h1, z1), 0.08, W)
    mb.box(-2.2, -2.2, top, 2.2, 2.2, top + 0.4, {"side": S("steel"), "pz": S("steel"), "nz": S("dark_metal")})
    angs = [math.asin(-0.6)] + [math.radians(a) for a in (-24, -12, 0, 12, 24, 36, 48, 60, 72, 90)]
    prof = [(rc * math.cos(a), cz + rc * math.sin(a)) for a in angs]
    mb.lathe(prof, 18, T("radome_panels", 2, 2), seg_per_tile=1, cap_bot=S("radome_white"))
    mb.lathe([(3.7, top + 0.4), (3.7, cz + rc * -0.6 + 0.05)], 18, S("panel_grey"), cap_bot=S("dark_metal")) if False else None
    obstruction_light(mb, cz + rc - 0.02, 0)
    return [("atc_radar_dome", mb, (0, 0, 0))]


SPECS = [
    {"name": "terminal_straight", "build": terminal_straight, "tags": ["terminal", "modular", "airside", "landside"],
     "notes": "24 m module along X (joints open at x=+-12). Wall lines at z=+-15 (glTF), 3 m roof overhang, roof at y=14. "
              "-Z(glTF)=landside with kerb canopy, +Z=airside. Chain modules along X; cap with terminal_pier_end."},
    {"name": "terminal_glass_facade", "build": terminal_glass_facade, "tags": ["terminal", "modular", "atrium", "glazing"],
     "notes": "Drop-in alternative to terminal_straight (same 24 m x 30 m envelope and joints) with full-height glazing, sun fins and a vaulted skylight."},
    {"name": "terminal_corner", "build": terminal_corner, "tags": ["terminal", "modular", "corner"],
     "notes": "30 x 30 m L-corner. Facades on -X and +Z(glTF) sides, open joints on +X (x=+15) and -Z (z=-15). "
              "Inner-corner roof overhangs of the two adjoining modules overlap by 3 x 3 m."},
    {"name": "terminal_pier_end", "build": terminal_pier_end, "tags": ["terminal", "modular", "pier", "end_cap"],
     "notes": "Semicircular pier/end cap, radius 15 m to the wall line. Open joint at x=-7.5 (glTF) matches the terminal_straight section."},
    {"name": "jetbridge_rotunda", "yaw180": True, "build": jetbridge_rotunda, "tags": ["jetbridge", "gate"],
     "notes": "Fixed rotunda on a column, floor at y=4.0. Terminal stub faces -Z (towards the terminal), bridge exits +Z. Snap jetbridge_tunnel_a's rear_floor_center attach point "
              "to attach_points_m.tunnel_a_rear. Single static mesh: to aim the bridge, yaw the whole rotunda about the vertical "
              "axis through attach_points_m.pivot.",
     "extra": {"attach_points_m": {"tunnel_a_rear": [0, 4.0, -2.9], "pivot": [0, 0, -0.5]}}},
    {"name": "jetbridge_tunnel_a", "yaw180": True, "build": jetbridge_tunnel_a, "anchor": "rear_floor_center", "tags": ["jetbridge", "telescopic", "segment"],
     "notes": "Outer telescopic tunnel 14.0 m long, 3.0 x 3.0 m section, open ends. The rear (terminal-side) floor centre is "
              "attach_points_m.rear_floor_center (= design_origin_m, at the -Z end); the tunnel runs from there along +Z towards the aircraft.",
     "extra": {"segment_length_m": 14.0, "section_m": [3.0, 3.0]}},
    {"name": "jetbridge_tunnel_b", "yaw180": True, "build": jetbridge_tunnel_b, "anchor": "rear_floor_center", "tags": ["jetbridge", "telescopic", "segment"],
     "notes": "Inner telescopic tunnel 14.0 m long, 2.6 x 2.7 m section; slides inside tunnel_a. Mount at +0.15 m above tunnel_a's floor, "
              "same axis. Extension = overlap 1..13 m, giving 15-27 m total tunnel length before the cab.",
     "extra": {"segment_length_m": 14.0, "section_m": [2.6, 2.7], "mount_offset_in_tunnel_a_m": [0, 0.15, 0], "min_overlap_m": 1.0}},
    {"name": "jetbridge_cab", "build": jetbridge_cab, "tags": ["jetbridge", "cab", "drive_unit"],
     "notes": "Aircraft-end cab with bellows canopy and wheeled drive column. Cab floor at y=4.2. The bellows (aircraft end) face +Z; "
              "the tunnel face is at attach_points_m.tunnel_b_front. Single static mesh: the renderer may raise/lower or pitch the "
              "whole cab to match the tunnel.",
     "yaw180": True,
     "extra": {"attach_points_m": {"tunnel_b_front": [0, 4.2, 2.0]}}},
    {"name": "hangar_small", "build": hangar_small, "tags": ["hangar", "ga"],
     "notes": "24 x 20 m GA/maintenance hangar, 10-degree gable, 20 m sliding door on +Z(glTF)."},
    {"name": "hangar_large", "build": hangar_large, "tags": ["hangar", "widebody", "mro"],
     "notes": "80 x 64 m bow-roof widebody hangar with 72 x 20 m door on +Z(glTF), door header and 10 m office lean-to on +X."},
    {"name": "control_tower_a", "build": control_tower_a, "emissive": True, "tags": ["tower", "atc", "obstruction_light"],
     "notes": "Round shaft tower, cab glazing 34.5-38.6 m, red obstruction light (emissive) on the mast top at ~45 m."},
    {"name": "control_tower_b", "build": control_tower_b, "emissive": True, "tags": ["tower", "atc", "obstruction_light"],
     "notes": "Tapered square shaft with separate stair core, octagonal two-tier cab and round base drum; obstruction light ~42 m."},
    {"name": "fuel_farm_tank", "build": fuel_farm_tank, "tags": ["fuel", "tank", "industrial"],
     "notes": "20 m diameter x 12 m fixed-roof tank with spiral stair, roof handrail, 28 x 28 m bund wall and two outlet pipes."},
    {"name": "cargo_shed", "build": cargo_shed, "tags": ["cargo", "warehouse"],
     "notes": "60 x 36 m cargo shed with loading dock, six roller doors and canopy on +Z(glTF), office block on -X."},
    {"name": "atc_radar_dome", "build": atc_radar_dome, "emissive": True, "tags": ["radar", "radome", "atc"],
     "notes": "Equipment building + 16 m lattice tower + 9 m radome; obstruction light on top."},
]


def main():
    reset_scene()
    build_atlas(CAT)
    entries = run_assets(CAT, SPECS)
    update_manifest(CAT, entries)


if __name__ == "__main__":
    main()
