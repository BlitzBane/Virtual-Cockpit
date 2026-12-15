"""Shared helpers for the Virtual Cockpit scenery kit generators (Blender 4.2 LTS).

Coordinates while building are Blender's: X right, Y depth, Z up, metres. The glTF
exporter converts to Y-up (glTF x = X, y = Z, z = -Y). "Front" of directional assets
(vehicles, lamps) is built facing Blender -Y, which is glTF +Z.

CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import math
import re
import os
import sys
from contextlib import contextmanager

import bpy
import bmesh
import numpy as np
from mathutils import Matrix, Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import glbutil  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
KIT = os.path.join(REPO, "assets", "kit")
ATLAS_DIR = os.path.join(KIT, "atlas")
ATLAS = 2048
ROUGHNESS = 0.85
SMOOTH_ANGLE = math.radians(50)
NIGHT_WINDOW = (1.0, 0.78, 0.48)  # warm interior light colour baked into the night atlas
CATEGORIES = ("airport", "airside", "city", "nature")


def script_args():
    a = sys.argv
    return a[a.index("--") + 1:] if "--" in a else []


# ============================================================== textures

def hexc(h):
    h = h.lstrip("#")
    return np.array([int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4)], np.float32)


def _bilerp_wrap(g, h, w):
    cy, cx = g.shape
    ys = np.arange(h) * cy / h
    xs = np.arange(w) * cx / w
    y0 = np.floor(ys).astype(int)
    x0 = np.floor(xs).astype(int)
    fy = (ys - y0)[:, None]
    fx = (xs - x0)[None, :]
    fy = fy * fy * (3 - 2 * fy)
    fx = fx * fx * (3 - 2 * fx)
    y1, x1 = (y0 + 1) % cy, (x0 + 1) % cx
    y0, x0 = y0 % cy, x0 % cx
    a = g[np.ix_(y0, x0)]
    b = g[np.ix_(y0, x1)]
    c = g[np.ix_(y1, x0)]
    d = g[np.ix_(y1, x1)]
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy


def pnoise(h, w, cells=(4, 4), seed=0, octaves=4, persistence=0.5):
    """Periodic value noise in [0,1]; tiles seamlessly in both directions."""
    rng = np.random.default_rng(seed)
    cy, cx = cells
    out = np.zeros((h, w), np.float32)
    amp, tot = 1.0, 0.0
    for _ in range(octaves):
        g = rng.random((cy, cx)).astype(np.float32)
        out += amp * _bilerp_wrap(g, h, w)
        tot += amp
        amp *= persistence
        cy, cx = cy * 2, cx * 2
    return out / tot


class Canvas:
    """RGBA float canvas, row 0 = top. Drawing helpers wrap around the edges so
    tile-able textures stay seamless."""

    def __init__(self, w, h, color, alpha=1.0, ppm=None):
        self.w, self.h = int(w), int(h)
        self.a = np.zeros((self.h, self.w, 4), np.float32)
        self.a[..., :3] = color
        self.a[..., 3] = alpha
        self.ppm = ppm  # pixels per metre (x and y)
        self.lit = None  # optional night-light mask (h, w) in [0, 1]; set by painters such as atlas.glass()

    def light(self, ys, xs, value):
        if self.lit is None:
            self.lit = np.zeros((self.h, self.w), np.float32)
        self.lit[np.ix_(ys, xs)] = value

    def _idx(self, x0, y0, x1, y1, wrap):
        xs = np.arange(int(round(x0)), int(round(x1)))
        ys = np.arange(int(round(y0)), int(round(y1)))
        if wrap:
            xs, ys = xs % self.w, ys % self.h
        else:
            xs = xs[(xs >= 0) & (xs < self.w)]
            ys = ys[(ys >= 0) & (ys < self.h)]
        return ys, xs

    def rect(self, x0, y0, x1, y1, color=None, alpha=None, wrap=True, mul=None):
        ys, xs = self._idx(x0, y0, x1, y1, wrap)
        if len(xs) == 0 or len(ys) == 0:
            return
        if color is not None:
            self.a[np.ix_(ys, xs, [0, 1, 2])] = np.asarray(color, np.float32)
            if self.lit is not None:
                self.lit[np.ix_(ys, xs)] = 0.0  # opaque paint (frames, mullions) is never lit
        if mul is not None:
            self.a[np.ix_(ys, xs, [0, 1, 2])] *= mul
        if alpha is not None:
            self.a[np.ix_(ys, xs, [3])] = alpha

    def rect_m(self, x0, y0, x1, y1, color=None, **kw):
        """Rectangle in metres, y measured UP from the bottom edge of the tile."""
        p = self.ppm
        self.rect(x0 * p, self.h - y1 * p, x1 * p, self.h - y0 * p, color, **kw)

    def vgrad_m(self, x0, y0, x1, y1, c_bottom, c_top, wrap=True):
        p = self.ppm
        ys, xs = self._idx(x0 * p, self.h - y1 * p, x1 * p, self.h - y0 * p, wrap)
        if len(xs) == 0 or len(ys) == 0:
            return
        n = len(ys)
        t = np.linspace(1, 0, n, dtype=np.float32)[:, None, None]
        col = np.asarray(c_bottom, np.float32) * (1 - t) + np.asarray(c_top, np.float32) * t
        self.a[np.ix_(ys, xs, [0, 1, 2])] = np.broadcast_to(col, (n, len(xs), 3))

    def noise(self, amount, cells=(8, 8), seed=1, octaves=4):
        n = pnoise(self.h, self.w, cells, seed, octaves)
        self.a[..., :3] *= (1 - amount / 2 + amount * n)[..., None]

    def clamp(self):
        np.clip(self.a, 0, 1, out=self.a)
        out = self.a.view(LitArray)
        out.lit = self.lit
        return out


class LitArray(np.ndarray):
    """ndarray that carries a canvas's night-light mask into Atlas.add()."""
    lit = None

    def __array_finalize__(self, obj):
        self.lit = getattr(obj, "lit", None)


# ============================================================== atlas

class Atlas:
    """Shelf-packed 2048x2048 atlas. Region rects are stored with a top-left origin
    (glTF UV convention: u right, v down)."""

    def __init__(self, category):
        self.cat = category
        self.img = np.zeros((ATLAS, ATLAS, 4), np.float32)
        self.img[..., 3] = 1.0
        self.regions = {}
        self.x = self.y = self.row_h = 0
        # night atlas: same UV layout, black except lit windows and light lenses
        self.night = np.zeros((ATLAS, ATLAS, 4), np.float32)
        self.night[..., 3] = 1.0

    @staticmethod
    def _pad(arr, pad, pad_mode):
        if pad_mode == "transparent":
            return np.pad(arr, ((pad, pad), (pad, pad), (0, 0)), mode="constant")
        return np.pad(arr, ((pad, pad), (pad, pad), (0, 0)), mode=pad_mode)

    def add(self, name, arr, kind="fit", pad=8, tile_m=None, pad_mode="wrap", **meta):
        lit = getattr(arr, "lit", None)
        arr = np.clip(np.asarray(arr, np.float32), 0, 1)
        h, w = arr.shape[:2]
        W, H = w + 2 * pad, h + 2 * pad
        if self.x + W > ATLAS:
            self.x, self.y, self.row_h = 0, self.y + self.row_h, 0
        if self.y + H > ATLAS:
            raise RuntimeError("atlas %s overflow at region %s" % (self.cat, name))
        if pad_mode == "transparent":
            padded = self._pad(arr, pad, "transparent")
        else:
            padded = self._pad(arr, pad, pad_mode)
        self.img[self.y:self.y + H, self.x:self.x + W] = padded
        night = None
        if meta.get("emissive"):
            night = arr.copy()
            meta["night"] = "emissive"
        elif lit is not None and lit.max() > 0:
            night = np.zeros_like(arr)
            night[..., :3] = np.asarray(NIGHT_WINDOW, np.float32) * lit[..., None]
            night[..., 3] = 1
            meta["night"] = "lit_windows"
        if night is not None:
            npad = self._pad(night, pad, "edge" if pad_mode == "transparent" else pad_mode)
            npad[..., 3] = 1
            self.night[self.y:self.y + H, self.x:self.x + W] = npad
        r = {"px": [self.x + pad, self.y + pad, w, h], "kind": kind, "pad_px": pad}
        if tile_m:
            r["tile_m"] = [float(tile_m[0]), float(tile_m[1])]
        r.update(meta)
        self.regions[name] = r
        self.x += W
        self.row_h = max(self.row_h, H)
        return r

    def put(self, name, arr):
        """Replace the pixels of an existing region (same size) e.g. rendered impostors."""
        r = self.regions[name]
        x, y, w, h = r["px"]
        pad = r["pad_px"]
        arr = np.clip(np.asarray(arr, np.float32), 0, 1)
        assert arr.shape[:2] == (h, w), (name, arr.shape, (h, w))
        self.img[y - pad:y + h + pad, x - pad:x + w + pad] = 0
        self.img[y:y + h, x:x + w] = arr

    def swatches(self, colors, size=24, pad=4):
        for name, c in colors.items():
            a = np.zeros((size, size, 4), np.float32)
            a[..., :3] = c
            a[..., 3] = 1
            self.add(name, a, kind="swatch", pad=pad, pad_mode="edge", color=[round(float(v), 4) for v in c])

    def json(self):
        regs = {}
        for k, r in self.regions.items():
            x, y, w, h = r["px"]
            d = dict(r)
            d["uv"] = [round(x / ATLAS, 6), round(y / ATLAS, 6), round((x + w) / ATLAS, 6), round((y + h) / ATLAS, 6)]
            regs[k] = d
        return {
            "category": self.cat,
            "image": self.cat + ".png",
            "size": [ATLAS, ATLAS],
            "uv_convention": "glTF: origin top-left, u right, v down. uv = [u0, v0, u1, v1].",
            "kinds": {
                "swatch": "flat colour; meshes sample the centre",
                "fit": "image stretched over one face/part",
                "tile": "seamless in u and v; tile_m = [metres per tile horizontally, vertically]. Sample with uv = rect.xy + fract(p / tile_m) * rect.wh",
                "impostor": "billboard RGBA render of a tree, straight alpha, bottom edge = ground",
            },
            "padding_note": "Each region is surrounded by pad_px pixels of wrapped (tile) or edge-extended content to limit mip bleeding.",
            "regions": regs,
            "night_image": (self.cat + "_night.png") if self.has_night() else None,
            "night_note": ("Optional night/emissive atlas with the same UV layout as the day atlas: black except lit "
                           "windows and light lenses. Add it on top of the lit day colour at night: "
                           "rgb = day * ambient + night * night_intensity.") if self.has_night() else None,
            "emissive_regions": sorted(k for k, r in self.regions.items() if r.get("night") == "emissive"),
            "lit_window_regions": sorted(k for k, r in self.regions.items() if r.get("night") == "lit_windows"),
        }

    def has_night(self):
        return any(r.get("night") for r in self.regions.values())

    def save(self):
        os.makedirs(ATLAS_DIR, exist_ok=True)
        png = os.path.join(ATLAS_DIR, self.cat + ".png")
        save_png(self.img, png)
        npng = os.path.join(ATLAS_DIR, self.cat + "_night.png")
        if self.has_night():
            save_png(self.night, npng, alpha=False)
        elif os.path.exists(npng):
            os.remove(npng)
        with open(os.path.join(ATLAS_DIR, self.cat + ".json"), "w") as f:
            json.dump(self.json(), f, indent=1, sort_keys=True)
        return png


def save_png(arr, path, alpha=True):
    h, w = arr.shape[:2]
    name = "__tmp_save"
    if name in bpy.data.images:
        bpy.data.images.remove(bpy.data.images[name])
    img = bpy.data.images.new(name, w, h, alpha=alpha)
    img.pixels.foreach_set(np.ascontiguousarray(np.clip(arr[::-1], 0, 1)).ravel())
    img.filepath_raw = path
    img.file_format = "PNG"
    img.save()
    bpy.data.images.remove(img)


def load_png(path):
    img = bpy.data.images.load(path)
    w, h = img.size
    a = np.empty(w * h * 4, np.float32)
    img.pixels.foreach_get(a)
    bpy.data.images.remove(img)
    return a.reshape(h, w, 4)[::-1].copy()


def load_regions(cat):
    with open(os.path.join(ATLAS_DIR, cat + ".json")) as f:
        return json.load(f)["regions"]


# ============================================================== mesh builder

class Tex:
    """Texture mapping spec: region name plus optional tile size in metres along the
    face's s (horizontal) and t (vertical) axes. None = fit the region to the face."""

    def __init__(self, name, tw=None, th=None):
        self.name, self.tw, self.th = name, tw, th


def S(name):
    return Tex(name)


def T(name, tw, th=None):
    return Tex(name, tw, th)


def _uv(r, s, t):
    if r["kind"] == "swatch":
        s = t = 0.5
    x, y, w, h = r["px"]
    s = min(max(s, 0.0), 1.0)
    t = min(max(t, 0.0), 1.0)
    return ((x + s * w) / ATLAS, 1.0 - (y + (1.0 - t) * h) / ATLAS)  # Blender UV (v up)


def _breaks(L, tile, off):
    if tile is None or L <= 1e-9:
        return [(0.0, 1.0, 0.0, 1.0)]
    out, a, end = [], off, off + L
    while a < end - 1e-6:
        k = math.floor(a / tile + 1e-9)
        b = min((k + 1) * tile, end)
        if b - a > 1e-6:
            out.append(((a - off) / L, (b - off) / L, (a - k * tile) / tile, (b - k * tile) / tile))
        a = b
    return out


def _newell(pts):
    n = Vector((0, 0, 0))
    for i in range(len(pts)):
        a, b = pts[i], pts[(i + 1) % len(pts)]
        n.x += (a.y - b.y) * (a.z + b.z)
        n.y += (a.z - b.z) * (a.x + b.x)
        n.z += (a.x - b.x) * (a.y + b.y)
    return n


def _clip_poly(poly, axis, val, keep_greater):
    out = []
    n = len(poly)
    for i in range(n):
        a, b = poly[i], poly[(i + 1) % n]
        ina = (a[axis] >= val) if keep_greater else (a[axis] <= val)
        inb = (b[axis] >= val) if keep_greater else (b[axis] <= val)
        if ina:
            out.append(a)
        if ina != inb:
            t = (val - a[axis]) / (b[axis] - a[axis])
            out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
    return out


MAT_BASE, MAT_EMISSIVE, MAT_CUTOUT = 0, 1, 2


class MB:
    def __init__(self, regions):
        self.R = regions
        self.V, self.F = [], []
        self.M = [Matrix.Identity(4)]

    @contextmanager
    def xf(self, m):
        self.M.append(self.M[-1] @ m)
        try:
            yield
        finally:
            self.M.pop()

    def tris(self):
        return sum(len(f[0]) - 2 for f in self.F)

    def face(self, pts, uvs, mat=MAT_BASE, out=None):
        m = self.M[-1]
        P = [m @ Vector(p) for p in pts]
        # drop consecutive duplicates (degenerate quads at poles)
        keep = []
        for i, p in enumerate(P):
            if all((p - P[j]).length > 1e-7 for j in keep):
                keep.append(i)
        if len(keep) < 3:
            return
        P = [P[i] for i in keep]
        uvs = [uvs[i] for i in keep]
        if out is not None:
            o = m.to_3x3() @ Vector(out)
            if _newell(P).dot(o) < 0:
                P, uvs = P[::-1], uvs[::-1]
        base = len(self.V)
        self.V.extend(P)
        self.F.append((list(range(base, base + len(P))), list(uvs), mat))

    # ---- planar primitives
    def quad(self, c00, c10, c11, c01, tex, mat=MAT_BASE, s0=0.0, t0=0.0, out=None):
        """Bilinear patch c00 (s=0,t=0) .. c11. Tiled textures are split at tile borders."""
        c00, c10, c11, c01 = map(Vector, (c00, c10, c11, c01))
        r = self.R[tex.name]
        if r["kind"] == "swatch":
            self.face([c00, c10, c11, c01], [_uv(r, .5, .5)] * 4, mat, out)
            return
        Ls = ((c10 - c00).length + (c11 - c01).length) / 2
        Lt = ((c01 - c00).length + (c11 - c10).length) / 2

        def P(s, t):
            return c00.lerp(c10, s).lerp(c01.lerp(c11, s), t)
        for a0, a1, fa0, fa1 in _breaks(Ls, tex.tw, s0):
            for b0, b1, fb0, fb1 in _breaks(Lt, tex.th, t0):
                self.face([P(a0, b0), P(a1, b0), P(a1, b1), P(a0, b1)],
                          [_uv(r, fa0, fb0), _uv(r, fa1, fb0), _uv(r, fa1, fb1), _uv(r, fa0, fb1)], mat, out)

    def planar(self, poly2, origin, su, tv, tex, mat=MAT_BASE, out=None, s0=0.0, t0=0.0):
        """Convex polygon given in 2D (s,t) metres on the plane origin + s*su + t*tv.
        Tiled textures are clipped into per-tile cells."""
        origin, su, tv = Vector(origin), Vector(su).normalized(), Vector(tv).normalized()
        r = self.R[tex.name]
        ss = [p[0] for p in poly2]
        ts = [p[1] for p in poly2]
        smin, smax, tmin, tmax = min(ss), max(ss), min(ts), max(ts)

        def W(p):
            return origin + su * p[0] + tv * p[1]
        if r["kind"] == "swatch":
            self.face([W(p) for p in poly2], [_uv(r, .5, .5)] * len(poly2), mat, out)
            return
        tw = tex.tw or (smax - smin)
        th = tex.th or (tmax - tmin)
        so = (s0 - smin) if tex.tw is None else s0
        to = (t0 - tmin) if tex.th is None else t0
        i0 = math.floor((smin + so) / tw + 1e-9)
        i1 = math.ceil((smax + so) / tw - 1e-9)
        j0 = math.floor((tmin + to) / th + 1e-9)
        j1 = math.ceil((tmax + to) / th - 1e-9)
        for i in range(i0, max(i1, i0 + 1)):
            for j in range(j0, max(j1, j0 + 1)):
                c = list(poly2)
                c = _clip_poly(c, 0, i * tw - so, True) if c else c
                c = _clip_poly(c, 0, (i + 1) * tw - so, False) if c else c
                c = _clip_poly(c, 1, j * th - to, True) if c else c
                c = _clip_poly(c, 1, (j + 1) * th - to, False) if c else c
                if len(c) < 3:
                    continue
                uvs = [_uv(r, (p[0] + so) / tw - i, (p[1] + to) / th - j) for p in c]
                self.face([W(p) for p in c], uvs, mat, out)

    def box(self, x0, y0, z0, x1, y1, z1, tex, skip=(), mat=MAT_BASE):
        # a bottom face may only be dropped when it sits on the ground; floating boxes stay closed
        if "nz" in skip and z0 > 0.01:
            skip = tuple(s for s in skip if s != "nz")
        t = tex if isinstance(tex, dict) else {}
        g = (lambda k: t.get(k, t.get("side", t.get("all", next(iter(t.values())))))) if t else (lambda k: tex)
        if "ny" not in skip:
            self.quad((x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1), g("ny"), mat, out=(0, -1, 0))
        if "py" not in skip:
            self.quad((x1, y1, z0), (x0, y1, z0), (x0, y1, z1), (x1, y1, z1), g("py"), mat, out=(0, 1, 0))
        if "px" not in skip:
            self.quad((x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1), g("px"), mat, out=(1, 0, 0))
        if "nx" not in skip:
            self.quad((x0, y1, z0), (x0, y0, z0), (x0, y0, z1), (x0, y1, z1), g("nx"), mat, out=(-1, 0, 0))
        if "pz" not in skip:
            self.quad((x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1), g("pz") if t else tex, mat, out=(0, 0, 1))
        if "nz" not in skip:
            self.quad((x0, y1, z0), (x1, y1, z0), (x1, y0, z0), (x0, y0, z0), g("nz") if t else tex, mat, out=(0, 0, -1))

    # ---- revolved / lofted primitives
    def loft(self, rings, seg, tex, a0=0.0, a1=2 * math.pi, cap_bot=None, cap_top=None, mat=MAT_BASE,
             seg_per_tile=None, inside=False, cap_mat=None, sx=1.0, sy=1.0, phase=0.0):
        """rings: [(cx, cy, z, r)] listed bottom->top along the OUTSIDE surface.
        Normals face outward (inward if inside=True)."""
        r_ = self.R[tex.name]
        cum = [0.0]
        for i in range(1, len(rings)):
            a, b = rings[i - 1], rings[i]
            cum.append(cum[-1] + math.sqrt((b[0] - a[0]) ** 2 + (b[1] - a[1]) ** 2 + (b[2] - a[2]) ** 2 + (b[3] - a[3]) ** 2))
        total = cum[-1] or 1.0
        angs = [phase + a0 + (a1 - a0) * j / seg for j in range(seg + 1)]

        def P(i, j):
            cx, cy, z, r = rings[i]
            return (cx + sx * r * math.cos(angs[j]), cy + sy * r * math.sin(angs[j]), z)
        for i in range(len(rings) - 1):
            if tex.th:
                ta = cum[i] / tex.th
                k = math.floor(ta + 1e-6)
                fa, fb = ta - k, min(cum[i + 1] / tex.th - k, 1.0)
            else:
                fa, fb = cum[i] / total, cum[i + 1] / total
            for j in range(seg):
                if seg_per_tile:
                    k = seg_per_tile
                    sa, sb = (j % k) / k, (j % k + 1) / k
                else:
                    sa, sb = j / seg, (j + 1) / seg
                pts = [P(i, j), P(i, j + 1), P(i + 1, j + 1), P(i + 1, j)]
                uvs = [_uv(r_, sa, fa), _uv(r_, sb, fa), _uv(r_, sb, fb), _uv(r_, sa, fb)]
                if inside:
                    pts, uvs = pts[::-1], uvs[::-1]
                self.face(pts, uvs, mat)
        closed = abs(abs(a1 - a0) - 2 * math.pi) < 1e-6
        cm = mat if cap_mat is None else cap_mat
        if closed and cap_bot is not None and rings[0][3] > 1e-6:
            rc = self.R[cap_bot.name]
            pts = [P(0, j) for j in range(seg)][::-1]
            uvs = [_uv(rc, .5 + .5 * math.cos(angs[j]), .5 + .5 * math.sin(angs[j])) for j in range(seg)][::-1]
            self.face(pts, uvs, cm)
        if closed and cap_top is not None and rings[-1][3] > 1e-6:
            rc = self.R[cap_top.name]
            n = len(rings) - 1
            pts = [P(n, j) for j in range(seg)]
            uvs = [_uv(rc, .5 + .5 * math.cos(angs[j]), .5 + .5 * math.sin(angs[j])) for j in range(seg)]
            self.face(pts, uvs, cm)

    def lathe(self, prof, seg, tex, cx=0.0, cy=0.0, **kw):
        """prof: [(r, z)] bottom->top along the outside."""
        self.loft([(cx, cy, z, r) for r, z in prof], seg, tex, **kw)

    def tube(self, p0, p1, r, seg, tex, caps=False, mat=MAT_BASE, cap_tex=None, cap_mat=None, r1=None, **kw):
        p0, p1 = Vector(p0), Vector(p1)
        d = p1 - p0
        L = d.length
        q = d.normalized().to_track_quat("Z", "Y" if abs(d.normalized().y) < 0.99 else "X")
        M = Matrix.Translation(p0) @ q.to_matrix().to_4x4()
        ct = (cap_tex or tex) if caps else None
        with self.xf(M):
            self.lathe([(r, 0.0), (r if r1 is None else r1, L)], seg, tex, cap_bot=ct, cap_top=ct, mat=mat, cap_mat=cap_mat, **kw)

    def beam(self, p0, p1, w, tex, mat=MAT_BASE):
        """Square-section strut (4 sides, no caps): 8 triangles."""
        self.tube(p0, p1, w * 0.7071, 4, tex, mat=mat, phase=math.pi / 4)

    def prism(self, poly, z0, z1, side_tex, top_tex=None, bot_tex=None, mat=MAT_BASE, top_mat=None):
        """Vertical extrusion of a convex/concave polygon (x,y) listed CCW from above."""
        area = sum(poly[i][0] * poly[(i + 1) % len(poly)][1] - poly[(i + 1) % len(poly)][0] * poly[i][1] for i in range(len(poly)))
        if area < 0:
            poly = poly[::-1]
        s = 0.0
        for i in range(len(poly)):
            a, b = poly[i], poly[(i + 1) % len(poly)]
            L = math.hypot(b[0] - a[0], b[1] - a[1])
            outv = (b[1] - a[1], -(b[0] - a[0]), 0)
            self.quad((a[0], a[1], z0), (b[0], b[1], z0), (b[0], b[1], z1), (a[0], a[1], z1), side_tex, mat, s0=s, out=outv)
            s += L
        for tex, z, up in ((top_tex, z1, True), (bot_tex, z0, False)):
            if tex is None:
                continue
            r = self.R[tex.name]
            xs = [p[0] for p in poly]
            ys = [p[1] for p in poly]
            w = max(max(xs) - min(xs), 1e-6)
            h = max(max(ys) - min(ys), 1e-6)
            uvs = [_uv(r, (p[0] - min(xs)) / w, (p[1] - min(ys)) / h) for p in poly]
            pts = [(p[0], p[1], z) for p in poly]
            self.face(pts, uvs, top_mat if top_mat is not None else mat, out=(0, 0, 1 if up else -1))

    def xprism(self, prof_yz, x0, x1, edge_tex, side_tex, mat=MAT_BASE, edge_texs=None):
        """Extrude a side-profile polygon (y,z) across X from x0 to x1 (vehicles)."""
        area = sum(prof_yz[i][0] * prof_yz[(i + 1) % len(prof_yz)][1] - prof_yz[(i + 1) % len(prof_yz)][0] * prof_yz[i][1] for i in range(len(prof_yz)))
        if area < 0:
            prof_yz = prof_yz[::-1]
            if edge_texs:
                n = len(edge_texs)
                edge_texs = [edge_texs[(n - 2 - i) % n] for i in range(n)]
        n = len(prof_yz)
        for i in range(n):
            a, b = prof_yz[i], prof_yz[(i + 1) % n]
            outv = (0, b[1] - a[1], -(b[0] - a[0]))
            tex = edge_texs[i] if edge_texs else edge_tex
            self.quad((x1, a[0], a[1]), (x1, b[0], b[1]), (x0, b[0], b[1]), (x0, a[0], a[1]), tex, mat, out=outv)
        ys = [p[0] for p in prof_yz]
        zs = [p[1] for p in prof_yz]
        r = self.R[side_tex.name]
        w = max(ys) - min(ys)
        h = max(zs) - min(zs)
        for x, sgn in ((x1, 1), (x0, -1)):
            # u runs front(-y)->back on the +x side and back->front on the -x side (mirrored)
            uvs = [_uv(r, ((p[0] - min(ys)) / w) if sgn > 0 else (1 - (p[0] - min(ys)) / w), (p[1] - min(zs)) / h) for p in prof_yz]
            self.face([(x, p[0], p[1]) for p in prof_yz], uvs, mat, out=(sgn, 0, 0))

    def blob(self, center, radius, tex, subdiv=1, scale=(1, 1, 1), jitter=0.12, seed=0, mat=MAT_BASE, tile=2.0):
        """Jittered icosphere (canopy lumps, radome). Per-face planar UVs inside the region."""
        bm = bmesh.new()
        bmesh.ops.create_icosphere(bm, subdivisions=subdiv + 1, radius=1.0)  # Blender: 1 = icosahedron
        rng = np.random.default_rng(seed)
        bm.verts.ensure_lookup_table()
        jit = {v.index: 1.0 + jitter * (rng.random() * 2 - 1) for v in bm.verts}
        r = self.R[tex.name]
        c = Vector(center)
        for f in bm.faces:
            pts = [c + Vector((v.co.x * scale[0], v.co.y * scale[1], v.co.z * scale[2])) * radius * jit[v.index] for v in f.verts]
            n = _newell(pts).normalized()
            e1 = (pts[1] - pts[0]).normalized()
            e2 = n.cross(e1)
            loc = [((p - pts[0]).dot(e1), (p - pts[0]).dot(e2)) for p in pts]
            mn = (min(l[0] for l in loc), min(l[1] for l in loc))
            ext = max(max(l[0] for l in loc) - mn[0], max(l[1] for l in loc) - mn[1], 1e-6)
            sc = 1.0 / max(ext, tile)
            off = (rng.random() * (1 - ext * sc), rng.random() * (1 - ext * sc))
            uvs = [_uv(r, off[0] + (l[0] - mn[0]) * sc, off[1] + (l[1] - mn[1]) * sc) for l in loc]
            self.face(pts, uvs, mat, out=n)
        bm.free()

    def sweep(self, path, prof, texs, mat=MAT_BASE, closed=False):
        """Sweep a wall profile [(d, z)] (d = outward offset) along a plan path [(x,y)]
        traversed counter-clockwise around the building (outside on the right).
        texs[k] maps profile edge k. Miter joints at path corners."""
        n = len(path)
        segs = n if closed else n - 1
        nrm = []
        for i in range(segs):
            a, b = Vector((*path[i], 0)), Vector((*path[(i + 1) % n], 0))
            e = (b - a).normalized()
            nrm.append(Vector((e.y, -e.x, 0)))
        miter = []
        for i in range(n):
            if not closed and i == 0:
                miter.append(nrm[0])
            elif not closed and i == n - 1:
                miter.append(nrm[-1])
            else:
                n1, n2 = nrm[(i - 1) % segs], nrm[i % segs]
                m = (n1 + n2).normalized()
                miter.append(m / max(m.dot(n1), 0.2))

        def W(i, d, z):
            return Vector((path[i % n][0], path[i % n][1], 0)) + miter[i % n] * d + Vector((0, 0, z))
        for k in range(len(prof) - 1):
            (d0, z0), (d1, z1) = prof[k], prof[k + 1]
            s = 0.0
            for i in range(segs):
                c00, c10 = W(i, d0, z0), W(i + 1, d0, z0)
                c01, c11 = W(i, d1, z1), W(i + 1, d1, z1)
                self.quad(c00, c10, c11, c01, texs[k], mat, s0=s)
                s += ((c10 - c00).length + (c11 - c01).length) / 2


# ============================================================== blender scene / materials / export

def reset_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def make_materials(cat):
    """Three shared materials per category, all sampling the category atlas."""
    png = os.path.join(ATLAS_DIR, cat + ".png")
    img = bpy.data.images.load(png, check_existing=True)
    mats = []
    for suffix in ("", "_emissive", "_cutout"):
        name = "kit_" + cat + suffix
        m = bpy.data.materials.get(name) or bpy.data.materials.new(name)
        m.use_nodes = True
        nt = m.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
        tex = nt.nodes.new("ShaderNodeTexImage")
        tex.image = img
        tex.interpolation = "Linear"
        tex.extension = "EXTEND"
        nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
        bsdf.inputs["Metallic"].default_value = 0.0
        bsdf.inputs["Roughness"].default_value = ROUGHNESS
        if suffix == "_emissive":
            nt.links.new(tex.outputs["Color"], bsdf.inputs["Emission Color"])
            bsdf.inputs["Emission Strength"].default_value = 1.0
        if suffix == "_cutout":
            rnd = nt.nodes.new("ShaderNodeMath")
            rnd.operation = "ROUND"
            nt.links.new(tex.outputs["Alpha"], rnd.inputs[0])
            nt.links.new(rnd.outputs[0], bsdf.inputs["Alpha"])
            m.blend_method = "CLIP"
            m.use_backface_culling = False
        else:
            m.use_backface_culling = True
        nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
        mats.append(m)
    return mats


def to_object(mb, name, mats, location=(0, 0, 0)):
    me = bpy.data.meshes.new(name)
    verts = [tuple(v) for v in mb.V]
    faces = [f[0] for f in mb.F]
    me.from_pydata(verts, [], faces)
    uvl = me.uv_layers.new(name="UVMap")
    used = sorted({f[2] for f in mb.F})
    remap = {old: new for new, old in enumerate(used)}
    for i in used:
        me.materials.append(mats[i])
    for poly, f in zip(me.polygons, mb.F):
        poly.material_index = remap[f[2]]
        for li, uv in zip(poly.loop_indices, f[1]):
            uvl.data[li].uv = uv
    bm = bmesh.new()
    bm.from_mesh(me)
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-5)
    bm.to_mesh(me)
    bm.free()
    for p in me.polygons:
        p.use_smooth = True
    me.set_sharp_from_angle(angle=SMOOTH_ANGLE)
    me.validate()
    ob = bpy.data.objects.new(name, me)
    ob.location = location
    bpy.context.scene.collection.objects.link(ob)
    return ob


def export_glb(objs, path, cat):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    for o in bpy.context.scene.objects:
        o.select_set(False)
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    bpy.ops.export_scene.gltf(
        filepath=path, export_format="GLB", use_selection=True, export_yup=True, export_apply=True,
        export_texcoords=True, export_normals=True, export_tangents=False, export_materials="EXPORT",
        export_image_format="AUTO", export_animations=False, export_cameras=False, export_lights=False,
        export_extras=False, export_skins=False, export_morph=False)
    glbutil.flatten_single(path, cat, ROUGHNESS, name=os.path.splitext(os.path.basename(path))[0])
    return glbutil.glb_stats(path)


def build_asset(cat, name, parts, lod):
    """parts: list of (node_name, MB, location). Returns (path, stats)."""
    mats = make_materials(cat)
    objs = [to_object(mb, node, mats, loc) for node, mb, loc in parts]
    path = os.path.join(KIT, cat, "%s_%s.glb" % (name, lod))
    st = export_glb(objs, path, cat)
    for o in objs:
        me = o.data
        bpy.data.objects.remove(o)
        bpy.data.meshes.remove(me)
    return path, st


def footprint(st):
    lo, hi = st["min"], st["max"]
    return {"x": round(hi[0] - lo[0], 3), "z": round(hi[2] - lo[2], 3), "height": round(hi[1] - lo[1], 3)}


def recenter_offset(path):
    """Offset that puts the footprint (x/z bbox) centre on the origin and the lowest point on y=0."""
    _, lo, hi = glbutil.single_info(path)
    return [round(-(lo[0] + hi[0]) / 2, 4) + 0.0, round(-lo[1], 4) + 0.0, round(-(lo[2] + hi[2]) / 2, 4) + 0.0]


def apply_offset(path, cat, off):
    if any(abs(v) > 1e-6 for v in off):
        glbutil.translate_single(path, cat, ROUGHNESS, off)
    return glbutil.glb_stats(path)


def run_assets(cat, specs):
    """specs: list of dicts {name, build(R, lod)->parts, tags, anchor, notes, type, forward, extra}.
    Builds lod0/lod1 as single-mesh GLBs, re-centres both with the LOD0 offset (footprint centre on the
    origin, min y = 0), checks budgets (refuses over-budget) and returns manifest entries."""
    R = load_regions(cat)
    entries = []
    for sp in specs:
        e = {"id": sp["name"], "name": sp["name"], "category": cat, "type": sp.get("type", "model"),
             "anchor": "ground_center", "front": "+Z", "tags": sp.get("tags", [])}
        off = None
        tris = {}
        for lod in ("lod0", "lod1"):
            parts = sp["build"](R, 0 if lod == "lod0" else 1)
            path, st = build_asset(cat, sp["name"], parts, lod)
            if sp.get("yaw180"):
                glbutil.yaw180_single(path, cat, ROUGHNESS)
            if off is None:
                off = recenter_offset(path)
            st = apply_offset(path, cat, off)
            tris[lod] = st["tris"]
            e[lod] = {"path": os.path.relpath(path, KIT)}
        e["_offset"] = off
        cap = 300 if e["type"] == "tree" else 1500
        if tris["lod0"] > cap or tris["lod1"] > 0.25 * tris["lod0"]:
            raise SystemExit("BUDGET FAIL %s: %s (cap %d, lod1 <= %.0f)" % (sp["name"], tris, cap, 0.25 * tris["lod0"]))
        legacy = sp.get("anchor", "ground_center")
        if any(abs(v) > 1e-3 for v in off):
            e["design_origin_m"] = off
        if legacy != "ground_center":
            e["design_anchor"] = legacy
            e.setdefault("attach_points_m", {})[legacy] = off
        if sp.get("notes"):
            e["notes"] = sp["notes"]
            if "design_origin_m" in e and re.search(r"[xyz] ?= ?[-+]|\(-?\d", sp["notes"]):
                e["notes"] += " Coordinates quoted in these notes are relative to the design origin (design_origin_m)."
        if sp.get("extra"):
            ex = json.loads(json.dumps(sp["extra"]))
            sg = -1 if sp.get("yaw180") else 1
            for k, p in ex.get("attach_points_m", {}).items():
                q = [sg * p[0], p[1], sg * p[2]]
                ex["attach_points_m"][k] = [round(q[i] + off[i], 4) + 0.0 for i in range(3)]
            e.setdefault("attach_points_m", {}).update(ex.pop("attach_points_m", {}))
            e.update(ex)
        if not e.get("attach_points_m"):
            e.pop("attach_points_m", None)
        entries.append(e)
        print("  built %-24s lod0=%5d lod1=%4d  offset=%s" % (sp["name"], tris["lod0"], tris["lod1"], off))
    return entries


def update_manifest(cat, entries):
    """Merge this category's entries, then re-measure every file (tris, bytes, bounds, emissive regions)."""
    import kitmanifest
    path = os.path.join(KIT, "manifest.json")
    man = {"assets": [], "facade_sets": []}
    if os.path.exists(path):
        with open(path) as f:
            man = json.load(f)
    clean = []
    for e in entries:
        e = {k: v for k, v in e.items() if not k.startswith("_")}
        clean.append(e)
    man["assets"] = [a for a in man.get("assets", []) if a["category"] != cat and "lod0" in a] + [e for e in clean if e["type"] != "facade_set"]
    man["facade_sets"] = [a for a in man.get("facade_sets", []) if a["category"] != cat] + [e for e in clean if e["type"] == "facade_set"]
    with open(path, "w") as f:
        json.dump(man, f, indent=1)
    kitmanifest.finalize(KIT)
    return path
