"""Section 6 (airport extras) builder: geometry for assets/kit/airport2/*.glb and their manifest entries.

Geometry is built directly in Python (tools/assets2/mesh2.py) - boxes, cylinders and extruded convex profiles
UV-mapped into assets/kit/atlas/airport2.png - and written as strict single-primitive .glb files.
Run tools/assets2/atlas_airport2.py first (it writes the atlas rects this script reads).

  python3 tools/assets2/build_airport2.py

CC0 1.0 - original work for Virtual Cockpit. Generic shapes only: no brands, logos, liveries or real buildings.
"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import mesh2  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KIT = os.path.join(ROOT, "assets", "kit")
OUT = os.path.join(KIT, "airport2")
CAT = "airport2"
RECTS = {k: (v["x"], v["y"], v["w"], v["h"]) for k, v in json.load(open(os.path.join(KIT, "atlas", CAT + ".json"))).items()}
EMISSIVE = ["headlights", "jb_cab_side", "jb_rotunda_side", "jb_tunnel_side", "lens_amber", "lens_green", "lens_red",
            "lens_white", "sign_face_blank", "stand_sign_blank", "stop_board_face"]


class TrackMesh(mesh2.Mesh):
    """Mesh that remembers which atlas regions it samples (for emissive_regions)."""

    def __init__(self):
        super().__init__(RECTS)
        self.used = set()

    def uv(self, rect, s, t):
        if isinstance(rect, str):
            self.used.add(rect)
        return super().uv(rect, s, t)


def wheel(m, x, yc, z, r, width, seg=8, hub=True):
    """Wheel with its axle along X. Tread = tyre rect edge, sides = tyre rect (hub drawn in the texture)."""
    m.cyl('x', (yc, z), r, x - width / 2, x + width / 2, seg, 'chassis_black', cap_rect='tyre', caps=(hub, hub))


def wheel_box(m, x0, x1, yc, z, r):
    """LOD1 wheel / axle stand-in: box without top and bottom."""
    m.box(x0, yc - r, z - r * 0.8, x1, yc + r, z + r * 0.8, 'tyre', skip=('-y',))


# ====================================================================== jet bridge parts
TUN_OUT = dict(w=3.0, h=3.0, L=12.0)
TUN_IN = dict(w=2.6, h=2.66, L=12.0)
ROT_FLOOR = 3.85          # rotunda floor-bottom height = outer tunnel pivot height
ROT_R = 2.3


def tunnel(m, w, h, L, ring=0.12, lod=0):
    hw = w / 2
    if lod == 1:
        m.box(-hw, 0, 0, hw, h, L, 'jb_tunnel_side',
              faces={'+y': 'jb_tunnel_roof', '-y': 'jb_floor', '+z': 'jb_frame', '-z': 'jb_frame'})
        return
    base = 0.18
    # side walls (window band texture is seamless along the length -> segments tile)
    m.quad((hw, base, L), (hw, base, 0), (hw, h, 0), (hw, h, L), 'jb_tunnel_side')
    m.quad((-hw, base, 0), (-hw, base, L), (-hw, h, L), (-hw, h, 0), 'jb_tunnel_side')
    # chassis strip along the bottom
    m.box(-hw, 0, 0, hw, base, L, 'jb_frame', skip=('+y',), faces={'-y': 'jb_floor'})
    # roof with a shallow raised walkway cap and gutters
    m.quad((-hw, h, L), (hw, h, L), (hw, h, 0), (-hw, h, 0), 'jb_tunnel_roof')
    m.box(-hw + 0.35, h, 0.05, hw - 0.35, h + 0.10, L - 0.05, 'jb_tunnel_roof', skip=('-y',))
    # end rings (both ends): frame boxes framing the open ends
    for z0 in (0.0, L - 0.15):
        z1 = z0 + 0.15
        m.box(-hw - 0.02, h - ring, z0, hw + 0.02, h + 0.02, z1, 'jb_frame')
        m.box(-hw - 0.02, 0, z0, hw + 0.02, base, z1, 'jb_frame', skip=('-y',))
        m.box(-hw - 0.02, base, z0, -hw + ring, h - ring, z1, 'jb_frame', skip=('-y', '+y'))
        m.box(hw - ring, base, z0, hw + 0.02, h - ring, z1, 'jb_frame', skip=('-y', '+y'))
    # interior (seen through the open ends): inward-facing walls, ceiling and walkway floor
    i = ring
    m.quad((hw - i, base, 0), (hw - i, base, L), (hw - i, h - i, L), (hw - i, h - i, 0), 'jb_frame')
    m.quad((-hw + i, base, L), (-hw + i, base, 0), (-hw + i, h - i, 0), (-hw + i, h - i, L), 'jb_frame')
    m.quad((-hw + i, h - i, 0), (hw - i, h - i, 0), (hw - i, h - i, L), (-hw + i, h - i, L), 'jb_tunnel_roof')
    m.quad((-hw + i, base, L), (hw - i, base, L), (hw - i, base, 0), (-hw + i, base, 0), 'jb_floor')


def jb_tunnel_outer(m, lod):
    tunnel(m, lod=lod, **TUN_OUT)


def jb_tunnel_inner(m, lod):
    tunnel(m, lod=lod, **TUN_IN)


def jb_rotunda(m, lod):
    if lod == 1:
        m.cyl('y', (0, 0), 0.55, 0, ROT_FLOOR, 4, 'column_white', caps=(False, False), smooth=False)
        m.cyl('y', (0, 0), ROT_R, ROT_FLOOR, 7.0, 8, 'jb_rotunda_side', cap_rect='jb_tunnel_roof', caps=(True, True))
        return
    m.box(-0.8, 0, -0.8, 0.8, 0.35, 0.8, 'concrete', skip=('-y',))
    m.cyl('y', (0, 0), 0.55, 0.35, ROT_FLOOR, 12, 'column_white', caps=(False, False))
    # flared column head
    m.cyl('y', (0, 0), 0.55, ROT_FLOOR - 0.6, ROT_FLOOR, 12, 'steel_grey', r1=1.4, caps=(False, False))
    m.cyl('y', (0, 0), ROT_R, ROT_FLOOR, 6.9, 16, 'jb_rotunda_side', cap_rect='jb_floor', caps=(True, False))
    m.cyl('y', (0, 0), ROT_R + 0.12, 6.9, 7.15, 16, 'jb_frame', cap_rect='jb_tunnel_roof', caps=(True, True))
    # portal where the outer tunnel enters (+Z) - flush with the drum's +Z extreme
    pw, ph = 1.6, 3.2
    m.box(-pw, ROT_FLOOR - 0.05, ROT_R - 0.45, pw, ROT_FLOOR + ph, ROT_R, 'jb_frame')
    # terminal-side door portal (-Z), same depth so the footprint stays centred on the column
    m.box(-pw, ROT_FLOOR - 0.05, -ROT_R, pw, ROT_FLOOR + ph, -ROT_R + 0.45, 'jb_frame')
    # small service ladder cage on the column
    m.box(0.55, 0.35, -0.12, 0.75, ROT_FLOOR - 0.6, 0.12, 'safety_yellow', skip=('-y',))


def jb_cab(m, lod):
    W, H, D = 3.6, 3.0, 3.2
    if lod == 1:
        m.box(-W / 2, 0, 0, W / 2, H, D + 0.8, 'jb_cab_side', skip=('-y',), faces={'+y': 'jb_tunnel_roof'})
        return
    # floor slab with hazard edge
    m.box(-W / 2, 0, 0, W / 2, 0.2, D, 'jb_floor', faces={'+z': 'hazard_stripe', '-x': 'hazard_stripe', '+x': 'hazard_stripe'})
    # cab room: glazed sides and front, solid rear (with the tunnel opening drawn as a frame)
    m.box(-W / 2, 0.2, 0, W / 2, H, D, 'jb_cab_side', skip=('-y', '-z'), faces={'+y': 'jb_tunnel_roof'})
    m.quad((W / 2, 0.2, 0), (-W / 2, 0.2, 0), (-W / 2, H, 0), (W / 2, H, 0), 'jb_frame')
    # roof edge and sun hood over the front glazing
    m.box(-W / 2 - 0.05, H, -0.05, W / 2 + 0.05, H + 0.15, D + 0.35, 'jb_frame')
    # bellows canopy: three nested hoops getting smaller toward the aircraft
    for k, (bw, bh, z0, z1) in enumerate(((3.2, 2.75, D, D + 0.3), (3.05, 2.6, D + 0.3, D + 0.6), (2.9, 2.45, D + 0.6, D + 0.85))):
        m.box(-bw / 2, 0.2, z0, bw / 2, 0.2 + bh, z1, 'jb_bellows', skip=('-z',), faces={'+z': 'rubber_black', '-y': 'rubber_black'})
    # level-floor bumper at the door sill
    m.box(-1.3, 0.0, D + 0.85, 1.3, 0.25, D + 1.0, 'safety_yellow')
    # floor lights / sill bar
    m.box(-0.9, 0.25, D + 0.85, 0.9, 0.3, D + 0.95, 'lens_amber', skip=('-y',))


def jb_bogie(m, lod):
    if lod == 1:
        wheel_box(m, -1.2, 1.2, 0.5, 0.0, 0.5)
        m.box(-0.18, 1.0, -0.18, 0.18, 3.0, 0.18, 'steel_grey', skip=('-y',))
        return
    for sx in (-1, 1):
        wheel(m, sx * 1.0, 0.5, 0.0, 0.5, 0.36, seg=12)
        # drive motor housing
        m.box(sx * 0.82 - 0.18, 0.55, -0.5, sx * 0.82 + 0.18, 0.95, -0.15, 'paint_grey', skip=('-y',))
    m.box(-1.15, 0.35, -0.22, 1.15, 0.7, 0.22, 'safety_yellow', faces={'+z': 'hazard_stripe', '-z': 'hazard_stripe'})
    # lower (inner) column of the telescopic lift
    m.box(-0.18, 0.7, -0.18, 0.18, 3.0, 0.18, 'steel_grey', skip=('-y',))
    m.box(-0.24, 0.7, -0.24, 0.24, 1.0, 0.24, 'jb_frame', skip=('-y',))


def jb_column_sleeve(m, lod):
    if lod == 1:
        m.box(-0.26, 0, -0.26, 0.26, 2.52, 0.26, 'column_white', skip=('-y',))
        return
    m.box(-0.26, 0, -0.26, 0.26, 2.4, 0.26, 'column_white', faces={'-y': 'jb_frame'})
    m.box(-0.32, 0.0, -0.32, 0.32, 0.12, 0.32, 'jb_frame')
    m.box(-0.6, 2.4, -0.4, 0.6, 2.52, 0.4, 'jb_frame')
    for sx in (-1, 1):   # diagonal braces to the plate
        k = m.mark()
        m.box(-0.04, 0, -0.04, 0.04, 0.9, 0.04, 'jb_frame', skip=('-y', '+y'))
        m.rotate_z(k, sx * -28)
        m.translate(k, (sx * 0.26, 1.62, 0))


# ====================================================================== approach lighting fixtures
def als_fixture(m, lod):
    if lod == 1:
        m.box(-0.03, 0, -0.03, 0.03, 0.42, 0.03, 'steel_grey', skip=('-y', '+y'))
        m.box(-0.12, 0.40, -0.10, 0.12, 0.62, 0.14, 'lamp_housing', skip=('-y',), faces={'+z': 'lens_white'})
        return
    m.box(-0.18, 0, -0.18, 0.18, 0.05, 0.18, 'concrete', skip=('-y',))
    m.cyl('y', (0, 0), 0.04, 0.05, 0.30, 8, 'steel_grey', caps=(False, False))
    m.cyl('y', (0, 0), 0.055, 0.28, 0.33, 8, 'safety_yellow', caps=(False, True))         # frangible coupling
    m.cyl('y', (0, 0), 0.03, 0.33, 0.42, 6, 'steel_grey', caps=(False, False))
    m.box(-0.15, 0.40, -0.03, 0.15, 0.44, 0.03, 'steel_grey')                                # yoke
    for sx in (-1, 1):
        m.box(sx * 0.14 - 0.015, 0.44, -0.03, sx * 0.14 + 0.015, 0.58, 0.03, 'steel_grey', skip=('-y',))
    m.cyl('z', (0, 0.51), 0.12, -0.10, 0.12, 12, 'lamp_housing', cap_rect='lens_white', caps=(True, True))
    m.box(-0.13, 0.62, 0.02, 0.13, 0.64, 0.17, 'lamp_housing')                              # visor hood


def als_light_bar(m, lod):
    xs = [-2.0, -1.0, 0.0, 1.0, 2.0]
    if lod == 1:
        m.box(-0.06, 0, -0.06, 0.06, 1.2, 0.06, 'steel_grey', skip=('-y', '+y'))
        m.box(-2.2, 1.16, -0.05, 2.2, 1.24, 0.05, 'steel_grey', skip=('-y',))
        for x in xs:
            m.quad((x - 0.09, 1.25, 0.12), (x + 0.09, 1.25, 0.12), (x + 0.09, 1.43, 0.12), (x - 0.09, 1.43, 0.12), 'lens_white')
        return
    m.box(-0.25, 0, -0.25, 0.25, 0.06, 0.25, 'concrete', skip=('-y',))
    m.box(-0.06, 0.06, -0.06, 0.06, 1.16, 0.06, 'steel_grey', skip=('-y',))
    m.box(-0.09, 0.40, -0.09, 0.09, 0.46, 0.09, 'safety_yellow', skip=())                   # frangible joint
    m.box(-2.2, 1.16, -0.05, 2.2, 1.24, 0.05, 'steel_grey')
    for x in xs:
        m.box(x - 0.03, 1.24, -0.03, x + 0.03, 1.28, 0.03, 'steel_grey', skip=('-y',))
        m.cyl('z', (x, 1.34), 0.09, -0.08, 0.12, 8, 'lamp_housing', cap_rect='lens_white', caps=(True, True))


# ====================================================================== stand guidance
def stand_stop_board(m, lod):
    if lod == 1:
        m.quad((-1.6, 2.4, 0.05), (1.6, 2.4, 0.05), (1.6, 3.6, 0.05), (-1.6, 3.6, 0.05), 'stop_board_face')
        m.quad((1.6, 2.4, -0.05), (-1.6, 2.4, -0.05), (-1.6, 3.6, -0.05), (1.6, 3.6, -0.05), 'sign_back')
        for x in (-1.2, 1.2):
            m.quad((x - 0.06, 0, 0.0), (x + 0.06, 0, 0.0), (x + 0.06, 2.4, 0.0), (x - 0.06, 2.4, 0.0), 'steel_grey')
        return
    for x in (-1.2, 1.2):
        m.box(x - 0.30, 0, -0.30, x + 0.30, 0.15, 0.30, 'concrete', skip=('-y',))
        m.box(x - 0.06, 0.15, -0.06, x + 0.06, 2.4, 0.06, 'steel_grey', skip=('-y', '+y'))
    m.box(-1.6, 2.4, -0.05, 1.6, 3.6, 0.05, 'sign_frame', faces={'+z': 'stop_board_face', '-z': 'sign_back'})
    m.box(-1.7, 3.6, -0.14, 1.7, 3.68, 0.20, 'sign_frame')                                   # top hood
    m.box(-1.5, 3.56, 0.14, 1.5, 3.6, 0.20, 'lens_white', skip=('+y',))                      # face floodlight strip


def stand_number_sign(m, lod):
    if lod == 1:
        m.box(-0.6, 2.5, -0.125, 0.6, 3.7, 0.125, 'sign_frame', skip=('-y',), faces={'+z': 'stand_sign_blank', '-z': 'stand_sign_blank'})
        m.quad((-0.06, 0, 0.0), (0.06, 0, 0.0), (0.06, 2.5, 0.0), (-0.06, 2.5, 0.0), 'steel_grey')
        return
    m.box(-0.25, 0, -0.25, 0.25, 0.08, 0.25, 'concrete', skip=('-y',))
    m.cyl('y', (0, 0), 0.06, 0.08, 2.5, 8, 'steel_grey', caps=(False, False))
    m.box(-0.6, 2.5, -0.125, 0.6, 3.7, 0.125, 'sign_frame', faces={'+z': 'stand_sign_blank', '-z': 'stand_sign_blank'})
    m.box(-0.65, 3.7, -0.16, 0.65, 3.76, 0.16, 'sign_frame')


# ====================================================================== taxiway signs
SIGN_PW, SIGN_FH, SIGN_D, SIGN_LEG = 1.2, 0.9, 0.32, 0.35


def twy_sign(n):
    W = n * SIGN_PW
    x0 = -W / 2
    y0, y1 = SIGN_LEG, SIGN_LEG + SIGN_FH
    d = SIGN_D / 2

    def build(m, lod):
        if lod == 1:
            m.quad((x0, y0, d), (-x0, y0, d), (-x0, y1, d), (x0, y1, d), 'sign_face_blank')
            m.quad((-x0, y0, -d), (x0, y0, -d), (x0, y1, -d), (-x0, y1, -d), 'sign_face_blank')
            m.quad((x0, y1, d), (-x0, y1, d), (-x0, y1, -d), (x0, y1, -d), 'sign_frame')
            m.quad((-x0, y0, d), (-x0, y0, -d), (-x0, y1, -d), (-x0, y1, d), 'sign_frame')
            m.quad((x0, y0, -d), (x0, y0, d), (x0, y1, d), (x0, y1, -d), 'sign_frame')
            return
        for i in range(n):          # one face quad per panel and side (legends are per panel)
            a, b = x0 + i * SIGN_PW, x0 + (i + 1) * SIGN_PW
            m.quad((a, y0, d), (b, y0, d), (b, y1, d), (a, y1, d), 'sign_face_blank')
            m.quad((b, y0, -d), (a, y0, -d), (a, y1, -d), (b, y1, -d), 'sign_face_blank')
        m.box(x0, y0, -d, -x0, y1, d, 'sign_frame', skip=('+z', '-z'))
        m.box(x0 - 0.03, y1, -d - 0.03, -x0 + 0.03, y1 + 0.05, d + 0.03, 'sign_frame')          # cap
        for i in range(n + 1):
            lx = x0 + i * SIGN_PW
            lx = min(max(lx, x0 + 0.12), -x0 - 0.12)
            m.box(lx - 0.04, 0, -0.04, lx + 0.04, y0, 0.04, 'steel_grey', skip=('-y', '+y'))
            m.box(lx - 0.07, 0.10, -0.07, lx + 0.07, 0.14, 0.07, 'safety_yellow', skip=())     # frangible coupling
    return build


def sign_faces(n):
    out = []
    W = n * SIGN_PW
    for i in range(n):
        cx = -W / 2 + (i + 0.5) * SIGN_PW
        for side, z, nz in (("front", SIGN_D / 2, 1), ("back", -SIGN_D / 2, -1)):
            out.append({"panel": i, "side": side, "centre_m": [round(cx, 3), round(SIGN_LEG + SIGN_FH / 2, 3), round(z, 3)],
                        "size_m": [SIGN_PW, SIGN_FH], "normal": [0, 0, nz]})
    return out


# ====================================================================== apron clutter (props <= 300 tris)
def baggage_cart(m, lod):
    if lod == 1:
        m.box(-0.75, 0.40, -1.5, 0.75, 1.80, 1.5, 'cart_curtain', skip=('-y',), faces={'+y': 'paint_white'})
        for z in (-1.05, 1.05):
            wheel_box(m, -0.75, 0.75, 0.22, z, 0.22)
        return
    for sx in (-1, 1):
        for z in (-1.05, 1.05):
            wheel(m, sx * 0.68, 0.22, z, 0.22, 0.14, seg=8)
    m.box(-0.72, 0.40, -1.5, 0.72, 0.52, 1.5, 'paint_grey')
    m.box(-0.76, 1.74, -1.53, 0.76, 1.80, 1.53, 'paint_white')
    for sx in (-1, 1):
        for sz in (-1, 1):
            m.box(sx * 0.72 - 0.03, 0.52, sz * 1.48 - 0.03, sx * 0.72 + 0.03, 1.74, sz * 1.48 + 0.03, 'steel_grey', skip=('-y', '+y'))
        m.box(sx * 0.72 - 0.01, 0.62, -1.45, sx * 0.72 + 0.01, 1.70, 1.45, 'cart_curtain')
    for sz in (-1, 1):
        m.box(-0.69, 0.52, sz * 1.48 - 0.01, 0.69, 0.90, sz * 1.48 + 0.01, 'paint_grey')
    m.box(-0.03, 0.30, 1.5, 0.03, 0.36, 2.25, 'steel_grey', skip=('-z',))
    m.box(-0.08, 0.28, 2.15, 0.08, 0.38, 2.3, 'steel_grey', skip=('-z',))


def uld_ld3(m, lod):
    # IATA LD3 (AKE): base 1.562 m x depth 1.534 m, overall width 2.007 m, height 1.630 m (see manifest notes)
    if lod == 1:
        m.box(0, 0, -0.767, 2.007, 1.63, 0.767, 'uld_side', skip=('-y',), faces={'+z': 'uld_front'})
        return
    prof = [(0.0, 0.0), (1.562, 0.0), (2.007, 0.80), (2.007, 1.630), (0.0, 1.630)]
    m.extrude(prof, 'z', -0.767, 0.767, 'uld_side', cap_rect='uld_front',
              side_rects=['chassis_black', 'uld_side', 'uld_side', 'uld_side', 'uld_side'])
    k = m.mark()
    for x0, x1, yb in ((0.0, 0.05, 0.07), (1.957, 2.007, 0.80)):
        m.box(x0, yb, 0.767, x1, 1.60, 0.79, 'steel_grey', skip=('-y',))                      # door-side corner posts
    m.box(0.0, 1.57, 0.767, 2.007, 1.63, 0.79, 'steel_grey', skip=('-y',))                    # door header


def uld_dolly(m, lod):
    if lod == 1:
        m.box(-0.81, 0.40, -0.85, 0.81, 0.52, 0.85, 'dolly_rollers', faces={'+x': 'chassis_black', '-x': 'chassis_black', '-y': 'chassis_black'})
        for z in (-0.6, 0.6):
            wheel_box(m, -0.70, 0.70, 0.2, z, 0.2)
        return
    for sx in (-1, 1):
        for z in (-0.6, 0.6):
            wheel(m, sx * 0.62, 0.2, z, 0.2, 0.14, seg=8)
    m.box(-0.81, 0.40, -0.85, 0.81, 0.52, 0.85, 'chassis_black', faces={'+y': 'dolly_rollers'})
    for sx in (-1, 1):
        m.box(sx * 0.81 - (0.05 if sx > 0 else 0), 0.52, -0.85, sx * 0.81 + (0 if sx > 0 else 0.05), 0.62, 0.85, 'safety_yellow', skip=('-y',))
    for sz in (-1, 1):
        m.box(-0.30, 0.52, sz * 0.85 - (0.04 if sz > 0 else 0), 0.30, 0.66, sz * 0.85 + (0 if sz > 0 else 0.04), 'safety_yellow', skip=('-y',))
    m.box(-0.03, 0.28, 0.85, 0.03, 0.34, 1.75, 'steel_grey', skip=('-z',))
    m.box(-0.10, 0.26, 1.65, 0.10, 0.36, 1.80, 'steel_grey', skip=('-z',))


def chocks(m, lod):
    if lod == 1:
        for z, rot in ((-0.55, 0), (0.55, 180)):
            k = m.mark()
            m.extrude([(-0.2, 0.0), (0.2, 0.0), (0.0, 0.18)], 'x', -0.125, 0.125, 'safety_yellow', caps=(True, True),
                      side_rects=['safety_yellow', 'safety_yellow', 'safety_yellow'])
            # drop the bottom face (first side quad = 2 triangles)
            del m.I[k[1]:k[1] + 6]
            m.rotate_y(k, rot)
            m.translate(k, (0, 0, z))
        return
    for z, rot in ((-0.55, 0), (0.55, 180)):
        k = m.mark()
        m.extrude([(-0.2, 0.0), (0.2, 0.0), (0.10, 0.18), (-0.06, 0.18)], 'x', -0.125, 0.125, 'safety_yellow',
                  side_rects=['rubber_black', 'safety_yellow', 'safety_yellow', 'safety_yellow'])
        m.box(-0.10, 0.18, 0.02, 0.10, 0.22, 0.08, 'rubber_black', skip=('-y',))                 # handle
        m.box(-0.11, 0.0, -0.21, 0.11, 0.03, -0.19, 'rubber_black', skip=('-y',))
        m.rotate_y(k, rot)
        m.translate(k, (0, 0, z))
    m.box(-0.012, 0.0, -0.37, 0.012, 0.02, 0.37, 'rubber_black', skip=('-y', '-z', '+z'))         # connecting rope


def cone(m, lod):
    if lod == 1:
        m.cyl('y', (0, 0), 0.17, 0.04, 0.75, 4, 'cone_orange', r1=0.03, caps=(False, False), smooth=False, phase=math.pi / 4)
        m.quad((-0.2, 0.04, 0.2), (0.2, 0.04, 0.2), (0.2, 0.04, -0.2), (-0.2, 0.04, -0.2), 'rubber_black')
        return
    m.box(-0.2, 0, -0.2, 0.2, 0.04, 0.2, 'rubber_black', skip=('-y',))
    m.cyl('y', (0, 0), 0.16, 0.04, 0.75, 12, 'cone_orange', r1=0.028, cap_rect='cone_orange', caps=(False, True))


def gpu(m, lod):
    if lod == 1:
        m.box(-0.55, 0.45, -1.0, 0.55, 1.55, 1.0, 'paint_white', skip=('-y',), faces={'+x': 'gpu_panel', '-z': 'grille'})
        for z in (-0.65, 0.65):
            wheel_box(m, -0.70, 0.70, 0.28, z, 0.28)
        return
    for sx in (-1, 1):
        for z in (-0.65, 0.65):
            wheel(m, sx * 0.62, 0.28, z, 0.28, 0.16, seg=8)
    m.box(-0.50, 0.30, -1.05, 0.50, 0.45, 1.05, 'chassis_black')
    m.box(-0.55, 0.45, -1.0, 0.55, 1.50, 1.0, 'paint_white', skip=('-y',), faces={'+x': 'gpu_panel', '-z': 'grille', '+z': 'grille'})
    m.box(-0.58, 1.50, -1.03, 0.58, 1.55, 1.03, 'paint_grey')                                     # roof lip
    m.cyl('x', (1.10, -0.55), 0.22, -0.66, -0.55, 10, 'chassis_black', cap_rect='tyre', caps=(True, False))   # cable reel
    m.box(-0.03, 0.30, 1.05, 0.03, 0.36, 1.85, 'steel_grey', skip=('-z',))
    m.box(-0.10, 0.28, 1.75, 0.10, 0.38, 1.90, 'steel_grey', skip=('-z',))
    m.box(-0.06, 1.55, 0.6, 0.06, 1.62, 0.72, 'lens_amber', skip=('-y',))                         # beacon


def belt_loader(m, lod):
    rise = math.degrees(math.atan2(2.4, 7.2))
    if lod == 1:
        m.box(-0.95, 0.30, -3.5, 0.95, 0.85, 3.5, 'paint_white', skip=('-y',))
        k = m.mark()
        m.box(-0.45, 0, 0, 0.45, 0.14, 7.6, 'belt', faces={'-y': 'safety_yellow'})
        m.rotate_x(k, -rise)
        m.translate(k, (0, 0.95, -3.7))
        for z in (-2.4, 2.4):
            wheel_box(m, -1.0, 1.0, 0.35, z, 0.35)
        return
    for sx in (-1, 1):
        for z in (-2.4, 2.4):
            wheel(m, sx * 0.85, 0.35, z, 0.35, 0.28, seg=6)
    m.box(-0.95, 0.30, -3.5, 0.95, 0.85, 3.5, 'paint_white', faces={'+z': 'headlights', '-y': 'chassis_black'})
    # conveyor: built flat along +Z from the rear, pitched up toward the front (+Z) end
    k = m.mark()
    m.box(-0.45, 0, 0, 0.45, 0.14, 7.6, 'safety_yellow', faces={'+y': 'belt'})
    for sx in (-1, 1):
        m.box(sx * 0.45 - (0 if sx > 0 else 0.05), 0.14, 0, sx * 0.45 + (0.05 if sx > 0 else 0), 0.36, 7.6, 'safety_yellow', skip=('-y',))
    m.rotate_x(k, -rise)
    m.translate(k, (0, 0.95, -3.7))
    # A-frame lift struts from the chassis to the belt underside
    for z0, h in ((0.6, 1.25), (2.6, 1.9)):
        m.box(-0.35, 0.85, z0 - 0.06, 0.35, 0.85 + h, z0 + 0.06, 'steel_grey', skip=('-y',))
    # driver station (left rear), open canopy
    m.box(-0.90, 0.85, -3.3, -0.30, 1.35, -2.6, 'chassis_black', skip=('-y',))
    for z in (-3.35, -2.25):
        m.box(-0.92, 0.85, z - 0.03, -0.86, 2.2, z + 0.03, 'steel_grey', skip=('-y',))
    m.box(-0.95, 2.2, -3.45, -0.25, 2.26, -2.15, 'paint_white')
    m.box(-0.62, 2.26, -2.9, -0.52, 2.33, -2.8, 'lens_amber', skip=('-y',))                     # beacon


def catering_truck(m, lod):
    if lod == 1:
        m.box(-1.15, 0.55, 2.0, 1.15, 2.6, 3.7, 'paint_white', skip=('-y',), faces={'+z': 'windscreen'})
        m.box(-1.2, 1.15, -3.4, 1.2, 3.8, 1.9, 'catering_body', skip=('-y',), faces={'+y': 'paint_white'})
        for z in (-2.2, 2.7):
            wheel_box(m, -1.15, 1.15, 0.48, z, 0.48)
        return
    for sx in (-1, 1):
        for z in (-2.2, 2.7):
            wheel(m, sx * 0.98, 0.48, z, 0.48, 0.32, seg=8)
    m.box(-0.55, 0.40, -3.6, 0.55, 0.85, 3.4, 'chassis_black')
    # cab: lower body + glazed upper
    m.box(-1.15, 0.55, 2.0, 1.15, 1.55, 3.7, 'paint_white', faces={'+z': 'headlights'})
    m.box(-1.15, 1.55, 2.0, 1.15, 2.6, 3.62, 'cab_window', faces={'+z': 'windscreen', '+y': 'paint_white', '-z': 'paint_white'})
    m.box(-0.10, 2.6, 2.7, 0.10, 2.68, 2.9, 'lens_amber', skip=('-y',))
    # scissor lift (lowered) between chassis and body
    m.quad((0.9, 0.85, 1.6), (0.9, 0.85, -3.0), (0.9, 1.15, -3.0), (0.9, 1.15, 1.6), 'scissor')
    m.quad((-0.9, 0.85, -3.0), (-0.9, 0.85, 1.6), (-0.9, 1.15, 1.6), (-0.9, 1.15, -3.0), 'scissor')
    # insulated body
    m.box(-1.2, 1.15, -3.4, 1.2, 3.8, 1.9, 'catering_body', faces={'+y': 'paint_white', '-y': 'chassis_black'})
    # service platform over the cab with hand rails
    m.box(-1.2, 3.7, 1.9, 1.2, 3.8, 3.0, 'paint_grey')
    for sx in (-1, 1):
        m.box(sx * 1.17 - 0.03, 3.8, 1.95, sx * 1.17 + 0.03, 4.6, 2.95, 'safety_yellow', skip=('-y',))


# ====================================================================== asset table
JB_NOTE = ("Jet bridge 2 (parts kit). Assemble in this order, each part's origin is its pivot: rotunda at the ground "
           "(yaw about +Y) -> outer tunnel at rotunda.attach.tunnel_outer_pivot (pitch about X, yaw follows the rotunda) -> "
           "inner tunnel inside the outer one along its +Z axis (see telescope) -> cab at inner.attach.cab_joint (yaw about +Y) -> "
           "bogie on the ground under inner.attach.bogie_mount, column sleeve hung from that mount.")

ASSETS = [
    # id, builder, budget_class, anchor, is_part, parent, attach, tags, notes, extra
    ("jb2_rotunda", jb_rotunda, "structure", "ground_center", False, None,
     {"tunnel_outer_pivot": [0.0, ROT_FLOOR, ROT_R], "terminal_door": [0.0, ROT_FLOOR, -ROT_R]},
     ["aeroway=jet_bridge"],
     JB_NOTE + " Rotunda: fixed column (origin = column axis on the ground, also the yaw pivot) with a rotating drum; floor bottom at %.2f m." % ROT_FLOOR,
     {"pivot": "column axis on the ground; drum yaws about +Y"}),
    ("jb2_tunnel_outer", jb_tunnel_outer, "structure", "pivot", True, "jb2_rotunda",
     {"rotunda_joint": [0.0, 0.0, 0.0], "inner_rear_retracted": [0.0, 0.12, 0.6], "inner_rear_extended": [0.0, 0.12, TUN_OUT["L"] - 1.0],
      "front": [0.0, 0.0, TUN_OUT["L"]]},
     [], "Outer tunnel segment %.1f x %.1f m section, %.1f m long. Origin = rear floor-bottom centre (pitch/yaw pivot at the rotunda). Open ends; the side texture is seamless along Z so segments can also be chained end to end (tileable)." % (TUN_OUT["w"], TUN_OUT["h"], TUN_OUT["L"]),
     {"pivot": "rear floor-bottom centre", "tileable_axis": "+Z", "segment_length_m": TUN_OUT["L"], "section_m": [TUN_OUT["w"], TUN_OUT["h"]],
      "telescope": {"inner_part": "jb2_tunnel_inner", "axis": [0, 0, 1],
                    "inner_origin_range_m": [[0.0, 0.12, 0.6], [0.0, 0.12, TUN_OUT["L"] - 1.0]],
                    "total_length_range_m": [round(0.6 + TUN_IN["L"], 2), round(TUN_OUT["L"] - 1.0 + TUN_IN["L"], 2)],
                    "note": "Place the inner tunnel's origin anywhere on this segment (outer-local coordinates) to extend/retract."}}),
    ("jb2_tunnel_inner", jb_tunnel_inner, "structure", "pivot", True, "jb2_rotunda",
     {"rear": [0.0, 0.0, 0.0], "cab_joint": [0.0, 0.0, TUN_IN["L"]], "bogie_mount": [0.0, 0.0, TUN_IN["L"] - 1.4]},
     [], "Inner (telescoping) tunnel %.2f x %.2f m section, %.1f m long, nests inside jb2_tunnel_outer. Origin = rear floor-bottom centre. bogie_mount is on the floor underside." % (TUN_IN["w"], TUN_IN["h"], TUN_IN["L"]),
     {"pivot": "rear floor-bottom centre", "tileable_axis": "+Z", "segment_length_m": TUN_IN["L"], "section_m": [TUN_IN["w"], TUN_IN["h"]]}),
    ("jb2_cab", jb_cab, "structure", "pivot", True, "jb2_rotunda",
     {"tunnel_joint": [0.0, 0.0, 0.0], "door_sill": [0.0, 0.25, 4.2]},
     [], "Aircraft-end cab with glazed room, three-hoop bellows canopy and yellow level bumper. Origin = the joint with the inner tunnel (floor-bottom centre of the cab rear); the cab yaws about +Y here. The aircraft door sill is attach.door_sill.",
     {"pivot": "rear floor-bottom centre (cab swing axis)"}),
    ("jb2_bogie", jb_bogie, "structure", "pivot", True, "jb2_rotunda",
     {"column_top": [0.0, 3.0, 0.0]},
     [], "Drive wheel bogie with the lower (inner) lift column, top at 3.0 m. Origin = ground point between the two wheels; steers about +Y; +Z = drive direction. Works with jb2_column_sleeve for tunnel underside heights 3.5-5.2 m.",
     {"pivot": "ground centre between the wheels (steering axis)", "valid_tunnel_underside_height_m": [3.5, 5.2]}),
    ("jb2_column_sleeve", jb_column_sleeve, "structure", "pivot", True, "jb2_rotunda",
     {"tunnel_mount": [0.0, 2.52, 0.0]},
     [], "Upper lift sleeve that hangs from the inner tunnel's bogie_mount. Origin = bottom of the sleeve: place it at (bogie_mount world position - [0, 2.52, 0]) so the plate meets the tunnel underside; it overlaps the bogie's lower column for tunnel underside heights 3.5-5.2 m.",
     {"pivot": "sleeve bottom centre"}),
    ("als_light_fixture", als_fixture, "prop", "ground_center", False, None,
     {"lens": [0.0, 0.51, 0.12]}, ["aeroway=navigationaid", "navigationaid=als"],
     "Generic elevated approach/runway light: base plate, frangible coupling (yellow), yoke and lamp head facing +Z. Use with data/approach_lights/*.json (one per light position; tint the lens by the light's colour).", {}),
    ("als_light_bar", als_light_bar, "prop", "ground_center", False, None,
     {"lamp_%d" % i: [x, 1.34, 0.12] for i, x in enumerate([-2.0, -1.0, 0.0, 1.0, 2.0])}, ["aeroway=navigationaid", "navigationaid=als"],
     "Generic approach light bar: frangible mast and 4.4 m cross-arm with five lamps at 1.0 m spacing facing +Z (an ICAO 4 m barrette; FAA bars use 40.5 in = 1.03 m). Lamp height 1.34 m; real heights follow the site light plane.", {}),
    ("stand_stop_board", stand_stop_board, "prop", "ground_center", False, None,
     {"face_centre": [0.0, 3.0, 0.05]}, [],
     "Generic aircraft stop board on two posts: yellow face with a black horizontal stop bar, no text or brand (overlay type labels with sign_font if needed). Face 3.2 x 1.2 m facing +Z.", {"face_size_m": [3.2, 1.2]}),
    ("stand_number_sign", stand_number_sign, "prop", "ground_center", False, None,
     {"face_front_centre": [0.0, 3.1, 0.125], "face_back_centre": [0.0, 3.1, -0.125]}, ["aeroway=parking_position"],
     "Parking stand number sign blank: 1.2 x 1.2 m box on a pole, black faces with a yellow border on both sides; draw the stand number with sign_font (location scheme).", {"face_size_m": [1.2, 1.2]}),
] + [
    ("twy_sign_%d" % n, twy_sign(n), "prop", "ground_center", False, None,
     {"panel_%d_front" % i: f["centre_m"] for i, f in enumerate(sign_faces(n)) if f["side"] == "front"} if False else
     {("panel_%d_%s" % (f["panel"], f["side"])): f["centre_m"] for f in sign_faces(n)},
     [], "Taxiway guidance sign box with %d panel(s) of %.1f x %.1f m on frangible legs; faces are blank on both sides. Compose legends from atlas/sign_font.png (mandatory/location/direction schemes) on the faces listed in sign_faces." % (n, SIGN_PW, SIGN_FH),
     {"sign_faces": sign_faces(n)}) for n in (1, 2, 3, 4)
] + [
    ("baggage_cart", baggage_cart, "prop", "ground_center", False, None, {"tow_eye": [0.0, 0.33, 2.25], "rear_hitch": [0.0, 0.33, -1.5]}, [],
     "Covered baggage cart (generic): 4 wheels, canopy, side curtains, tow bar to +Z.", {}),
    ("uld_ld3", uld_ld3, "prop", "ground_center", False, None, {}, [],
     "Generic LD3-type ULD container: base 1.562 x 1.534 m, overall width 2.007 m, height 1.63 m (Wikipedia 'Unit load device' table and text, fetched 2026-12-16); the contour knee height (0.80 m) is an unverified estimate. Door/net side faces +Z. No markings.", {}),
    ("uld_dolly", uld_dolly, "prop", "ground_center", False, None, {"deck_centre": [0.0, 0.52, 0.0], "tow_eye": [0.0, 0.31, 1.75]}, [],
     "Container dolly with roller deck (fits uld_ld3, deck top 0.52 m), side stops, 4 wheels and tow bar to +Z.", {}),
    ("chocks", chocks, "prop", "ground_center", False, None, {}, [],
     "Pair of wheel chocks joined by a rope, 1.1 m apart fore and aft of a tyre (sloped faces toward each other).", {}),
    ("cone", cone, "prop", "ground_center", False, None, {}, [], "Apron safety cone, 0.75 m, orange with two white bands.", {}),
    ("gpu", gpu, "prop", "ground_center", False, None, {"tow_eye": [0.0, 0.33, 1.85]}, [],
     "Towed ground power unit (generic): enclosure with control panel (+X) and grilles, cable reel at the rear, amber beacon.", {}),
    ("belt_loader", belt_loader, "prop", "ground_center", False, None, {}, [],
     "Belt loader (generic): chassis, conveyor pitched up toward +Z (front end about 3.3 m high), open driver station at the rear left, amber beacon.", {}),
    ("catering_truck", catering_truck, "prop", "ground_center", False, None, {"platform_front": [0.0, 3.8, 3.0]}, [],
     "Catering high-loader (generic, lowered): cab at +Z, scissor lift, insulated body and service platform with rails over the cab. Plain white, no markings.", {}),
]


def build_one(spec):
    aid, fn, cls, anchor, is_part, parent, attach, tags, notes, extra = spec
    m0, m1 = TrackMesh(), TrackMesh()
    fn(m0, 0)
    fn(m1, 1)
    offset = (0.0, 0.0, 0.0)
    if anchor == "ground_center" and not is_part and aid != "jb2_rotunda":
        offset = m0.recentre_xz()
        m1.translate((0, 0), offset)
    (x0, y0, z0), (x1, y1, z1) = m0.bounds()
    if abs(y0) > 1e-6:
        raise SystemExit("%s: LOD0 min y = %.4f, every part must rest on y = 0 at its origin" % (aid, y0))
    p0 = os.path.join(OUT, aid + "_lod0.glb")
    p1 = os.path.join(OUT, aid + "_lod1.glb")
    s0 = mesh2.write_glb(p0, m0, aid, CAT)
    s1 = mesh2.write_glb(p1, m1, aid, CAT)
    cap = 300 if cls == "prop" else 1500
    if s0["tris"] > cap or s1["tris"] > 0.25 * s0["tris"]:
        raise SystemExit("%s over budget: LOD0 %d (cap %d), LOD1 %d (cap %.1f)" % (aid, s0["tris"], cap, s1["tris"], 0.25 * s0["tris"]))
    sh = lambda p: [round(p[0] + offset[0], 3), round(p[1] + offset[1], 3), round(p[2] + offset[2], 3)]
    e = {
        "id": aid, "name": aid, "category": CAT, "type": "part" if is_part else "model",
        "budget_class": cls, "anchor": anchor, "front": "+Z", "is_part": is_part,
        "lod0": {"path": "%s/%s_lod0.glb" % (CAT, aid), "tris": s0["tris"], "bytes": s0["bytes"]},
        "lod1": {"path": "%s/%s_lod1.glb" % (CAT, aid), "tris": s1["tris"], "bytes": s1["bytes"]},
        "tris_lod0": s0["tris"], "tris_lod1": s1["tris"], "bytes": s0["bytes"] + s1["bytes"],
        "atlas": "atlas/%s.png" % CAT, "night_atlas": "atlas/%s_night.png" % CAT,
        "footprint_m": [round(x1 - x0, 3), round(z1 - z0, 3)], "height_m": round(y1 - y0, 3),
        "attach_points_m": {k: sh(v) for k, v in attach.items()},
        "parts": [], "tags": tags, "notes": notes, "alpha_mode": "OPAQUE",
        "emissive_regions": sorted(m0.used & set(EMISSIVE)), "emissive": bool(m0.used & set(EMISSIVE)),
        "section": "assets2 section 6",
    }
    if parent:
        e["parent"] = parent
    if any(offset):
        e["design_origin_m"] = sh((0, 0, 0))
    e.update(extra)
    return e


def entries():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".glb"):
            os.remove(os.path.join(OUT, f))
    out = [build_one(s) for s in ASSETS]
    byid = {e["id"]: e for e in out}
    byid["jb2_rotunda"]["parts"] = [e["id"] for e in out if e.get("parent") == "jb2_rotunda"]
    return out


if __name__ == "__main__":
    for e in entries():
        print("%-20s LOD0 %4d  LOD1 %3d  %6d B  fp %s h %.2f" % (e["id"], e["tris_lod0"], e["tris_lod1"], e["bytes"], e["footprint_m"], e["height_m"]))
