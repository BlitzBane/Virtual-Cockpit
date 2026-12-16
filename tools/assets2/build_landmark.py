#!/usr/bin/env python3
"""Section 3 (landmark kit) builder: geometry for assets/kit/landmark/*.glb and their manifest entries.

Generic landmark types that a flight view can recognise by silhouette: stadiums, bridge spans, a dam wall,
places of worship, an observation tower, port cranes and container stacks, power plant pieces, a wind turbine,
water / oil tanks and a lighthouse. None of them copies a real building. Geometry is built directly in Python
(tools/assets2/mesh2.py plus the oriented helpers below), UV-mapped into assets/kit/atlas/landmark.png and written
as strict single-primitive .glb files (Y up, +Z front, ground-centre origin, external ../atlas/landmark.png).

Moving parts are separate files whose origin is their pivot: container_crane_boom (hinge) and wind_turbine_rotor
(spin axis; see the rotor note about the ground rule). Tileable spans (both bridges, the dam wall) are checked
here: both end planes carry exactly the same vertex profile and the span length equals segment_length_m.

  python3 tools/assets2/atlas_landmark.py     # atlas first (this script reads landmark.json)
  python3 tools/assets2/build_landmark.py     # geometry + manifest entries (writes assets/kit/manifest.json)

CC0 1.0 - original work for Virtual Cockpit. Generic shapes only: no brands, logos or real buildings.
"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import mesh2  # noqa: E402
from atlas_landmark import EMISSIVE  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KIT = os.path.join(ROOT, "assets", "kit")
OUT = os.path.join(KIT, "landmark")
CAT = "landmark"
MANIFEST = os.path.join(KIT, "manifest.json")
RECTS = {k: (v["x"], v["y"], v["w"], v["h"]) for k, v in json.load(open(os.path.join(KIT, "atlas", CAT + ".json"))).items()}
MAPPING_DOC = "docs/research/osm-landmark-mapping.md"


# ------------------------------------------------------------------ vector helpers
def add(a, b): return (a[0] + b[0], a[1] + b[1], a[2] + b[2])
def sub(a, b): return (a[0] - b[0], a[1] - b[1], a[2] - b[2])
def mul(a, k): return (a[0] * k, a[1] * k, a[2] * k)
def dot(a, b): return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
def cross(a, b): return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
def length(a): return math.sqrt(dot(a, a))
def nrm(a):
    l = length(a)
    return (0.0, 0.0, 0.0) if l < 1e-12 else (a[0] / l, a[1] / l, a[2] / l)
def lerp(a, b, t): return add(a, mul(sub(b, a), t))


def newell(pts):
    n = [0.0, 0.0, 0.0]
    for i, p in enumerate(pts):
        q = pts[(i + 1) % len(pts)]
        n[0] += (p[1] - q[1]) * (p[2] + q[2])
        n[1] += (p[2] - q[2]) * (p[0] + q[0])
        n[2] += (p[0] - q[0]) * (p[1] + q[1])
    return nrm(tuple(n))


def circ(r, y, n, cx=0.0, cz=0.0, phase=0.0):
    """Closed loop, angle increasing from +X towards -Z (same sense as mesh2.cyl)."""
    return [(cx + r * math.cos(phase + 2 * math.pi * i / n), y, cz - r * math.sin(phase + 2 * math.pi * i / n)) for i in range(n)]


def ell(a, b, y, n, phase=0.0):
    return [(a * math.cos(phase + 2 * math.pi * i / n), y, -b * math.sin(phase + 2 * math.pi * i / n)) for i in range(n)]


def sq(h, y, cx=0.0, cz=0.0):
    """Square loop with half-size h (corners at +-h), same winding as circ."""
    return circ(h * math.sqrt(2), y, 4, cx, cz, math.pi / 4)


class LM(mesh2.Mesh):
    """mesh2.Mesh + region tracking (emissive_regions) + oriented helpers (faces pick their own winding)."""

    def __init__(self):
        super().__init__(RECTS)
        self.used = set()

    def uv(self, rect, s, t):
        if isinstance(rect, str):
            self.used.add(rect)
        return super().uv(rect, s, t)

    def face(self, pts, rect, want=None, sts=None):
        """Convex planar polygon (fan). want: a vector the normal should point along. Planar UVs by default."""
        pts = list(pts)
        n = newell(pts)
        if want is not None and dot(n, want) < 0:
            pts = pts[::-1]
            sts = sts[::-1] if sts else None
            n = mul(n, -1)
        if sts is None:
            if abs(n[1]) > 0.7:
                u, v = (1.0, 0.0, 0.0), (0.0, 0.0, -1.0)
            else:
                u, v = nrm(cross((0.0, 1.0, 0.0), n)), (0.0, 1.0, 0.0)
            us = [dot(p, u) for p in pts]
            vs = [dot(p, v) for p in pts]
            su, sv = max(max(us) - min(us), 1e-9), max(max(vs) - min(vs), 1e-9)
            sts = [((a - min(us)) / su, 1 - (b - min(vs)) / sv) for a, b in zip(us, vs)]
        for i in range(1, len(pts) - 1):
            self.tri(pts[0], pts[i], pts[i + 1], rect, (sts[0], sts[i], sts[i + 1]))

    def qd(self, a, b, c, d, rect, st=(0.0, 0.0, 1.0, 1.0), want=None):
        if want is not None and dot(newell([a, b, c, d]), want) < 0:
            a, b, c, d = b, a, d, c
        self.quad(a, b, c, d, rect, st)

    def bx(self, x0, y0, z0, x1, y1, z1, rect, faces=None, skip=()):
        """Axis-aligned box; faces values are a rect name or (rect, st)."""
        f = dict(faces or {})

        def R(k):
            v = f.get(k, rect)
            return (v, (0.0, 0.0, 1.0, 1.0)) if isinstance(v, str) else v
        q = {
            '+z': ((x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)),
            '-z': ((x1, y0, z0), (x0, y0, z0), (x0, y1, z0), (x1, y1, z0)),
            '+x': ((x1, y0, z1), (x1, y0, z0), (x1, y1, z0), (x1, y1, z1)),
            '-x': ((x0, y0, z0), (x0, y0, z1), (x0, y1, z1), (x0, y1, z0)),
            '+y': ((x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0)),
            '-y': ((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)),
        }
        for k, pts in q.items():
            if k not in skip:
                r, st = R(k)
                self.quad(*pts, r, st)

    def cb(self, cx, y0, cz, sx, sy, sz, rect, faces=None, skip=()):
        self.bx(cx - sx / 2, y0, cz - sz / 2, cx + sx / 2, y0 + sy, cz + sz / 2, rect, faces, skip)

    def beam(self, p0, p1, w, h, rect, caps=True):
        """Box from p0 to p1; w across (horizontal for non-vertical beams), h the other way."""
        d = nrm(sub(p1, p0))
        ref = (0.0, 1.0, 0.0) if abs(d[1]) < 0.95 else (1.0, 0.0, 0.0)
        s = nrm(cross(d, ref))
        u = cross(s, d)
        C = lambda p, i, j: add(add(p, mul(s, i * w / 2)), mul(u, j * h / 2))
        sq4 = ((-1, -1), (1, -1), (1, 1), (-1, 1))
        c0 = [C(p0, i, j) for i, j in sq4]
        c1 = [C(p1, i, j) for i, j in sq4]
        cen = mul(add(p0, p1), 0.5)
        for k in range(4):
            a, b, c, e = c0[k], c0[(k + 1) % 4], c1[(k + 1) % 4], c1[k]
            fc = mul(add(add(a, b), add(c, e)), 0.25)
            self.qd(a, b, c, e, rect, want=sub(fc, cen))
        if caps:
            self.face(c0, rect, want=mul(d, -1))
            self.face(c1, rect, want=d)

    def wall(self, p0, p1, y0, y1, rect, nsub, want, st=(0.0, 0.0, 1.0, 1.0)):
        """Vertical wall from (x,z) p0 to p1, split in nsub quads that each use the full st window."""
        for k in range(nsub):
            a, b = lerp((p0[0], 0, p0[1]), (p1[0], 0, p1[1]), k / nsub), lerp((p0[0], 0, p0[1]), (p1[0], 0, p1[1]), (k + 1) / nsub)
            self.qd((a[0], y0, a[2]), (b[0], y0, b[2]), (b[0], y1, b[2]), (a[0], y1, a[2]), rect, st, want)

    def ring(self, L0, L1, rect, orient=(1.0, 0.0), smooth=False, s_reps=1, st=(0.0, 0.0, 1.0, 1.0), centre=None):
        """Quads between two closed loops. orient = (radial, up) weights of the wanted normal direction.
        s runs along the loop (s_reps repeats of the st window), t from st[3] at L0 to st[1] at L1."""
        n = len(L0)
        if centre is None:
            cx, cz = sum(p[0] for p in L0) / n, sum(p[2] for p in L0) / n
        else:
            cx, cz = centre
        rad = lambda p: nrm((p[0] - cx, 0.0, p[2] - cz))
        k = max(1, n // s_reps)
        s0w, t0w, s1w, t1w = st
        for i in range(n):
            j = (i + 1) % n
            a, b, c, d = L0[i], L0[j], L1[j], L1[i]
            q = mul(add(add(a, b), add(c, d)), 0.25)
            want = add(mul(rad(q), orient[0]), (0.0, orient[1], 0.0))
            nq = newell([a, b, c, d])
            ii = i % k
            sa, sb = s0w + (s1w - s0w) * ii / k, s0w + (s1w - s0w) * (ii + 1) / k
            cs = [(a, sa, t1w), (b, sb, t1w), (c, sb, t0w), (d, sa, t0w)]
            if dot(nq, want) < 0:
                cs = [cs[1], cs[0], cs[3], cs[2]]
                nq = mul(nq, -1)
            rq = rad(q)
            nr, ny = dot(nq, rq), nq[1]
            ids = []
            for p, s, t in cs:
                if smooth:
                    rp = rad(p)
                    nv = nrm(add(mul(rp, nr), (0.0, ny, 0.0))) if length(rp) > 0 else nq
                    if length(nv) == 0:
                        nv = nq
                else:
                    nv = nq
                ids.append((p, nv, self.uv(rect, s, t)))
            for tri in ((0, 1, 2), (0, 2, 3)):
                P = [ids[x][0] for x in tri]
                if length(cross(sub(P[1], P[0]), sub(P[2], P[0]))) > 1e-9:
                    self.I += [self._v(*ids[x]) for x in tri]

    def lathe(self, prof, n, rect, orient=1.0, smooth=True, s_reps=1, st=(0.0, 0.0, 1.0, 1.0), cx=0.0, cz=0.0, phase=0.0):
        """Surface of revolution about a vertical axis. prof: [(r, y), ...]; orient=+1 normals face (dy, -dr)."""
        cum = [0.0]
        for (r0, y0), (r1, y1) in zip(prof, prof[1:]):
            cum.append(cum[-1] + math.hypot(r1 - r0, y1 - y0))
        L = cum[-1]
        tt = lambda k: st[3] - (st[3] - st[1]) * cum[k] / L
        for i, ((r0, y0), (r1, y1)) in enumerate(zip(prof, prof[1:])):
            dr, dy = r1 - r0, y1 - y0
            self.ring(circ(r0, y0, n, cx, cz, phase), circ(r1, y1, n, cx, cz, phase), rect,
                      (dy * orient, -dr * orient), smooth, s_reps, (st[0], tt(i + 1), st[2], tt(i)), (cx, cz))


# ------------------------------------------------------------------ assets
def stadium_small(m, lod):
    n, rep = (40, 20) if lod == 0 else (8, 4)
    A, B, H = 88.0, 66.0, 16.0
    m.ring(ell(A, B, 0, n), ell(A, B, H, n), 'stadium_facade', (1, 0), True, rep)
    if lod == 0:
        m.ring(ell(A, B, H, n), ell(84, 62, H, n), 'concrete', (0, 1), False, rep)
        m.ring(ell(66, 46, 3, n), ell(84, 62, H, n), 'stadium_seats', (-1, 1.5), False, rep)
        m.ring(ell(66, 46, 0, n), ell(66, 46, 3, n), 'concrete_dark', (-1, 0), False, rep)
        m.face(ell(66, 46, 0.05, n), 'surround', (0, 1, 0))
        m.qd((-45, 0.1, 28), (45, 0.1, 28), (45, 0.1, -28), (-45, 0.1, -28), 'pitch', want=(0, 1, 0))
        for sx in (-1, 1):
            for sz in (-1, 1):
                x, z = 80.0 * sx, 62.0 * sz
                m.beam((x, 0, z), (x, 34, z), 1.2, 1.2, 'steel_grey')
                toc = nrm((-x, 0, -z))
                side = (toc[2], 0, -toc[0])
                top = (x + toc[0] * 0.8, 35.0, z + toc[2] * 0.8)
                m.beam(add(top, mul(side, -3)), add(top, mul(side, 3)), 1.0, 3.0, 'floodlight')
    else:
        m.ring(ell(66, 46, 3, n), ell(A, B, H, n), 'stadium_seats', (-1, 1.5), False, rep)
        m.face(ell(66, 46, 3, n), 'pitch', (0, 1, 0))


def stadium_large(m, lod):
    n, rep = (36, 18) if lod == 0 else (10, 5)
    m.ring(ell(130, 100, 0, n), ell(130, 100, 38, n), 'stadium_facade', (1, 0), True, rep)
    m.ring(ell(130, 100, 38, n), ell(96, 70, 40, n), 'roof_membrane', (0, 1), False, rep)
    m.ring(ell(96, 70, 39, n), ell(96, 70, 40, n), 'concrete', (-1, 0), False, rep)
    if lod == 0:
        m.ring(ell(96, 70, 39, n), ell(124, 94, 37, n), 'roof_under', (0, -1), False, rep)
        m.ring(ell(124, 94, 35.5, n), ell(124, 94, 37, n), 'concrete_dark', (-1, 0), False, rep)
        m.ring(ell(122, 92, 35.5, n), ell(124, 94, 35.5, n), 'concrete', (0, 1), False, rep)
        m.ring(ell(100, 74, 19, n), ell(122, 92, 35.5, n), 'stadium_seats', (-1, 1.5), False, rep)
        m.ring(ell(98, 72, 19, n), ell(100, 74, 19, n), 'concrete', (0, 1), False, rep)
        m.ring(ell(98, 72, 16, n), ell(98, 72, 19, n), 'concrete_dark', (-1, 0), False, rep)
        m.ring(ell(72, 50, 2, n), ell(98, 72, 16, n), 'stadium_seats', (-1, 1.5), False, rep)
        m.ring(ell(72, 50, 0, n), ell(72, 50, 2, n), 'concrete_dark', (-1, 0), False, rep)
        m.face(ell(72, 50, 0.05, n), 'surround', (0, 1, 0))
        m.qd((-52.5, 0.1, 34), (52.5, 0.1, 34), (52.5, 0.1, -34), (-52.5, 0.1, -34), 'pitch', want=(0, 1, 0))
        for k in range(8):
            g = math.radians(22.5 + 45 * k)
            p = (97.5 * math.cos(g), 40.0, -71.5 * math.sin(g))
            tan = nrm((-97.5 * math.sin(g), 0, -71.5 * math.cos(g)))
            m.beam(add(p, mul(tan, -4)), add(p, mul(tan, 4)), 1.2, 1.5, 'floodlight')
    else:
        m.ring(ell(72, 50, 2, n), ell(96, 70, 39, n), 'stadium_seats', (-1, 1.5), False, rep)
        m.face(ell(72, 50, 2, n), 'pitch', (0, 1, 0))


CS_L, CS_DT, CS_DB, CS_W = 120.0, 30.0, 27.0, 13.0


def leg_x(y):
    return 18.0 - 3.5 * y / 95.0


def bridge_cable_stay_span(m, lod):
    h = CS_L / 2
    if lod == 0:
        for k in range(6):
            z0, z1 = -h + 20 * k, -h + 20 * (k + 1)
            m.qd((-12.6, CS_DT, z1), (12.6, CS_DT, z1), (12.6, CS_DT, z0), (-12.6, CS_DT, z0), 'asphalt_deck', want=(0, 1, 0))
            for sx in (-1, 1):
                m.wall((sx * CS_W, z0), (sx * CS_W, z1), CS_DB, CS_DT + 1, 'girder_side', 1, (sx, 0, 0))
                m.wall((sx * 12.6, z0), (sx * 12.6, z1), CS_DT, CS_DT + 1, 'parapet', 1, (-sx, 0, 0))
            m.qd((-CS_W, CS_DB, z0), (CS_W, CS_DB, z0), (CS_W, CS_DB, z1), (-CS_W, CS_DB, z1), 'concrete_dark', want=(0, -1, 0))
        for sx in (-1, 1):
            m.qd((sx * 12.6, CS_DT + 1, h), (sx * CS_W, CS_DT + 1, h), (sx * CS_W, CS_DT + 1, -h), (sx * 12.6, CS_DT + 1, -h), 'concrete', want=(0, 1, 0))
        for sz in (-1, 1):
            z = sz * h
            m.face([(-CS_W, CS_DB, z), (CS_W, CS_DB, z), (CS_W, CS_DT, z), (-CS_W, CS_DT, z)], 'concrete_dark', (0, 0, sz))
            for sx in (-1, 1):
                m.face([(sx * 12.6, CS_DT, z), (sx * CS_W, CS_DT, z), (sx * CS_W, CS_DT + 1, z), (sx * 12.6, CS_DT + 1, z)], 'concrete', (0, 0, sz))
        m.bx(-22, 0, -4, 22, 3, 4, 'concrete_dark', skip=('-y',))
        for sx in (-1, 1):
            m.beam((sx * leg_x(2), 2, 0), (sx * leg_x(95), 95, 0), 4.0, 3.0, 'pylon')
            m.cb(sx * leg_x(95), 95.0, 0, 1.2, 1.2, 1.2, 'aviation_red', skip=('-y',))
        m.beam((-leg_x(25.5), 25.5, 0), (leg_x(25.5), 25.5, 0), 5.0, 3.0, 'pylon')
        m.beam((-leg_x(86), 86, 0), (leg_x(86), 86, 0), 3.0, 4.0, 'pylon')
        for sx in (-1, 1):
            for sz in (-1, 1):
                for i in range(6):
                    ya = 62.0 + i * 5.5
                    a = (sx * (leg_x(ya) - 1.6), ya, sz * 2.0)
                    b = (sx * 12.8, CS_DT + 0.9, sz * (12.0 + i * 9.0))
                    m.beam(a, b, 0.35, 0.35, 'cable', caps=False)
    else:
        m.bx(-CS_W, CS_DB, -h, CS_W, CS_DT + 1, h, 'girder_side', faces={'+y': 'asphalt_deck', '-y': 'concrete_dark',
                                                                          '+z': 'concrete_dark', '-z': 'concrete_dark'}, skip=('+x', '-x'))
        for sx in (-1, 1):
            m.wall((sx * CS_W, -h), (sx * CS_W, h), CS_DB, CS_DT + 1, 'girder_side', 1, (sx, 0, 0))
        m.bx(-22, 0, -4, 22, 3, 4, 'concrete_dark', skip=('-y',))
        for sx in (-1, 1):
            m.beam((sx * leg_x(2), 2, 0), (sx * leg_x(95), 95, 0), 4.0, 3.0, 'pylon')
            for sz in (-1, 1):
                top = (sx * (leg_x(90) - 1.6), 90.0, sz * 2.0)
                lo, hi = (sx * 12.8, CS_DT + 0.9, sz * 12.0), (sx * 12.8, CS_DT + 0.9, sz * 57.0)
                for sg in (1, -1):   # two sides 4 cm apart, not coplanar
                    o = (0.02 * sg, 0, 0)
                    m.face([add(top, o), add(lo, o), add(hi, o)], 'cable', (sg, 0, 0))
        m.beam((-leg_x(86), 86, 0), (leg_x(86), 86, 0), 3.0, 4.0, 'pylon', caps=False)


TR_L, TR_DT = 60.0, 12.0


def bridge_truss_span(m, lod):
    h = TR_L / 2
    nsub = 3 if lod == 0 else 1
    for k in range(nsub):
        z0, z1 = -h + TR_L * k / nsub, -h + TR_L * (k + 1) / nsub
        m.qd((-5, TR_DT, z1), (5, TR_DT, z1), (5, TR_DT, z0), (-5, TR_DT, z0), 'asphalt_deck', want=(0, 1, 0))
        for sx in (-1, 1):
            m.wall((sx * 5, z0), (sx * 5, z1), 11.2, TR_DT, 'girder_side', 1, (sx, 0, 0), (0, 0.2, 1, 0.9))
    m.qd((-5, 11.2, -h), (5, 11.2, -h), (5, 11.2, h), (-5, 11.2, h), 'concrete_dark', want=(0, -1, 0))
    for sz in (-1, 1):
        m.face([(-5, 11.2, sz * h), (5, 11.2, sz * h), (5, TR_DT, sz * h), (-5, TR_DT, sz * h)], 'concrete_dark', (0, 0, sz))
        m.bx(-6, 0, 28.5 if sz > 0 else -h, 6, 11.2, h if sz > 0 else -28.5, 'concrete', skip=('-y',))
    if lod == 0:
        for sx in (-1, 1):
            x = sx * 5.5
            m.beam((x, 12, -h), (x, 12, h), 0.6, 0.8, 'steel_truss')
            m.beam((x, 20, -25), (x, 20, 25), 0.6, 0.8, 'steel_truss')
            for zb in range(-30, 31, 10):
                for zt in (zb - 5, zb + 5):
                    if -25 <= zt <= 25:
                        z0 = zb * 0.99 if abs(zb) == 30 else zb
                        m.beam((x, 12, z0), (x, 20, zt), 0.5, 0.5, 'steel_truss', caps=False)
        for zt in range(-25, 26, 10):
            m.beam((-5.5, 20, zt), (5.5, 20, zt), 0.4, 0.5, 'steel_truss', caps=False)
        for zt in (-15, -5, 5, 15):
            m.cb(0, 19.35, zt, 0.6, 0.4, 0.6, 'lamp_warm')
    else:
        for sx in (-1, 1):
            x = sx * 5.5
            m.beam((x, 20, -25), (x, 20, 25), 0.6, 0.8, 'steel_truss', caps=False)
            m.beam((x, 12, -29.7), (x, 20, -25), 0.5, 0.5, 'steel_truss', caps=False)
            m.beam((x, 12, 29.7), (x, 20, 25), 0.5, 0.5, 'steel_truss', caps=False)


DAM_L, DAM_H = 40.0, 45.0
DAM_SEC = ((-19.0, 0.0), (19.0, 0.0), (-9.0, DAM_H), (-19.0, DAM_H))   # (z, y): upstream heel, toe, crest front, crest back


def dam_wall_segment(m, lod):
    h = DAM_L / 2
    (zA, _), (zB, _), (zC, _), (zD, _) = DAM_SEC
    xs = (-h, 0.0, h) if lod == 0 else (-h, h)
    ts = (0.0, 0.5, 1.0) if lod == 0 else (0.0, 1.0)
    for x0, x1 in zip(xs, xs[1:]):
        for t0, t1 in zip(ts, ts[1:]):
            p0 = lerp((0, 0, zB), (0, DAM_H, zC), t0)
            p1 = lerp((0, 0, zB), (0, DAM_H, zC), t1)
            m.qd((x0, p0[1], p0[2]), (x1, p0[1], p0[2]), (x1, p1[1], p1[2]), (x0, p1[1], p1[2]), 'dam_face', want=(0, 0.5, 1))
            m.qd((x1, DAM_H * t0, zA), (x0, DAM_H * t0, zA), (x0, DAM_H * t1, zA), (x1, DAM_H * t1, zA), 'dam_face', want=(0, 0, -1))
        m.qd((x0, DAM_H, zC), (x0, DAM_H, zD), (x1, DAM_H, zD), (x1, DAM_H, zC), 'dam_crest', want=(0, 1, 0))
    for sx in (-1, 1):
        m.face([(sx * h, 0, zA), (sx * h, 0, zB), (sx * h, DAM_H, zC), (sx * h, DAM_H, zD)], 'concrete', (sx, 0, 0))
    if lod == 0:
        m.bx(-h, DAM_H, zD, h, DAM_H + 1.2, zD + 0.6, 'parapet', skip=('-y',))
        m.bx(-h, DAM_H, zC - 0.6, h, DAM_H + 1.2, zC, 'parapet', skip=('-y',))
        for sx in (-1, 1):
            m.beam((sx * 10, DAM_H + 1.2, zC - 0.3), (sx * 10, DAM_H + 7, zC - 0.3), 0.25, 0.25, 'steel_grey')
            m.cb(sx * 10, DAM_H + 6.6, zC - 1.0, 0.5, 0.4, 1.4, 'lamp_warm')


def worship_dome(m, lod):
    m.bx(-16, 0, -16, 16, 14, 16, 'worship_wall', faces={'+y': 'concrete'}, skip=('-y',))
    if lod == 0:
        m.lathe([(9, 14), (9, 20)], 20, 'worship_wall', s_reps=4)
        m.lathe([(9, 20), (10, 20)], 20, 'concrete', smooth=False, s_reps=4)
        prof = [(10 * math.cos(math.radians(a)), 20 + 10 * math.sin(math.radians(a))) for a in (0, 20, 40, 60, 75)] + [(0, 30)]
        m.lathe(prof, 20, 'dome_metal', s_reps=4)
        m.beam((0, 29.8, 0), (0, 34, 0), 0.5, 0.5, 'dome_metal')
        for sx in (-1, 1):
            for sz in (-1, 1):
                cx, cz = sx * 16.0, sz * 16.0
                m.lathe([(1.8, 0), (1.8, 18)], 8, 'stone_plain', cx=cx, cz=cz, s_reps=2)
                m.lathe([(1.8, 18), (2.6, 18), (2.6, 19), (1.6, 19)], 8, 'concrete', smooth=False, cx=cx, cz=cz)
                m.lathe([(1.6, 19), (1.6, 22)], 8, 'stone_plain', cx=cx, cz=cz)
                m.lathe([(1.6, 22), (0, 26)], 8, 'dome_metal', cx=cx, cz=cz)
        m.bx(-13, 0, 16, 13, 1, 24, 'concrete', skip=('-y', '-z'))
        for x in (-10, -6, -2, 2, 6, 10):
            m.lathe([(0.8, 1), (0.8, 10)], 6, 'stone_plain', cx=x, cz=21.5)
        m.bx(-12, 10, 16, 12, 11.5, 22.5, 'concrete', skip=('-z',))
        m.face([(-12, 11.5, 22.5), (12, 11.5, 22.5), (0, 15, 22.5)], 'stone_plain', (0, 0, 1))
        m.qd((-12.4, 11.5, 22.6), (-12.4, 11.5, 16), (0, 15.1, 16), (0, 15.1, 22.6), 'roof_slate', want=(-1, 1, 0))
        m.qd((12.4, 11.5, 16), (12.4, 11.5, 22.6), (0, 15.1, 22.6), (0, 15.1, 16), 'roof_slate', want=(1, 1, 0))
    else:
        m.lathe([(9.5, 14), (9.5, 20)], 8, 'worship_wall', s_reps=4)
        m.lathe([(9.5, 20), (7, 27), (0, 30)], 8, 'dome_metal', s_reps=4)
        for sx in (-1, 1):
            for sz in (-1, 1):
                m.beam((sx * 16, 0, sz * 16), (sx * 16, 24, sz * 16), 3.0, 3.0, 'stone_plain')
        m.bx(-12, 0, 16, 12, 11.5, 22.5, 'stone_plain', skip=('-y', '-z'))


def worship_spire(m, lod):
    if lod == 0:
        for sx in (-1, 1):
            m.wall((sx * 8, -24), (sx * 8, 16), 0, 12, 'worship_wall', 2, (sx, 0, 0))
        m.wall((-8, -24), (8, -24), 0, 12, 'worship_wall', 1, (0, 0, -1))
        for z in (-24, 16):
            m.face([(-8, 12, z), (8, 12, z), (0, 22, z)], 'stone_plain', (0, 0, 1 if z > 0 else -1))
        m.qd((-8.6, 11.6, 16.6), (-8.6, 11.6, -24.6), (0, 22.1, -24.6), (0, 22.1, 16.6), 'roof_slate', want=(-1, 1, 0))
        m.qd((8.6, 11.6, -24.6), (8.6, 11.6, 16.6), (0, 22.1, 16.6), (0, 22.1, -24.6), 'roof_slate', want=(1, 1, 0))
        for sx in (-1, 1):
            for z in (-20, -12, -4, 4, 12):
                if sx > 0:
                    m.bx(8, 0, z - 0.6, 9.2, 9, z + 0.6, 'stone_plain', skip=('-y', '-x'))
                else:
                    m.bx(-9.2, 0, z - 0.6, -8, 9, z + 0.6, 'stone_plain', skip=('-y', '+x'))
        m.bx(-5, 0, 16, 5, 20, 26, 'stone_plain', skip=('-y', '+y'))
        m.bx(-5, 20, 16, 5, 30, 26, 'worship_wall', faces={'+y': 'stone_plain'}, skip=('-y',))
        m.qd((-1.5, 0, 26.02), (1.5, 0, 26.02), (1.5, 5, 26.02), (-1.5, 5, 26.02), 'door_dark', want=(0, 0, 1))
        for y in (19.6, 29.6):
            m.bx(-5.4, y, 15.6, 5.4, y + 0.8, 26.4, 'stone_plain')
        m.lathe([(5.2, 30.4), (0, 58)], 8, 'roof_slate', smooth=False, cz=21.0, phase=math.pi / 8)
        for sx in (-1, 1):
            for sz in (-1, 1):
                cx, cz = sx * 4.4, 21.0 + sz * 4.4
                m.beam((cx, 30.4, cz), (cx, 33, cz), 0.8, 0.8, 'stone_plain')
                m.lathe([(0.6, 33), (0, 36)], 4, 'roof_slate', smooth=False, cx=cx, cz=cz, phase=math.pi / 4)
    else:
        m.bx(-8, 0, -24, 8, 12, 16, 'worship_wall', skip=('-y', '+y'))
        for z in (-24, 16):
            m.face([(-8, 12, z), (8, 12, z), (0, 22, z)], 'stone_plain', (0, 0, 1 if z > 0 else -1))
        m.qd((-8, 12, 16), (-8, 12, -24), (0, 22, -24), (0, 22, 16), 'roof_slate', want=(-1, 1, 0))
        m.qd((8, 12, -24), (8, 12, 16), (0, 22, 16), (0, 22, -24), 'roof_slate', want=(1, 1, 0))
        m.bx(-5, 0, 16, 5, 30, 26, 'stone_plain', skip=('-y',))
        m.lathe([(5.0, 30), (0, 58)], 4, 'roof_slate', smooth=False, cz=21.0, phase=math.pi / 4)


def _tiers():
    out, yb = [], 2.0
    for i in range(5):
        w, h = 10.0 - 1.5 * i, 5.0 - 0.5 * i
        e = w + 3.2 - 0.25 * i
        wn = w - 1.5 if i < 4 else 1.0
        out.append((w, h, e, wn, yb))
        yb += h + 2.6
    return out, yb


def worship_tiered_roof(m, lod):
    tiers, ytop = _tiers()
    m.bx(-15, 0, -15, 15, 2, 15, 'stone_plain', skip=('-y',))
    if lod == 0:
        m.bx(-4, 0, 15, 4, 1.6, 20, 'stone_plain', skip=('-y', '-z'))
        for i, (w, h, e, wn, yb) in enumerate(tiers):
            yw = yb + h
            m.ring(sq(w, yb), sq(w, yw), 'temple_wall', (1, 0), False, 4)
            m.ring(sq(w, yw), sq(e, yw - 0.7), 'concrete_dark', (0, -1), False, 4)
            m.ring(sq(e, yw - 0.7), sq(e, yw - 0.2), 'roof_tile_dark', (1, 0), False, 4)
            m.ring(sq(e, yw - 0.2), sq(e - 1.6, yw + 0.9), 'roof_tile_dark', (1, 1), False, 4)
            m.ring(sq(e - 1.6, yw + 0.9), sq(wn, yw + 2.6), 'roof_tile_dark', (1, 1), False, 4)
        w0, h0, e0, _, yb0 = tiers[0]
        for sx in (-1, 1):
            for sz in (-1, 1):
                m.cb(sx * (e0 - 0.4), yb0 + h0 - 1.9, sz * (e0 - 0.4), 0.6, 1.0, 0.6, 'lamp_warm')
        for k in range(12):
            per = 4 * 25.0
            d = per * k / 12
            side, f = int(d // 25), (d % 25) - 12.5
            x, z = [(f, 12.5), (12.5, -f), (-f, -12.5), (-12.5, f)][side]
            m.beam((x, 2, z), (x, yb0 + h0 - 0.7, z), 0.6, 0.6, 'temple_wall', caps=False)
        m.lathe([(0.9, ytop), (1.4, ytop + 1.2), (0.6, ytop + 2.4), (1.0, ytop + 3.2), (0, ytop + 7)], 8, 'dome_metal')
    else:
        w0, h0, e0, _, yb0 = tiers[0]
        m.ring(sq(w0, yb0), sq(w0, yb0 + h0), 'temple_wall', (1, 0), False, 4)
        for i, (w, h, e, wn, yb) in enumerate(tiers):
            yw = yb + h
            m.ring(sq(e, yw), sq(wn, yw + 2.6), 'roof_tile_dark', (1, 1), False, 4)
            if i < 4:
                w2, h2, e2, _, yb2 = tiers[i + 1]
                m.ring(sq(w2, yb2), sq(e2, yb2 + h2), 'temple_wall', (1, -0.3), False, 4)
        m.lathe([(1.0, ytop), (0, ytop + 7)], 4, 'dome_metal', smooth=False, phase=math.pi / 4)


def monument_tower(m, lod):
    m.bx(-15, 0, -15, 15, 4, 15, 'concrete', skip=('-y',))
    if lod == 0:
        m.lathe([(7, 4), (5.5, 70), (4, 138)], 24, 'tower_shaft', s_reps=4)
        m.lathe([(4, 138), (9, 142)], 24, 'concrete', s_reps=4)
        m.lathe([(9, 142), (9.5, 150)], 24, 'pod_glass', s_reps=6)
        m.lathe([(9.5, 150), (8, 153)], 24, 'concrete', s_reps=4)
        m.lathe([(8, 153), (3, 154.5)], 24, 'roof_metal', s_reps=4)
        m.lathe([(3, 154.5), (3, 160), (1.2, 160)], 12, 'concrete', s_reps=2)
        m.lathe([(1.2, 160), (0, 205)], 8, 'antenna_bands', smooth=True)
        m.cb(0, 204.6, 0, 0.8, 0.8, 0.8, 'aviation_red', skip=('-y',))
        for g in range(4):
            a = math.pi / 2 * g
            c, s = math.cos(a), -math.sin(a)
            m.cb(6 * c, 153.4, 6 * s, 1.0, 1.0, 1.0, 'aviation_red', skip=('-y',))
            m.cb(5.8 * c, 70, 5.8 * s, 1.0, 1.0, 1.0, 'aviation_red')
    else:
        m.lathe([(7, 4), (4, 138)], 6, 'tower_shaft', s_reps=2)
        m.lathe([(4, 138), (9, 142)], 6, 'concrete', smooth=False)
        m.lathe([(9, 142), (9.5, 150)], 6, 'pod_glass', smooth=False, s_reps=6)
        m.lathe([(9.5, 150), (8, 153), (0, 154.5)], 6, 'roof_metal', smooth=False)
        m.lathe([(1.2, 154.5), (0, 205)], 4, 'antenna_bands', smooth=False)


BOOM_HINGE = (0.0, 48.0, 15.0)


def container_crane(m, lod):
    caps = lod == 0
    for sx in (-1, 1):
        for sz in (-1, 1):
            m.beam((sx * 9, 2, sz * 15), (sx * 9, 50, sz * 15), 1.8, 1.8, 'crane_paint', caps)
        m.beam((sx * 7, 49, -40), (sx * 7, 49, 15), 1.4, 2.0, 'crane_paint', caps)
    m.bx(-6.5, 50, -39, 6.5, 56, -27, 'machinery_house', faces={'+y': 'roof_metal'}, skip=('-y',) if lod else ())
    for sx in (-1, 1):
        m.beam((sx * 7.5, 50, 13), (sx * 4.5, 80, 6), 1.4, 1.4, 'crane_paint', False)
    if lod == 0:
        for sx in (-1, 1):
            m.beam((sx * 9, 12, -15), (sx * 9, 12, 15), 1.4, 2.0, 'crane_paint', False)
            m.beam((sx * 7.5, 50, -13), (sx * 4.5, 80, 6), 1.4, 1.4, 'crane_paint', False)
            m.beam((sx * 4.5, 80, 6), (sx * 7, 50.5, -39), 0.8, 0.8, 'crane_paint', False)
            m.beam((sx * 9, 14, -15), (sx * 9, 44, 15), 0.8, 0.8, 'crane_paint', False)
            for sz in (-1, 1):
                x, z = sx * 9, sz * 15
                m.bx(x - 1.5, 0, z - 4, x + 1.5, 2.5, z + 4, 'crane_paint', faces={'+z': 'hazard', '-z': 'hazard'}, skip=('-y',))
        for sz in (-1, 1):
            m.beam((-9, 47, sz * 15), (9, 47, sz * 15), 1.8, 2.0, 'crane_paint')
        for z in (-38, -20, 0, 14):
            m.beam((-7, 49, z), (7, 49, z), 0.8, 1.0, 'crane_paint', False)
        m.beam((-9, 14, -15), (9, 44, -15), 0.8, 0.8, 'crane_paint', False)
        m.beam((9, 14, -15), (-9, 44, -15), 0.8, 0.8, 'crane_paint', False)
        m.beam((-5.2, 80, 6), (5.2, 80, 6), 1.6, 1.6, 'crane_paint')
        m.cb(0, 80.8, 6, 1.0, 1.0, 1.0, 'aviation_red', skip=('-y',))


def container_crane_boom(m, lod):
    for sx in (-1, 1):
        m.beam((sx * 7, 1, 0), (sx * 7, 1, 55), 1.4, 2.0, 'crane_paint', lod == 0)
    m.bx(-6.2, 2, 18, 6.2, 4.6, 25, 'crane_paint', faces={'+z': 'hazard', '-z': 'hazard'})
    if lod == 0:
        for z in (8, 18, 28, 38, 48):
            m.beam((-7, 1, z), (7, 1, z), 0.8, 1.0, 'crane_paint', False)
        for sx in (-1, 1):
            m.beam((sx * 7, 2, 1), (sx * 7, 9, 1), 0.8, 0.8, 'crane_paint')
            m.beam((sx * 7, 9, 1), (sx * 7, 2, 50), 0.6, 0.6, 'crane_paint', False)
        m.bx(2, 4.6, 19, 6, 7.6, 23, 'machinery_house', faces={'+y': 'roof_metal'})
        m.cb(0, 1.5, 48, 1.0, 1.0, 1.0, 'aviation_red', skip=('-y',))


CONT_ROWS = ((3, 0), (4, 2), (5, 3), (4, 1), (2, 4), (5, 0), (3, 3), (4, 2))   # (tiers, texture row offset) per row
CONT_L, CONT_W, CONT_H, CONT_PITCH = 12.19 * 3, 2.44, 2.59, 2.74


def container_stack(m, lod):
    hx = CONT_L / 2
    if lod == 0:
        for k, (tiers, r0) in enumerate(CONT_ROWS):
            zc = (k - 3.5) * CONT_PITCH
            side = ('containers_side', (0.0, r0 / 8, 0.75, (r0 + tiers) / 8))
            end = ('containers_end', (0.0, r0 / 8, 1.0, (r0 + tiers) / 8))
            m.bx(-hx, 0, zc - CONT_W / 2, hx, tiers * CONT_H, zc + CONT_W / 2, 'containers_top',
                 faces={'+z': side, '-z': side, '+x': end, '-x': end}, skip=('-y',))
    else:
        for half in (0, 1):
            rows = CONT_ROWS[half * 4:(half + 1) * 4]
            tiers = round(sum(t for t, _ in rows) / 4)
            z0 = (half * 4 - 3.5) * CONT_PITCH - CONT_W / 2
            z1 = (half * 4 + 3 - 3.5) * CONT_PITCH + CONT_W / 2
            side = ('containers_side', (0.0, 0.0, 0.75, tiers / 8))
            end = ('containers_end', (0.0, 0.0, 1.0, tiers / 8))
            m.bx(-hx, 0, z0, hx, tiers * CONT_H, z1, 'containers_top', faces={'+z': side, '-z': side, '+x': end, '-x': end}, skip=('-y',))


def power_plant_hall(m, lod):
    if lod == 0:
        m.wall((-35, 30), (35, 30), 0, 28, 'cladding', 2, (0, 0, 1))
        m.wall((35, 0), (-35, 0), 0, 28, 'cladding', 2, (0, 0, -1))
        m.wall((35, 30), (35, 0), 0, 28, 'cladding', 1, (1, 0, 0))
        m.wall((-35, 0), (-35, 30), 0, 28, 'cladding', 1, (-1, 0, 0))
        for sx in (-1, 1):
            m.face([(sx * 35, 28, 0), (sx * 35, 28, 30), (sx * 35, 33, 15)], 'cladding', (sx, 0, 0), sts=((0, 0.1), (1, 0.1), (0.5, 0.01)))
        ye = 28.0 - 0.6 / 3.0          # roof plane (slope 5 / 15) passes exactly over the wall tops
        for sz, z0 in ((1, 30.6), (-1, -0.6)):
            m.qd((-35.5, ye, z0), (35.5, ye, z0), (35.5, 33, 15), (-35.5, 33, 15), 'roof_metal', want=(0, 1, sz))
            m.qd((-35.5, ye - 0.15, z0), (35.5, ye - 0.15, z0), (35.5, 32.85, 15), (-35.5, 32.85, 15), 'concrete_dark', want=(0, -1, -sz * 0.1))
            m.qd((-35.5, ye - 0.15, z0), (35.5, ye - 0.15, z0), (35.5, ye, z0), (-35.5, ye, z0), 'steel_grey', want=(0, 0, sz))
        for sx in (-1, 1):
            for z0 in (30.6, -0.6):
                m.qd((sx * 35.5, ye - 0.15, z0), (sx * 35.5, 32.85, 15), (sx * 35.5, 33, 15), (sx * 35.5, ye, z0), 'steel_grey', want=(sx, 0, 0))
        m.qd((-6, 0, 30.02), (6, 0, 30.02), (6, 12, 30.02), (-6, 12, 30.02), 'door_dark', want=(0, 0, 1))
        m.bx(-30, 0, -32, 0, 48, 0, 'cladding', faces={'+y': 'roof_metal'}, skip=('-y',))
        for x in (-20, 0, 20):
            m.bx(x - 3, 0, 33, x + 3, 5, 39, 'steel_grey', skip=('-y',))
        m.bx(35, 0, 2, 55, 12, 24, 'window_wall', faces={'+y': 'concrete'}, skip=('-y', '-x'))
        for x in (-24, -15, -6):
            m.cb(x, 48, -16, 4, 3, 4, 'steel_grey', skip=('-y',))
        m.bx(21, 0, -74, 29, 8, -66, 'cladding', faces={'+y': 'roof_metal'}, skip=('-y',))
        m.beam((25, 6, -70), (-8, 46, -20), 3.0, 3.0, 'steel_truss')
        m.beam((8.5, 0, -45), (8.5, 25, -45), 1.2, 1.2, 'steel_grey')
    else:
        m.bx(-35, 0, 0, 35, 31, 30, 'cladding', faces={'+y': 'roof_metal'}, skip=('-y',))
        m.bx(-30, 0, -32, 0, 48, -0.05, 'cladding', faces={'+y': 'roof_metal'}, skip=('-y',))
        m.bx(35, 0, 2, 55, 12, 24, 'window_wall', faces={'+y': 'concrete'}, skip=('-y', '-x'))


def ct_r(y):
    return 27.0 * math.sqrt(1 + ((y - 90.0) / 67.5) ** 2)


def cooling_tower(m, lod):
    n, rep = (24, 4) if lod == 0 else (8, 4)
    m.lathe([(ct_r(0), 0), (ct_r(10), 10)], n, 'cooling_concrete', s_reps=rep, st=(0, 0.9, 1, 1))
    ys = (10, 30, 50, 70, 90, 105, 120) if lod == 0 else (10, 90, 120)
    m.lathe([(ct_r(y), y) for y in ys], n, 'cooling_concrete', s_reps=rep, st=(0, 0, 1, 0.9))
    m.lathe([(ct_r(120), 120), (ct_r(120) - 0.5, 120)], n, 'concrete', smooth=False, s_reps=rep)
    # the inner shell uses the same rings as the outer one (or a subset of its chord ends) so it never pokes through it
    yi = ys if lod == 0 else (90, 120)
    m.lathe([(ct_r(y) - 0.5, y) for y in yi], n, 'cooling_inner', orient=-1.0, s_reps=rep)
    m.face(circ(ct_r(0) - 1.0, 0.3, n if lod == 0 else 6), 'water_dark', (0, 1, 0))
    if lod == 0:
        for g in range(4):
            a = math.pi / 4 + math.pi / 2 * g
            m.cb((ct_r(120) - 0.25) * math.cos(a), 120, -(ct_r(120) - 0.25) * math.sin(a), 1, 1, 1, 'aviation_red', skip=('-y',))


def chimney(m, lod):
    n = 16 if lod == 0 else 6
    m.bx(-9, 0, -9, 9, 3, 9, 'concrete', skip=('-y',))
    m.lathe([(7, 3), (4.3, 120)], n, 'chimney', st=(0, 0.22, 1, 1), smooth=lod == 0)
    m.lathe([(4.3, 120), (3.5, 150)], n, 'chimney', st=(0, 0, 1, 0.22), smooth=lod == 0)
    if lod == 0:
        m.lathe([(3.5, 150), (3.0, 150)], n, 'concrete', smooth=False)
        m.lathe([(3.0, 144), (3.0, 150)], n, 'opening_dark', orient=-1.0)
        m.face(circ(3.0, 144, n), 'opening_dark', (0, 1, 0))
        for g in range(3):
            a = math.pi / 2 + 2 * math.pi / 3 * g
            c, s = math.cos(a), -math.sin(a)
            m.cb(3.75 * c, 147.6, 3.75 * s, 0.9, 0.9, 0.9, 'aviation_red')
            m.cb(5.95 * c, 75, 5.95 * s, 0.9, 0.9, 0.9, 'aviation_red')
    else:
        m.face(circ(3.5, 150, n), 'opening_dark', (0, 1, 0))


ROTOR_HUB = (0.0, 89.5, 3.5)


def wind_turbine_tower_nacelle(m, lod):
    if lod == 0:
        m.lathe([(6, 0), (6, 0.6), (2.3, 0.6)], 16, 'concrete', smooth=False, s_reps=4)
        m.lathe([(2.3, 0.6), (1.5, 88)], 16, 'turbine_white')
        m.qd((-0.5, 0.6, 2.30), (0.5, 0.6, 2.30), (0.5, 3.0, 2.30), (-0.5, 3.0, 2.30), 'door_dark', want=(0, 0, 1))
        m.bx(-1.8, 87.5, -6, 1.8, 91.5, 3.5, 'turbine_white')
        m.bx(-1.2, 91.5, -5.5, 1.2, 92.3, -3.5, 'steel_grey', skip=('-y',))
        m.cb(0, 92.3, -4.5, 0.5, 0.5, 0.5, 'aviation_red', skip=('-y',))
    else:
        m.lathe([(2.3, 0), (1.5, 88)], 6, 'turbine_white', smooth=False)
        m.bx(-1.8, 87.5, -6, 1.8, 91.5, 3.5, 'turbine_white')


BLADE_STATIONS = ((1.6, 2.0, 1.6), (10.0, 3.6, 0.9), (60.0, 1.0, 0.2))   # (radius, chord, thickness)
BLADE_Z = 1.4


def _rotor_raw(m, lod):
    if lod == 0:
        m.lathe([(1.7, 0), (1.9, 1.2), (1.2, 3.2), (0, 4.6)], 10, 'turbine_white')
        m.face(circ(1.7, 0, 10), 'turbine_white', (0, -1, 0))
        m.rotate_x((0, 0), 90)
    else:
        mk = m.mark()
        m.lathe([(1.7, 0), (0, 4.6)], 4, 'turbine_white', smooth=False)
        m.rotate_x(mk, 90)
    for k in range(3):
        mk = m.mark()
        if lod == 0:
            loops = []
            for r, c, t in BLADE_STATIONS:
                loops.append([(c / 2, r, BLADE_Z), (0, r, BLADE_Z - t / 2), (-c / 2, r, BLADE_Z), (0, r, BLADE_Z + t / 2)])
            m.ring(loops[0], loops[1], 'blade', (1, 0), False, 4, (0, 0.85, 1, 1), centre=(0, BLADE_Z))
            m.ring(loops[1], loops[2], 'blade', (1, 0), False, 4, (0, 0, 1, 0.85), centre=(0, BLADE_Z))
            m.face(loops[2], 'blade', (0, 1, 0))
        else:
            pts = [(1.5, 2, BLADE_Z), (1.5, 10, BLADE_Z), (0.4, 60, BLADE_Z), (-0.4, 60, BLADE_Z), (-1.5, 10, BLADE_Z), (-1.5, 2, BLADE_Z)]
            for sgn in (1, -1):   # two sides 4 cm apart (not coplanar) so renderers without culling do not z-fight
                m.face([(p[0], p[1], p[2] + 0.02 * sgn) for p in pts], 'blade', (0, 0, sgn))
        m.rotate_z(mk, 120 * k)


def _rotor_lift():
    t = LM()
    _rotor_raw(t, 0)
    return -t.bounds()[0][1]


ROTOR_LIFT = _rotor_lift()


def wind_turbine_rotor(m, lod):
    mk = m.mark()
    _rotor_raw(m, lod)
    m.translate(mk, (0, ROTOR_LIFT, 0))


def water_tower(m, lod):
    if lod == 0:
        m.lathe([(1.6, 28), (10, 32)], 16, 'tank_metal', s_reps=4)
        m.lathe([(10, 32), (10, 38)], 16, 'tank_metal', s_reps=4)
        m.lathe([(10, 38), (1.2, 41.6), (0, 42)], 16, 'roof_metal', s_reps=4)
        m.lathe([(1.6, 0), (1.6, 28)], 8, 'tank_metal', s_reps=2)
        pts16 = []
        for k in range(6):
            a = math.radians(60 * k + 30)
            c, s = math.cos(a), -math.sin(a)
            m.cb(11.5 * c, 0, 11.5 * s, 2, 1, 2, 'concrete', skip=('-y',))
            m.beam((11.5 * c, 0.5, 11.5 * s), (8.5 * c, 32, 8.5 * s), 0.9, 0.9, 'steel_grey')
            r16 = 11.5 - 3.0 * 16 / 32
            pts16.append((r16 * c, 16, r16 * s))
        for k in range(6):
            m.beam(pts16[k], pts16[(k + 1) % 6], 0.7, 0.9, 'steel_grey', False)
        m.cb(0, 41.8, 0, 0.8, 0.8, 0.8, 'aviation_red', skip=('-y',))
    else:
        m.lathe([(1.6, 28), (10, 32), (10, 38), (0, 42)], 6, 'tank_metal', smooth=False, s_reps=6)
        for k in range(3):
            a = math.radians(120 * k + 30)
            c, s = math.cos(a), -math.sin(a)
            m.beam((11.5 * c, 0.5, 11.5 * s), (8.5 * c, 32, 8.5 * s), 1.4, 1.4, 'steel_grey', False)


def oil_tank(m, lod):
    if lod == 0:
        m.lathe([(20, 0), (20, 16)], 24, 'oil_tank', s_reps=4)
        m.lathe([(20, 16), (0, 18.5)], 24, 'roof_metal', smooth=False, s_reps=4)
        m.lathe([(20.7, 14.6), (20.7, 15), (20, 15)], 24, 'oil_tank', smooth=False, s_reps=4)
        pts = []
        for phi, y in ((-90, 0.6), (-50, 6.0), (-10, 11.4), (30, 15.4)):
            a = math.radians(phi)
            pts.append((21.1 * math.cos(a), y, -21.1 * math.sin(a)))
        for a, b in zip(pts, pts[1:]):
            m.beam(a, b, 1.0, 0.4, 'steel_grey')
        m.cb(0, 0, 21.4, 1.6, 0.6, 1.6, 'concrete', skip=('-y',))
    else:
        m.lathe([(20, 0), (20, 16)], 8, 'oil_tank', smooth=False, s_reps=4)
        m.lathe([(20, 16), (0, 18.5)], 8, 'roof_metal', smooth=False, s_reps=4)


LANTERN = (0.0, 31.8, 0.0)


def lighthouse(m, lod):
    if lod == 0:
        m.lathe([(5, 0), (5, 1.2), (4, 1.2)], 16, 'concrete', smooth=False, s_reps=4)
        m.lathe([(4, 1.2), (2.6, 30)], 16, 'lighthouse_bands', s_reps=1)
        m.lathe([(2.6, 30), (4, 30)], 16, 'concrete_dark', smooth=False, s_reps=4)
        m.lathe([(4, 30), (4, 30.4), (1.8, 30.4)], 16, 'concrete_dark', smooth=False, s_reps=4)
        m.lathe([(3.9, 30.4), (3.9, 31.4)], 16, 'steel_grey', smooth=False, s_reps=4)
        m.lathe([(3.85, 30.4), (3.85, 31.4)], 16, 'steel_grey', orient=-1.0, smooth=False, s_reps=4)
        m.lathe([(1.8, 30.4), (1.8, 33.2)], 8, 'lantern_glass', smooth=False, s_reps=8)
        m.lathe([(1.8, 33.2), (2.2, 33.2)], 8, 'lantern_roof', smooth=False)
        m.lathe([(2.2, 33.2), (0.3, 35.2), (0, 35.8)], 8, 'lantern_roof')
        m.bx(5, 0, -3, 13, 4.5, 3, 'window_wall', skip=('-y', '+y'))
        m.qd((4.7, 4.3, 3.3), (13.3, 4.3, 3.3), (13.3, 6.5, 0), (4.7, 6.5, 0), 'roof_tile_dark', want=(0, 1, 1))
        m.qd((13.3, 4.3, -3.3), (4.7, 4.3, -3.3), (4.7, 6.5, 0), (13.3, 6.5, 0), 'roof_tile_dark', want=(0, 1, -1))
        for x in (5, 13):
            m.face([(x, 4.5, -3), (x, 4.5, 3), (x, 6.5, 0)], 'stone_plain', (1 if x > 6 else -1, 0, 0))
        m.qd((-0.6, 1.2, 3.97), (0.6, 1.2, 3.97), (0.6, 3.4, 3.97), (-0.6, 3.4, 3.97), 'door_dark', want=(0, 0, 1))
    else:
        m.lathe([(4, 0), (2.6, 30)], 6, 'lighthouse_bands', smooth=False, s_reps=1)
        m.lathe([(2.6, 30), (1.8, 30)], 6, 'concrete_dark', smooth=False, s_reps=6)
        m.lathe([(1.8, 30), (1.8, 33.2)], 6, 'lantern_glass', smooth=False, s_reps=6)
        m.lathe([(2.2, 33.2), (0, 35.8)], 6, 'lantern_roof', smooth=False)
        m.bx(5, 0, -3, 13, 5.5, 3, 'window_wall', faces={'+y': 'roof_tile_dark'}, skip=('-y',))


# ------------------------------------------------------------------ catalogue
OSM = "see " + MAPPING_DOC
TILE_NOTE = "Tileable: place copies every segment_length_m along tileable_axis (attach next_segment_origin); end planes match exactly."
# (id, builder, budget_class, anchor, is_part, parent, attach_points_m, OSM tags, keywords, notes, extra)
ASSETS = [
    ("stadium_small", stadium_small, "structure", "ground_center", False, None,
     {"floodlight_ne": [80, 35, -62], "floodlight_nw": [-80, 35, -62], "floodlight_se": [80, 35, 62], "floodlight_sw": [-80, 35, 62],
      "pitch_centre": [0, 0.1, 0]},
     ["leisure=stadium", "building=stadium"], ["stadium", "arena", "sports", "bowl"],
     "Small open bowl stadium (176 x 132 m) with a 90 x 56 m pitch and four floodlight masts. Scale uniformly to the OSM footprint.", {}),
    ("stadium_large", stadium_large, "structure", "ground_center", False, None,
     {"pitch_centre": [0, 0.1, 0], "roof_edge_light_ring_y": [0, 40.75, 0]},
     ["leisure=stadium", "building=stadium"], ["stadium", "arena", "sports", "roof", "bowl"],
     "Large two-tier bowl stadium (260 x 200 m) with a ring roof, 105 x 68 m pitch and 8 floodlight heads on the roof edge.", {}),
    ("bridge_cable_stay_span", bridge_cable_stay_span, "structure", "ground_center", False, None,
     {"deck_start": [0, CS_DT, -CS_L / 2], "deck_end": [0, CS_DT, CS_L / 2], "next_segment_origin": [0, 0, CS_L],
      "obstruction_light_l": [-leg_x(95), 96.2, 0], "obstruction_light_r": [leg_x(95), 96.2, 0]},
     ["bridge=yes", "bridge:structure=cable-stayed"], ["bridge", "cable-stayed", "pylon", "span", "tileable"],
     "120 m cable-stayed span with an H pylon at its middle; road deck top at 30 m. " + TILE_NOTE +
     " Origin = pylon foot on the ground (water / valley floor); lower the asset if the terrain under the pylon is higher.",
     {"tileable_axis": "+Z", "segment_length_m": CS_L, "deck_height_m": CS_DT, "deck_width_m": 2 * CS_W, "clearance_m": CS_DB}),
    ("bridge_truss_span", bridge_truss_span, "structure", "ground_center", False, None,
     {"deck_start": [0, TR_DT, -TR_L / 2], "deck_end": [0, TR_DT, TR_L / 2], "next_segment_origin": [0, 0, TR_L]},
     ["bridge=yes", "bridge:structure=truss"], ["bridge", "truss", "steel", "span", "tileable"],
     "60 m through-truss span (Warren pattern) with half piers at both ends, so two spans share one full pier; deck top at 12 m. " + TILE_NOTE,
     {"tileable_axis": "+Z", "segment_length_m": TR_L, "deck_height_m": TR_DT, "deck_width_m": 10.0, "clearance_m": 11.2}),
    ("dam_wall_segment", dam_wall_segment, "structure", "ground_center", False, None,
     {"crest_start": [-DAM_L / 2, DAM_H, -14.0], "crest_end": [DAM_L / 2, DAM_H, -14.0], "next_segment_origin": [DAM_L, 0, 0]},
     ["waterway=dam"], ["dam", "gravity dam", "wall", "reservoir", "tileable"],
     "40 m gravity-dam wall segment, crest at 45 m, upstream (reservoir) face is -Z, sloped downstream face +Z. " + TILE_NOTE +
     " Lay copies along the OSM waterway=dam way.",
     {"tileable_axis": "+X", "segment_length_m": DAM_L, "crest_height_m": DAM_H, "upstream_face": "-Z"}),
    ("worship_dome", worship_dome, "structure", "ground_center", False, None, {},
     ["amenity=place_of_worship", "roof:shape=dome"], ["worship", "dome", "turrets", "portico"],
     "Generic domed place of worship: square hall, drum and dome, four corner turrets, front portico. Not a copy of any building.", {}),
    ("worship_spire", worship_spire, "structure", "ground_center", False, None, {"spire_tip": [0, 58, 21]},
     ["amenity=place_of_worship", "building=church"], ["worship", "spire", "steeple", "nave"],
     "Generic nave with a front tower and octagonal spire (58 m). Not a copy of any building.", {}),
    ("worship_tiered_roof", worship_tiered_roof, "structure", "ground_center", False, None, {},
     ["amenity=place_of_worship", "building=temple"], ["worship", "temple", "pagoda", "tiered roof"],
     "Generic five-tier roofed temple / pagoda on a stone platform with a veranda and corner lanterns. Not a copy of any building.", {}),
    ("monument_tower", monument_tower, "structure", "ground_center", False, None,
     {"obstruction_light_top": [0, 205.4, 0], "observation_deck": [0, 142, 0]},
     ["man_made=tower", "tower:type=observation"], ["tower", "observation", "monument", "antenna"],
     "Generic 205 m observation / TV-style tower: tapered shaft, glazed pod at 142-150 m, banded antenna mast.", {}),
    ("container_crane", container_crane, "structure", "ground_center", False, None,
     {"boom_hinge": list(BOOM_HINGE), "obstruction_light": [0, 81.8, 6]},
     ["man_made=crane", "crane:type=gantry_crane"], ["crane", "container crane", "ship-to-shore", "port", "gantry"],
     "Ship-to-shore container gantry crane without its boom; the boom is the separate part container_crane_boom. Waterside is +Z, rails run along X.",
     {"assembly": "container_crane"}),
    ("container_crane_boom", container_crane_boom, "structure", "pivot", True, "container_crane",
     {"hinge": [0, 0, 0], "tip": [0, 1, 55], "trolley_rest": [0, 2, 21.5]},
     [], ["crane", "boom", "moving part"],
     "Boom of container_crane. Origin = hinge (rear-bottom centre between the girders). Raise by rotating about the local -X axis "
     "(right hand), 0 deg = horizontal over the water, 80 deg = stowed upright.",
     {"pivot": "boom hinge at the origin", "rotation_axis": "-X", "rotation_range_deg": [0, 80]}),
    ("container_stack", container_stack, "structure", "ground_center", False, None, {},
     [], ["containers", "stack", "port", "terminal"],
     "Block of 40 ft containers: 3 boxes long x 8 rows, 2-5 high. No established OSM tag for a stack; place inside port container terminals (see the mapping doc).", {}),
    ("power_plant_hall", power_plant_hall, "structure", "ground_center", False, None, {},
     ["power=plant"], ["power plant", "turbine hall", "boiler house", "industrial"],
     "Generic thermal power plant block: gabled turbine hall, tall boiler house, transformers, coal conveyor and control annex. "
     "Combine with chimney and cooling_tower placed from their own OSM objects.", {}),
    ("cooling_tower", cooling_tower, "structure", "ground_center", False, None,
     {"obstruction_light_ring_y": [0, 120.5, 0]},
     ["man_made=tower", "tower:type=cooling"], ["cooling tower", "hyperboloid", "power plant"],
     "Natural-draught hyperboloid cooling tower, 90 m base diameter, 120 m tall, open top with water basin.", {}),
    ("chimney", chimney, "structure", "ground_center", False, None,
     {"top": [0, 150, 0], "obstruction_light_top_y": [0, 148, 0], "obstruction_light_mid_y": [0, 75.5, 0]},
     ["man_made=chimney"], ["chimney", "stack", "industrial"],
     "150 m tapered industrial chimney with red / white top bands and obstruction lights. Scale by the OSM height tag.", {}),
    ("wind_turbine_tower_nacelle", wind_turbine_tower_nacelle, "structure", "ground_center", False, None,
     {"rotor_hub": list(ROTOR_HUB), "obstruction_light": [0, 92.8, -4.5]},
     ["power=generator", "generator:source=wind"], ["wind turbine", "tower", "nacelle"],
     "Wind turbine tower and nacelle (hub height 89.5 m) without its rotor; the rotor is the separate part wind_turbine_rotor.",
     {"assembly": "wind_turbine", "hub_height_m": ROTOR_HUB[1]}),
    ("wind_turbine_rotor", wind_turbine_rotor, "prop", "pivot", True, "wind_turbine_tower_nacelle",
     {"hub_centre": [0, round(ROTOR_LIFT, 3), 0]},
     [], ["wind turbine", "rotor", "blades", "moving part"],
     "Three-blade rotor (120 m diameter) of wind_turbine_tower_nacelle. Spin axis = local +Z through hub_centre. "
     "The origin is on the spin axis in X and Z but sits at the lowest blade tip height (one blade straight up) so the model "
     "rests on y = 0 like every kit LOD0; place it so hub_centre lands on the tower's rotor_hub attach point.",
     {"pivot": "spin axis through hub_centre (origin on the axis in X/Z, at the lowest tip in Y)", "rotation_axis": "+Z",
      "rotor_diameter_m": 120.0}),
    ("water_tower", water_tower, "structure", "ground_center", False, None, {"obstruction_light": [0, 42.6, 0]},
     ["man_made=water_tower"], ["water tower", "tank", "legs"],
     "Elevated steel water tank on six legs with a central riser, 42 m tall.", {}),
    ("oil_tank", oil_tank, "structure", "ground_center", False, None, {},
     ["man_made=storage_tank", "content=oil"], ["oil tank", "storage tank", "refinery", "fuel"],
     "40 m diameter fixed-roof storage tank with a wind girder and spiral stair. Scale to the OSM tank outline.", {}),
    ("lighthouse", lighthouse, "structure", "ground_center", False, None, {"lantern_centre": list(LANTERN)},
     ["man_made=lighthouse"], ["lighthouse", "beacon", "coast"],
     "Generic banded lighthouse (36 m) with gallery, glazed lantern (lit at night) and a keeper's house.", {}),
]


def build_one(spec):
    aid, fn, cls, anchor, is_part, parent, attach, tags, keywords, notes, extra = spec
    m0, m1 = LM(), LM()
    fn(m0, 0)
    fn(m1, 1)
    offset = (0.0, 0.0, 0.0)
    if anchor == "ground_center" and not is_part:
        offset = m0.recentre_xz()
        m1.translate((0, 0), offset)
    (x0, y0, z0), (x1, y1, z1) = m0.bounds()
    if abs(y0) > 1e-6:
        raise SystemExit("%s: LOD0 min y = %.4f, every LOD0 must rest on y = 0" % (aid, y0))
    (_, ly0, _), (_, ly1, _) = m1.bounds()
    if ly0 < y0 - 1e-6 or ly1 > y1 + 0.25:
        raise SystemExit("%s: LOD1 y range %.2f..%.2f outside LOD0 %.2f..%.2f" % (aid, ly0, ly1, y0, y1))
    if "tileable_axis" in extra:
        tile_check(aid, m0, extra["tileable_axis"], extra["segment_length_m"])
    p0 = os.path.join(OUT, aid + "_lod0.glb")
    p1 = os.path.join(OUT, aid + "_lod1.glb")
    s0 = mesh2.write_glb(p0, m0, aid, CAT)
    s1 = mesh2.write_glb(p1, m1, aid, CAT)
    cap = 300 if cls == "prop" else 1500
    if s0["tris"] > cap or s1["tris"] > 0.25 * s0["tris"]:
        raise SystemExit("%s over budget: LOD0 %d (cap %d), LOD1 %d (cap %.1f)" % (aid, s0["tris"], cap, s1["tris"], 0.25 * s0["tris"]))
    sh = lambda p: [round(p[0] + offset[0], 3), round(p[1] + offset[1], 3), round(p[2] + offset[2], 3)]
    att = {}
    for k, v in attach.items():
        att[k] = [round(float(c), 3) for c in v] if k == "next_segment_origin" else sh(v)
    e = {
        "id": aid, "name": aid, "category": CAT, "type": "part" if is_part else "model",
        "budget_class": cls, "anchor": anchor, "front": "+Z", "is_part": is_part,
        "lod0": {"path": "%s/%s_lod0.glb" % (CAT, aid), "tris": s0["tris"], "bytes": s0["bytes"]},
        "lod1": {"path": "%s/%s_lod1.glb" % (CAT, aid), "tris": s1["tris"], "bytes": s1["bytes"]},
        "tris_lod0": s0["tris"], "tris_lod1": s1["tris"], "bytes": s0["bytes"] + s1["bytes"],
        "atlas": "atlas/%s.png" % CAT, "night_atlas": "atlas/%s_night.png" % CAT,
        "footprint_m": [round(x1 - x0, 3), round(z1 - z0, 3)], "height_m": round(y1 - y0, 3),
        "attach_points_m": att, "parts": [], "tags": tags, "keywords": keywords, "notes": notes, "alpha_mode": "OPAQUE",
        "emissive_regions": sorted(m0.used & set(EMISSIVE)), "emissive": bool(m0.used & set(EMISSIVE)),
        "osm_mapping": MAPPING_DOC, "section": "assets2 section 3",
    }
    if parent:
        e["parent"] = parent
    if any(abs(c) > 1e-9 for c in offset):
        e["design_origin_m"] = sh((0, 0, 0))
    e.update(extra)
    return e


def tile_check(aid, m, axis, L):
    """Both end planes of a tileable span must carry the same vertex profile, and the span must be exactly L long."""
    ai = {"+X": 0, "+Z": 2}[axis]
    P, N, T, I = m.welded()
    lo = min(p[ai] for p in P)
    hi = max(p[ai] for p in P)
    if abs((hi - lo) - L) > 1e-4 or abs(lo + L / 2) > 1e-4:
        raise SystemExit("%s: span %.4f..%.4f, expected -%.2f..%.2f" % (aid, lo, hi, L / 2, L / 2))
    other = [k for k in range(3) if k != ai]
    prof = lambda v: sorted({(round(p[other[0]], 4), round(p[other[1]], 4)) for p in P if abs(p[ai] - v) < 1e-4})
    a, b = prof(lo), prof(hi)
    if a != b or not a:
        raise SystemExit("%s: end profiles differ (%d vs %d points)" % (aid, len(a), len(b)))
    return len(a)


def entries():
    os.makedirs(OUT, exist_ok=True)
    for f in os.listdir(OUT):
        if f.endswith(".glb"):
            os.remove(os.path.join(OUT, f))
    out = [build_one(s) for s in ASSETS]
    byid = {e["id"]: e for e in out}
    for e in out:
        if e.get("parent"):
            byid[e["parent"]]["parts"].append(e["id"])
    return out


ASSEMBLIES = {
    "container_crane": {
        "root": "container_crane", "parts": ["container_crane_boom"],
        "steps": [
            "Place container_crane on the quay (origin on the ground); its rails run along local X and the waterside is +Z.",
            "Put container_crane_boom's origin on the crane's boom_hinge attach point with the same yaw.",
            "Raise the boom by rotating it about its local -X axis: 0 deg = working (horizontal over the water), 80 deg = stowed.",
        ],
    },
    "wind_turbine": {
        "root": "wind_turbine_tower_nacelle", "parts": ["wind_turbine_rotor"],
        "steps": [
            "Place wind_turbine_tower_nacelle (origin on the ground); yaw the whole asset so +Z faces into the wind.",
            "Place wind_turbine_rotor so its hub_centre attach point coincides with the tower's rotor_hub attach point "
            "(i.e. rotor origin = rotor_hub - hub_centre), same yaw.",
            "Spin the rotor about its local +Z axis through hub_centre.",
        ],
    },
}


def write_manifest(new_entries):
    import update_manifest
    man = json.load(open(MANIFEST, encoding="utf-8"))
    man["assets"] = [a for a in man["assets"] if a.get("category") != CAT] + new_entries
    man["assets2_schema"] = update_manifest.SCHEMA_DOC
    man.setdefault("atlases", {})
    man["atlases"][CAT] = {
        "image": "atlas/landmark.png", "night_image": "atlas/landmark_night.png", "rects": "atlas/landmark.json",
        "rect_format": "{name: {x, y, w, h}} in pixels, top-left origin, 2048 x 2048", "padding_px": 4,
        "emissive_regions": list(EMISSIVE),
        "night_note": "Same layout as the day atlas, black except lit areas; add it on top of the lit day colour at night.",
        "normal_maps": "none for this category",
    }
    man.setdefault("assemblies", {})
    man["assemblies"].update(ASSEMBLIES)
    with open(MANIFEST, "w", encoding="utf-8") as f:
        json.dump(man, f, indent=1, ensure_ascii=False)
        f.write("\n")
    return man


if __name__ == "__main__":
    es = entries()
    for e in es:
        print("%-28s LOD0 %4d  LOD1 %3d  %6d B  fp %s h %.2f" % (e["id"], e["tris_lod0"], e["tris_lod1"], e["bytes"], e["footprint_m"], e["height_m"]))
    m = write_manifest(es)
    print("manifest: %d assets" % len(m["assets"]))
