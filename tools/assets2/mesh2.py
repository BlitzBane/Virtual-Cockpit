"""Pure-Python mesh builder + strict glTF 2.0 (.glb) writer for the assets2 kit.

Profile written here (and enforced by validate.py): one node (identity) -> one mesh ->
one TRIANGLES primitive; POSITION / NORMAL / TEXCOORD_0 float32; UNSIGNED_SHORT indices;
one material whose base-colour texture is the EXTERNAL atlas ../atlas/<category>.png;
no extensions, animations, skins, morph targets, cameras or lights.

Axes: X right, Y up, Z front (+Z = front). Units: metres.
UVs: glTF convention (origin top-left), computed from pixel rects of the category atlas.

CC0 1.0 - original work for Virtual Cockpit (tools/assets2).
"""
import json
import math
import struct

ATLAS_PX = 2048


def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _norm(a):
    l = math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
    if l < 1e-12:
        return (0.0, 1.0, 0.0)
    return (a[0] / l, a[1] / l, a[2] / l)


class Mesh:
    """Triangle soup with per-corner normals/uvs; welded on export."""

    def __init__(self, rects):
        self.rects = rects          # name -> (x, y, w, h) in atlas pixels
        self.P, self.N, self.T, self.I = [], [], [], []

    # ---------- uv helpers ----------
    def uv(self, rect, s, t):
        """s, t in [0,1] inside the rect; t=0 is the TOP edge of the rect (glTF v down)."""
        x, y, w, h = self.rects[rect] if isinstance(rect, str) else rect
        # half-texel inset so bilinear sampling never reads the padding
        u = (x + 0.5 + s * (w - 1.0)) / ATLAS_PX
        v = (y + 0.5 + t * (h - 1.0)) / ATLAS_PX
        return (u, v)

    # ---------- primitives ----------
    def _v(self, p, n, uv):
        self.P.append(tuple(float(c) for c in p))
        self.N.append(n)
        self.T.append(uv)
        return len(self.P) - 1

    def tri(self, a, b, c, rect, sts=((0, 1), (1, 1), (0.5, 0))):
        n = _norm(_cross(_sub(b, a), _sub(c, a)))
        ids = [self._v(p, n, self.uv(rect, *st)) for p, st in zip((a, b, c), sts)]
        self.I += ids

    def quad(self, a, b, c, d, rect, st=(0.0, 0.0, 1.0, 1.0)):
        """a,b,c,d counter-clockwise seen from the front. a=bottom-left, b=bottom-right,
        c=top-right, d=top-left of the texture rect. st=(s0,t0,s1,t1) sub-window of the rect."""
        n = _norm(_cross(_sub(b, a), _sub(d, a)))
        s0, t0, s1, t1 = st
        ia = self._v(a, n, self.uv(rect, s0, t1))
        ib = self._v(b, n, self.uv(rect, s1, t1))
        ic = self._v(c, n, self.uv(rect, s1, t0))
        id_ = self._v(d, n, self.uv(rect, s0, t0))
        self.I += [ia, ib, ic, ia, ic, id_]

    def box(self, x0, y0, z0, x1, y1, z1, rect, skip=(), faces=None):
        """Axis-aligned box. rect: default region; faces: {'+x','-x','+y','-y','+z','-z'} -> rect.
        skip: faces to omit (e.g. '-y' for boxes resting on something)."""
        f = dict(faces or {})
        r = lambda k: f.get(k, rect)
        if '+z' not in skip:
            self.quad((x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1), r('+z'))
        if '-z' not in skip:
            self.quad((x1, y0, z0), (x0, y0, z0), (x0, y1, z0), (x1, y1, z0), r('-z'))
        if '+x' not in skip:
            self.quad((x1, y0, z1), (x1, y0, z0), (x1, y1, z0), (x1, y1, z1), r('+x'))
        if '-x' not in skip:
            self.quad((x0, y0, z0), (x0, y0, z1), (x0, y1, z1), (x0, y1, z0), r('-x'))
        if '+y' not in skip:
            self.quad((x0, y1, z1), (x1, y1, z1), (x1, y1, z0), (x0, y1, z0), r('+y'))
        if '-y' not in skip:
            self.quad((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1), r('-y'))

    def cbox(self, cx, y0, cz, sx, sy, sz, rect, skip=(), faces=None):
        self.box(cx - sx / 2, y0, cz - sz / 2, cx + sx / 2, y0 + sy, cz + sz / 2, rect, skip, faces)

    def cyl(self, axis, c, r, a0, a1, seg, rect, cap_rect=None, caps=(True, True), r1=None,
            smooth=True, phase=0.0):
        """Cylinder / frustum along axis 'x','y','z' from a0 to a1 (coordinate on that axis),
        centred at c (the other two coordinates, in axis order y,z / x,z / x,y). r1 = end radius."""
        r1 = r if r1 is None else r1
        cap_rect = cap_rect or rect

        def P(ang, rad, a):
            u, w = math.cos(ang) * rad, math.sin(ang) * rad
            if axis == 'y':
                return (c[0] + u, a, c[1] - w)
            if axis == 'x':
                return (a, c[0] + u, c[1] + w)
            return (c[0] + u, c[1] + w, a)

        ax = {'x': (1, 0, 0), 'y': (0, 1, 0), 'z': (0, 0, 1)}[axis]
        sgn = 1.0 if a1 >= a0 else -1.0
        slope = (r - r1) / max(abs(a1 - a0), 1e-9)
        for i in range(seg):
            g0 = phase + 2 * math.pi * i / seg
            g1 = phase + 2 * math.pi * (i + 1) / seg
            p00, p01 = P(g0, r, a0), P(g1, r, a0)
            p10, p11 = P(g0, r1, a1), P(g1, r1, a1)
            if sgn < 0:
                p00, p01, p10, p11 = p01, p00, p11, p10
            if smooth:
                def nrm(g):
                    q = P(g, 1.0, 0.0)
                    o = P(g, 0.0, 0.0)
                    d = _sub(q, o)
                    return _norm((d[0] + ax[0] * slope, d[1] + ax[1] * slope, d[2] + ax[2] * slope))
                n0, n1 = (nrm(g0), nrm(g1)) if sgn > 0 else (nrm(g1), nrm(g0))
                s0, s1 = i / seg, (i + 1) / seg
                ids = [self._v(p00, n0, self.uv(rect, s0, 1)), self._v(p01, n1, self.uv(rect, s1, 1)),
                       self._v(p11, n1, self.uv(rect, s1, 0)), self._v(p10, n0, self.uv(rect, s0, 0))]
                self.I += [ids[0], ids[1], ids[2], ids[0], ids[2], ids[3]]
            else:
                self.quad(p00, p01, p11, p10, rect, (i / seg, 0, (i + 1) / seg, 1))
        for k, (on, a, rad) in enumerate(((caps[0], a0, r), (caps[1], a1, r1))):
            if not on or rad <= 0:
                continue
            ctr = P(0, 0.0, a)
            pts = [P(phase + 2 * math.pi * i / seg, rad, a) for i in range(seg)]
            outward = (k == 1) == (sgn > 0)
            for i in range(1, seg - 1):
                tri = (pts[0], pts[i], pts[i + 1])
                if not outward:
                    tri = (pts[0], pts[i + 1], pts[i])
                sts = []
                for p in tri:
                    d = _sub(p, ctr)
                    # planar cap uv
                    if axis == 'y':
                        s, t = d[0], d[2]
                    elif axis == 'x':
                        s, t = d[2], d[1]
                    else:
                        s, t = d[0], d[1]
                    sts.append((0.5 + 0.5 * s / rad, 0.5 - 0.5 * t / rad))
                self.tri(tri[0], tri[1], tri[2], cap_rect, sts)

    def extrude(self, poly, axis, a0, a1, rect, cap_rect=None, caps=(True, True), side_rects=None):
        """Extrude a CONVEX polygon (list of 2D points, counter-clockwise when looking down the +axis)
        from a0 to a1 along axis. 2D coords map: axis 'z' -> (x, y); 'x' -> (z, y) looking down +x
        means poly (u=-z?) - use helper conventions below; axis 'y' -> (x, -z)."""
        cap_rect = cap_rect or rect

        def P(q, a):
            u, v = q
            if axis == 'z':
                return (u, v, a)
            if axis == 'x':
                return (a, v, -u)
            return (u, a, -v)

        n = len(poly)
        per = [0.0]
        for i in range(n):
            q0, q1 = poly[i], poly[(i + 1) % n]
            per.append(per[-1] + math.hypot(q1[0] - q0[0], q1[1] - q0[1]))
        L = per[-1]
        for i in range(n):
            q0, q1 = poly[i], poly[(i + 1) % n]
            r = (side_rects[i] if side_rects else rect)
            st = (0, 0, 1, 1) if side_rects else (per[i] / L, 0, per[i + 1] / L, 1)
            # outward side for CCW polygon looking down +axis, extruded a0 -> a1 (a1 > a0)
            self.quad(P(q0, a0), P(q1, a0), P(q1, a1), P(q0, a1), r, st)
        us = [q[0] for q in poly]
        vs = [q[1] for q in poly]
        u0, u1, v0, v1 = min(us), max(us), min(vs), max(vs)
        sts = [((q[0] - u0) / max(u1 - u0, 1e-9), 1 - (q[1] - v0) / max(v1 - v0, 1e-9)) for q in poly]
        if caps[1]:
            for i in range(1, n - 1):
                self.tri(P(poly[0], a1), P(poly[i], a1), P(poly[i + 1], a1), cap_rect, (sts[0], sts[i], sts[i + 1]))
        if caps[0]:
            for i in range(1, n - 1):
                self.tri(P(poly[0], a0), P(poly[i + 1], a0), P(poly[i], a0), cap_rect, (sts[0], sts[i + 1], sts[i]))

    # ---------- transforms ----------
    def mark(self):
        return (len(self.P), len(self.I))

    def xform(self, since, fn_p, fn_n):
        for k in range(since[0], len(self.P)):
            self.P[k] = fn_p(self.P[k])
            self.N[k] = _norm(fn_n(self.N[k]))

    def rotate_y(self, since, deg, about=(0.0, 0.0)):
        c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
        ax, az = about
        self.xform(since, lambda p: (ax + (p[0] - ax) * c + (p[2] - az) * s, p[1], az - (p[0] - ax) * s + (p[2] - az) * c),
                   lambda n: (n[0] * c + n[2] * s, n[1], -n[0] * s + n[2] * c))

    def rotate_x(self, since, deg, about=(0.0, 0.0)):
        """Rotate about an X-parallel axis through (y,z)=about. Positive = +Y towards +Z."""
        c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
        ay, az = about
        self.xform(since, lambda p: (p[0], ay + (p[1] - ay) * c - (p[2] - az) * s, az + (p[1] - ay) * s + (p[2] - az) * c),
                   lambda n: (n[0], n[1] * c - n[2] * s, n[1] * s + n[2] * c))

    def rotate_z(self, since, deg, about=(0.0, 0.0)):
        c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
        ax, ay = about
        self.xform(since, lambda p: (ax + (p[0] - ax) * c - (p[1] - ay) * s, ay + (p[0] - ax) * s + (p[1] - ay) * c, p[2]),
                   lambda n: (n[0] * c - n[1] * s, n[0] * s + n[1] * c, n[2]))

    def translate(self, since, d):
        self.xform(since, lambda p: (p[0] + d[0], p[1] + d[1], p[2] + d[2]), lambda n: n)

    # ---------- stats ----------
    @property
    def tris(self):
        return len(self.I) // 3

    def bounds(self):
        xs = [p[0] for p in self.P]; ys = [p[1] for p in self.P]; zs = [p[2] for p in self.P]
        return (min(xs), min(ys), min(zs)), (max(xs), max(ys), max(zs))

    def recentre_xz(self):
        """Move so the x/z bounding-box centre is on the origin and min y = 0. Returns the offset."""
        (x0, y0, z0), (x1, y1, z1) = self.bounds()
        d = (-(x0 + x1) / 2, -y0, -(z0 + z1) / 2)
        self.translate((0, 0), d)
        return d

    # ---------- export ----------
    def welded(self):
        key_to_new, P, N, T, I = {}, [], [], [], []
        for k in self.I:
            p, n, t = self.P[k], self.N[k], self.T[k]
            key = (round(p[0], 5), round(p[1], 5), round(p[2], 5), round(n[0], 4), round(n[1], 4), round(n[2], 4),
                   round(t[0], 6), round(t[1], 6))
            j = key_to_new.get(key)
            if j is None:
                j = len(P)
                key_to_new[key] = j
                P.append(p); N.append(n); T.append(t)
            I.append(j)
        return P, N, T, I


def write_glb(path, mesh, name, category):
    P, N, T, I = mesh.welded()
    if len(P) > 65535:
        raise ValueError("%s: %d vertices exceeds UNSIGNED_SHORT range" % (path, len(P)))
    pos = b"".join(struct.pack("<3f", *p) for p in P)
    nrm = b"".join(struct.pack("<3f", *n) for n in N)
    tex = b"".join(struct.pack("<2f", *t) for t in T)
    idx = struct.pack("<%dH" % len(I), *I)
    idx += b"\x00" * ((4 - len(idx) % 4) % 4)
    blobs = [pos, nrm, tex, idx]
    offs, o = [], 0
    for b in blobs:
        offs.append(o)
        o += len(b)
    binc = b"".join(blobs)
    xs = [p[0] for p in P]; ys = [p[1] for p in P]; zs = [p[2] for p in P]
    f32 = lambda v: struct.unpack("<f", struct.pack("<f", v))[0]
    gltf = {
        "asset": {"version": "2.0", "generator": "Virtual Cockpit tools/assets2 (CC0)"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [{"mesh": 0, "name": name}],
        "meshes": [{"name": name, "primitives": [{
            "attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2},
            "indices": 3, "material": 0, "mode": 4}]}],
        "materials": [{"name": "kit_" + category,
                       "pbrMetallicRoughness": {"baseColorTexture": {"index": 0},
                                                "metallicFactor": 0.0, "roughnessFactor": 0.85}}],
        "textures": [{"sampler": 0, "source": 0}],
        "samplers": [{"magFilter": 9729, "minFilter": 9987, "wrapS": 33071, "wrapT": 33071}],
        "images": [{"name": category + "_atlas", "uri": "../atlas/%s.png" % category}],
        "buffers": [{"byteLength": len(binc)}],
        "bufferViews": [
            {"buffer": 0, "byteOffset": offs[0], "byteLength": len(pos), "target": 34962},
            {"buffer": 0, "byteOffset": offs[1], "byteLength": len(nrm), "target": 34962},
            {"buffer": 0, "byteOffset": offs[2], "byteLength": len(tex), "target": 34962},
            {"buffer": 0, "byteOffset": offs[3], "byteLength": len(I) * 2, "target": 34963},
        ],
        "accessors": [
            {"bufferView": 0, "componentType": 5126, "count": len(P), "type": "VEC3",
             "min": [f32(min(xs)), f32(min(ys)), f32(min(zs))], "max": [f32(max(xs)), f32(max(ys)), f32(max(zs))]},
            {"bufferView": 1, "componentType": 5126, "count": len(P), "type": "VEC3"},
            {"bufferView": 2, "componentType": 5126, "count": len(P), "type": "VEC2"},
            {"bufferView": 3, "componentType": 5123, "count": len(I), "type": "SCALAR"},
        ],
    }
    js = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
    js += b" " * ((4 - len(js) % 4) % 4)
    total = 12 + 8 + len(js) + 8 + len(binc)
    with open(path, "wb") as f:
        f.write(struct.pack("<4sII", b"glTF", 2, total))
        f.write(struct.pack("<I4s", len(js), b"JSON")); f.write(js)
        f.write(struct.pack("<I4s", len(binc), b"BIN\x00")); f.write(binc)
    return {"tris": len(I) // 3, "verts": len(P), "bytes": total,
            "min": [min(xs), min(ys), min(zs)], "max": [max(xs), max(ys), max(zs)]}
