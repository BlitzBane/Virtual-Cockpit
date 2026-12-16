#!/usr/bin/env python3
"""Section 5 terrain detail: seamless 1024x1024 albedo + tangent-space normal maps.

All maps are generated procedurally from periodic functions, so every texture tiles exactly:
  * spectral noise: white noise filtered in the Fourier domain (periodic by construction)
  * periodic Worley (cellular) noise with wrapped feature points
  * integer-frequency sine waves (furrows, streets, ripples) warped by periodic noise
Normals are derived from a periodic height field with wrapped central differences and encoded in the
OpenGL convention (Y+): R = 0.5 - 0.5*dh/dx, G = 0.5 + 0.5*dh/dy_image (green > 128 on the upper side
of a bump), B = +Z.

Usage: python3 tools/assets2/terrain_detail.py [--out assets/terrain] [--only name,...]
"""
import argparse, json, os, sys, time
import numpy as np
from PIL import Image

N = 1024
SEED = 5050

# ----------------------------------------------------------------------------- periodic noise
_FY = np.fft.fftfreq(N)[:, None] * N
_FX = np.fft.fftfreq(N)[None, :] * N
_YY, _XX = np.mgrid[0:N, 0:N].astype(np.float64)


def spectral(rng, beta=2.0, f_lo=0.0, f_hi=None, stretch=1.0, angle=0.0, band=None):
    """Periodic Gaussian noise with power spectrum ~ f^-beta, optional band limits/anisotropy.
    stretch > 1 stretches features along the direction given by angle (radians)."""
    F = np.fft.fft2(rng.standard_normal((N, N)))
    ca, sa = np.cos(angle), np.sin(angle)
    u = (ca * _FX + sa * _FY) / stretch
    v = (-sa * _FX + ca * _FY) * stretch
    f = np.sqrt(u * u + v * v)
    f[0, 0] = 1.0
    amp = f ** (-beta / 2.0)
    if f_lo > 0:
        amp *= 1.0 - np.exp(-(f / f_lo) ** 4)
    if f_hi is not None:
        amp *= np.exp(-(f / f_hi) ** 2)
    if band is not None:
        c, wd = band
        amp *= np.exp(-((f - c) ** 2) / (2 * wd * wd))
    amp[0, 0] = 0.0
    out = np.fft.ifft2(F * amp).real
    out -= out.mean()
    return out / (out.std() + 1e-12)


def blur(x, sigma):
    if sigma <= 0:
        return x
    k = np.exp(-2 * np.pi ** 2 * sigma ** 2 * (_FX ** 2 + _FY ** 2) / N ** 2)
    return np.fft.ifft2(np.fft.fft2(x) * k).real


def norm01(x, lo=0.2, hi=99.8):
    a, b = np.percentile(x, lo), np.percentile(x, hi)
    return np.clip((x - a) / (b - a + 1e-12), 0, 1)


def smoothstep(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def worley(rng, cells, jitter=1.0, stretch=1.0, angle=0.0, want_edge=False):
    """Periodic Worley noise on a cells x cells lattice. Returns F1, F2 (cell units, metric stretched by
    'stretch' along 'angle'), nearest-feature id, and optionally the distance to the cell border."""
    cx = cy = cells
    px = (rng.random((cy, cx)) - 0.5) * jitter + 0.5
    py = (rng.random((cy, cx)) - 0.5) * jitter + 0.5
    ca, sa = np.cos(angle), np.sin(angle)
    gx = (ca * _XX + sa * _YY) / N * cx
    gy = (-sa * _XX + ca * _YY) / N * cy
    ix = np.floor(gx).astype(int)
    iy = np.floor(gy).astype(int)
    f1 = np.full((N, N), 1e9)
    f2 = np.full((N, N), 1e9)
    fid = np.zeros((N, N), np.int64)
    offs = []
    for dy in (-2, -1, 0, 1, 2):
        for dx in (-2, -1, 0, 1, 2):
            cxn = (ix + dx) % cx
            cyn = (iy + dy) % cy
            qx = ix + dx + px[cyn, cxn]
            qy = iy + dy + py[cyn, cxn]
            vx, vy = (gx - qx) * stretch, (gy - qy) / stretch
            d = np.sqrt(vx * vx + vy * vy)
            closer = d < f1
            f2 = np.where(closer, f1, np.minimum(f2, d))
            fid = np.where(closer, cyn * cx + cxn, fid)
            f1 = np.where(closer, d, f1)
            offs.append((qx, qy, vx, vy, cyn * cx + cxn))
    if not want_edge:
        return f1, f2, fid
    # distance to the Voronoi border: min over other sites of the perpendicular distance to the
    # bisector between the nearest site and that site
    edge = np.full((N, N), 1e9)
    # recompute nearest site position
    nx_ = np.zeros((N, N)); ny_ = np.zeros((N, N))
    for qx, qy, vx, vy, ids in offs:
        m = ids == fid
        nx_ = np.where(m, qx, nx_); ny_ = np.where(m, qy, ny_)
    for qx, qy, vx, vy, ids in offs:
        other = ids != fid
        wx, wy = (qx - nx_) * stretch, (qy - ny_) / stretch
        wl = np.sqrt(wx * wx + wy * wy) + 1e-12
        # midpoint between nearest and this site; distance from sample to the bisector plane
        mx, my = (nx_ + qx) / 2, (ny_ + qy) / 2
        # sample position in metric: recover from gx,gy
        sx = (gx - mx) * stretch; sy = (gy - my) / stretch
        dperp = np.abs(sx * wx / wl + sy * wy / wl)
        edge = np.where(other, np.minimum(edge, dperp), edge)
    return f1, f2, fid, edge


def cell_rand(rng, fid, cells):
    return rng.random(cells * cells)[fid]


def warp(x, wx, wy, amp):
    sx = (_XX + amp * wx) % N
    sy = (_YY + amp * wy) % N
    x0 = np.floor(sx).astype(int); y0 = np.floor(sy).astype(int)
    tx = sx - x0; ty = sy - y0
    x1 = (x0 + 1) % N; y1 = (y0 + 1) % N
    return (x[y0, x0] * (1 - tx) * (1 - ty) + x[y0, x1] * tx * (1 - ty)
            + x[y1, x0] * (1 - tx) * ty + x[y1, x1] * tx * ty)


def grating(rng, kx, ky, warp_amp=0.0, warp_scale=3.0):
    """sin(2 pi (kx x + ky y)/N) with integer wave numbers (periodic), warped by periodic noise."""
    ph = kx * _XX / N + ky * _YY / N
    if warp_amp:
        ph = ph + warp_amp * spectral(rng, 2.2, f_lo=warp_scale * 0.4, f_hi=warp_scale * 4) / 6.0
    return np.sin(2 * np.pi * ph)


def dome(f1, r, p=2.0):
    t = np.clip(1 - (f1 / r) ** p, 0, 1)
    return t ** (1.0 / p) if p != 2.0 else np.sqrt(t)


def stamps(rng, cells, r_lo, r_hi, keep=1.0, irregular=0.12, profile="dome", stretch=1.0, angle=0.0,
           harmonics=(2, 3, 5), shadow=0.0):
    """Periodic scattered objects: one candidate per lattice cell (kept with probability 'keep'), radius
    uniform in [r_lo, r_hi] cell units, outline modulated by angular harmonics. Returns
    height (max over objects of a dome/cone profile), object id map, per-pixel object random tone,
    coverage mask, and a shadow term (objects shaded on the side away from the upper-left sun and
    shadow cast toward lower right)."""
    cx = cy = cells
    jx = rng.random((cy, cx)); jy = rng.random((cy, cx))
    rr = r_lo + (r_hi - r_lo) * rng.random((cy, cx))
    kp = rng.random((cy, cx)) < keep
    tone = rng.random((cy, cx))
    ph = rng.random((cy, cx, len(harmonics))) * 2 * np.pi
    el = 0.7 + 0.6 * rng.random((cy, cx))             # elongation
    rot = rng.random((cy, cx)) * np.pi
    ca, sa = np.cos(angle), np.sin(angle)
    gx = (ca * _XX + sa * _YY) / N * cx
    gy = (-sa * _XX + ca * _YY) / N * cy
    ix = np.floor(gx).astype(int); iy = np.floor(gy).astype(int)
    H = np.zeros((N, N)); T = np.zeros((N, N)); ID = np.full((N, N), -1)
    S = np.zeros((N, N))
    rng_cells = int(np.ceil(r_hi * max(stretch, 1 / stretch) * (1 + irregular * 2))) + 1
    for dy in range(-rng_cells, rng_cells + 1):
        for dx in range(-rng_cells, rng_cells + 1):
            cxn = (ix + dx) % cx; cyn = (iy + dy) % cy
            qx = ix + dx + jx[cyn, cxn]; qy = iy + dy + jy[cyn, cxn]
            vx = (gx - qx) * stretch; vy = (gy - qy) / stretch
            # object-local rotation/elongation
            ro = rot[cyn, cxn]; e = el[cyn, cxn]
            ux = (np.cos(ro) * vx + np.sin(ro) * vy) * e
            uy = (-np.sin(ro) * vx + np.cos(ro) * vy) / e
            d = np.sqrt(ux * ux + uy * uy)
            a = np.arctan2(uy, ux)
            mod = np.zeros((N, N))
            for hi_, k in enumerate(harmonics):
                mod += np.sin(k * a + ph[cyn, cxn, hi_]) / (1 + hi_)
            rad = rr[cyn, cxn] * (1 + irregular * mod)
            t = np.clip(1 - (d / rad) ** 2, 0, 1)
            if profile == "dome":
                hgt = np.sqrt(t)
            elif profile == "cone":
                hgt = np.sqrt(t) ** 0.6
            elif profile == "bush":
                hgt = t ** 0.35 * (0.75 + 0.25 * np.sqrt(t))
            hgt = np.where(kp[cyn, cxn], hgt, 0)
            m = hgt > H
            T = np.where(m, tone[cyn, cxn], T)
            ID = np.where(m, cyn * cx + cxn, ID)
            H = np.where(m, hgt, H)
    return H, ID, T, H > 0


# ----------------------------------------------------------------------------- output helpers
def height_to_normal(h, strength):
    dx = (np.roll(h, -1, 1) - np.roll(h, 1, 1)) * 0.5
    dy = (np.roll(h, -1, 0) - np.roll(h, 1, 0)) * 0.5   # along image rows (downward)
    nx = -dx * strength
    ny = dy * strength      # +Y up: a surface rising toward the bottom of the image faces up
    nz = np.ones_like(h)
    l = np.sqrt(nx * nx + ny * ny + nz * nz)
    return np.stack([nx / l, ny / l, nz / l], -1)


def save_normal(nrm, path):
    rgb = np.clip(np.round((nrm * 0.5 + 0.5) * 255), 0, 255).astype(np.uint8)
    Image.fromarray(rgb, "RGB").save(path, optimize=True)


def save_albedo(lum, path):
    g = np.clip(np.round(np.clip(lum, 0, 1) * 255), 0, 255).astype(np.uint8)
    Image.fromarray(np.dstack([g, g, g]), "RGB").save(path, optimize=True)


def grey(x, mean=0.50, spread=0.11):
    """Standardise a field and squash it into a mid-grey band (soft limits, no hard clipping)."""
    z = (x - x.mean()) / (x.std() + 1e-9)
    # linear (no tanh compression, which flattened detail); soft-clip only the extreme tails
    v = mean + spread * z
    lim = 3.2 * spread
    v = mean + lim * np.tanh((v - mean) / lim)
    return np.clip(v, 0.12, 0.92)


# ----------------------------------------------------------------------------- materials
# Each generator returns (albedo luminance [0,1], height field for the normal map, normal strength).
# Heights are in arbitrary units; strength is tuned per material so slopes look right.

def rock_height(rng):
    h = np.zeros((N, N)); amp = 1.0
    for f in [3, 6, 12, 24, 48, 96]:
        r = 1 - np.abs(spectral(rng, 2.0, f_lo=f * 0.6, f_hi=f * 1.6))
        h += amp * r * r
        amp *= 0.55
    h += 0.35 * norm01(spectral(rng, 3.0, f_lo=1.5, f_hi=6))
    return h


def bake_shade(h, k=6.0, b=0.8):
    """Upper-left directional shading baked into the albedo (periodic gradients)."""
    hs = blur(h, b)
    gy, gx = np.gradient(hs)
    return np.clip(0.5 - k * (gx + gy), 0, 1)


def rock(rng):
    # exposed bedrock: ridged, fractured rock relief at several scales over large rock masses,
    # with baked upper-left shading so the relief reads in the albedo too
    h = rock_height(rng)
    rough = spectral(rng, 1.2, f_lo=90, f_hi=380)
    f1, f2, fid, edge = worley(rng, 6, jitter=0.9, want_edge=True)
    fracture = 1 - smoothstep(0.0, 0.02, warp(edge, spectral(rng, 2.4, f_lo=4, f_hi=30),
                                             spectral(rng, 2.4, f_lo=4, f_hi=30), 10))
    h = h - 0.35 * fracture + 0.03 * rough
    alb = 0.58 * bake_shade(h, 10) + 0.34 * norm01(h) + 0.08 * norm01(rough) - 0.08 * fracture
    return grey(alb, 0.48, 0.12), h, 3.0

def sand(rng):
    # wind ripples: near-parallel crests, slightly sinuous, with a few dune-scale undulations
    rip = grating(rng, 2, 46, warp_amp=3.0, warp_scale=2.5)
    rip2 = grating(rng, -3, 23, warp_amp=2.0, warp_scale=2.0)
    crest = np.sign(rip) * np.abs(rip) ** 0.7          # rounded troughs, sharper crests
    dunes = spectral(rng, 3.0, f_lo=1.0, f_hi=6, stretch=2.5, angle=0.04)
    grain = spectral(rng, 1.0, f_lo=120, f_hi=420)
    h = 0.55 * crest + 0.12 * rip2 + 0.9 * norm01(dunes) + 0.03 * grain
    alb = 0.5 * norm01(h) + 0.25 * norm01(dunes) + 0.25 * norm01(spectral(rng, 2.0, f_lo=3, f_hi=30)) + 0.05 * grain
    return grey(alb, 0.56, 0.075), h, 1.6


def snow(rng):
    # wind-packed snow: smooth sastrugi ridges, gentle drifts, faint granular sparkle
    drift = spectral(rng, 3.2, f_lo=1.0, f_hi=8)
    sas = grating(rng, 5, 18, warp_amp=4.0, warp_scale=2.0)
    sas = np.sign(sas) * np.abs(sas) ** 0.6
    sas2 = 1 - np.abs(grating(rng, -9, 7, warp_amp=3.0, warp_scale=2.5))
    gran = spectral(rng, 1.2, f_lo=60, f_hi=300)
    h = 1.0 * norm01(drift) + 0.35 * sas + 0.12 * sas2 + 0.02 * gran
    h = blur(h, 1.0)
    alb = 0.45 * norm01(drift) + 0.35 * norm01(h) + 0.2 * norm01(gran)
    return grey(alb, 0.66, 0.045), h, 1.2


def cropland(rng):
    # patchwork of fields: periodic Voronoi parcels, each with its own furrow direction, spacing and
    # crop tone, separated by narrow field boundaries / tracks. Furrow wave vectors are integer, so the
    # rows are exactly periodic across the tile edge.
    cells = 6
    f1, f2, fid, edge = worley(rng, cells, jitter=0.8, want_edge=True)
    ncell = cells * cells
    ang = rng.random(ncell) * np.pi
    lam = rng.uniform(11, 19, ncell)                  # furrow wavelength in px
    tone = rng.random(ncell)
    kind = rng.random(ncell)
    kx = np.round(N / lam * np.cos(ang)).astype(int)
    ky = np.round(N / lam * np.sin(ang)).astype(int)
    proj = (kx[fid] * _XX + ky[fid] * _YY) / N + 0.15 * spectral(rng, 2.0, f_lo=3, f_hi=12)
    rows = np.sin(2 * np.pi * proj)
    rows = np.sign(rows) * np.abs(rows) ** 0.6
    border = smoothstep(0.0, 0.035, edge)
    k = kind[fid]
    crop = np.where(k < 0.35, 0.55 + 0.10 * rows, np.where(k < 0.7, 0.45 + 0.16 * rows, 0.50 + 0.05 * rows))
    mott = spectral(rng, 2.0, f_lo=6, f_hi=80)
    alb = crop + 0.16 * (tone[fid] - 0.5) + 0.05 * mott
    alb = alb * (0.72 + 0.28 * border)
    h = 0.35 * rows * border + 0.9 * border + 0.05 * mott
    return grey(alb, 0.50, 0.105), h, 1.6

def grassland(rng):
    # grass from above: fine blade texture in tufts, small irregular clumps, gentle tonal patches
    wx = spectral(rng, 2.5, f_lo=4, f_hi=30); wy = spectral(rng, 2.5, f_lo=4, f_hi=30)
    blades = spectral(rng, 1.1, f_lo=60, f_hi=300, stretch=2.6, angle=1.15)
    blades2 = spectral(rng, 1.2, f_lo=40, f_hi=200, stretch=2.2, angle=0.4)
    tuft = norm01(spectral(rng, 1.8, f_lo=14, f_hi=70))
    f1, f2, fid = worley(rng, 40)
    clump = dome(warp(f1, wx, wy, 10), 0.8) * (0.5 + 0.5 * cell_rand(rng, fid, 40))
    patch = spectral(rng, 2.8, f_lo=1.5, f_hi=10)
    dry = norm01(spectral(rng, 2.4, f_lo=3, f_hi=20))
    h = 0.35 * clump + 0.30 * norm01(blades) * (0.5 + tuft) + 0.15 * norm01(blades2) + 0.35 * norm01(patch)
    alb = 0.25 * clump + 0.30 * norm01(blades) + 0.12 * norm01(blades2) + 0.30 * norm01(patch) + 0.12 * dry
    return grey(alb, 0.50, 0.09), h, 1.3

def shrubland(rng):
    # scattered bushes over dry soil / sparse grass: rounded bush clumps of varying size with leafy
    # texture and baked upper-left lighting, bare gaps of soil and grass between them
    B, bid, bt, bm = stamps(rng, 20, 0.30, 0.52, keep=0.85, irregular=0.07, profile="dome", harmonics=(2, 3, 5))
    C, cid, ct, cm = stamps(rng, 42, 0.25, 0.45, keep=0.55, irregular=0.08, profile="dome", harmonics=(2, 3, 5))
    leaf = spectral(rng, 1.1, f_lo=70, f_hi=300)
    tuft = spectral(rng, 1.3, f_lo=40, f_hi=220, stretch=2.0, angle=1.1)
    soil = spectral(rng, 2.2, f_lo=3, f_hi=40)
    grit = spectral(rng, 1.2, f_lo=60, f_hi=250)
    cover = np.maximum(B, 0.7 * C)
    shadow = blur(np.roll(np.roll(cover > 0.05, 4, 0), 4, 1).astype(float), 2.0) * (cover <= 0.05)
    h = 0.9 * B + 0.45 * C + 0.12 * norm01(leaf) * (cover > 0) + 0.10 * norm01(soil) + 0.05 * norm01(tuft)
    m = cover > 0
    bush_shade = bake_shade(cover, 7.0, 1.0)
    ground = 0.40 * norm01(soil) + 0.12 * norm01(tuft) + 0.08 * norm01(grit) - 0.16 * shadow
    alb = np.where(m, 0.30 + 0.36 * bush_shade + 0.12 * cover + 0.10 * bt + 0.14 * norm01(leaf), ground)
    return grey(alb, 0.49, 0.10), h, 2.0

def forest(rng):
    # closed canopy from above: overlapping rounded tree crowns of mixed size and tone, lit from the
    # upper left, leafy crown texture, dark gaps and cast shadows between crowns
    A, aid, at, am = stamps(rng, 22, 0.55, 0.85, keep=1.0, irregular=0.10, profile="dome", harmonics=(2, 3, 5))
    B, bid, bt, bm = stamps(rng, 36, 0.5, 0.8, keep=0.8, irregular=0.12, profile="dome", harmonics=(2, 3, 5))
    crown = np.maximum(A, 0.85 * B)
    tone = np.where(A >= 0.85 * B, at, bt)
    leaf = spectral(rng, 1.0, f_lo=80, f_hi=340)
    leaf2 = spectral(rng, 1.4, f_lo=30, f_hi=140)
    gy_, gx_ = np.gradient(blur(crown, 1.2))
    lit = np.clip(0.5 - 3.0 * (gx_ + gy_), 0, 1)
    gap = crown <= 0.02
    shadow = blur(np.roll(np.roll(crown > 0.02, 5, 0), 5, 1).astype(float), 2.5) * gap
    big = norm01(spectral(rng, 3.0, f_lo=1.5, f_hi=6))
    h = crown + 0.12 * norm01(leaf) * crown + 0.06 * norm01(leaf2) * crown + 0.12 * big
    alb = (0.20 + 0.42 * crown * (0.5 + 0.5 * lit) + 0.16 * tone * (crown > 0)
           + 0.16 * norm01(leaf) * crown + 0.08 * norm01(leaf2) * crown + 0.08 * big
           - 0.12 * shadow - 0.10 * gap)
    return grey(alb, 0.46, 0.11), h, 2.4

def wetland(rng):
    # marsh: shallow pools and channels of standing water between reed beds and hummocks
    pools = spectral(rng, 3.0, f_lo=2, f_hi=14, stretch=1.8, angle=0.5)
    water = 1 - smoothstep(-0.35, 0.05, pools)
    chan = 1 - np.abs(spectral(rng, 2.6, f_lo=2, f_hi=9))
    chan = smoothstep(0.75, 0.95, chan)
    water = np.maximum(water, chan * 0.9)
    f1, f2, fid = worley(rng, 56)
    hum = dome(f1, 0.7) * (0.5 + 0.5 * cell_rand(rng, fid, 56))
    reeds = spectral(rng, 1.3, f_lo=40, f_hi=240, stretch=2.5, angle=1.4)
    h = 0.45 * hum * (1 - water) + 0.2 * norm01(reeds) * (1 - water) - 0.6 * water
    h = blur(h, 0.8)
    alb = 0.55 * norm01(hum) * (1 - water) + 0.25 * norm01(reeds) + 0.2 * norm01(pools) - 0.45 * water
    return grey(alb, 0.47, 0.11), h, 1.4


def _split_rect(rng, x0, y0, x1, y1, depth, out, min_side):
    w, h = x1 - x0, y1 - y0
    if depth <= 0 or (w < 2 * min_side and h < 2 * min_side) or (rng.random() < 0.10 and max(w, h) < 110):
        out.append((x0, y0, x1, y1))
        return
    if w >= h and w >= 2 * min_side or h < 2 * min_side:
        if w < 2 * min_side:
            out.append((x0, y0, x1, y1)); return
        c = x0 + int(round(w * rng.uniform(0.35, 0.65)))
        c = min(max(c, x0 + min_side), x1 - min_side)
        _split_rect(rng, x0, y0, c, y1, depth - 1, out, min_side)
        _split_rect(rng, c, y0, x1, y1, depth - 1, out, min_side)
    else:
        c = y0 + int(round(h * rng.uniform(0.35, 0.65)))
        c = min(max(c, y0 + min_side), y1 - min_side)
        _split_rect(rng, x0, y0, x1, c, depth - 1, out, min_side)
        _split_rect(rng, x0, c, x1, y1, depth - 1, out, min_side)


def urban(rng):
    # generic built-up fabric from above: an irregular street network (avenues with jittered spacing
    # plus side streets), blocks split into lots, buildings of varied footprint, height and roof tone
    # set back from the street, courtyards and small yards between them. The street lines are placed on
    # the periodic domain, so the texture tiles.
    lab_x = np.zeros(N, int); lab_y = np.zeros(N, int)
    def lines(min_gap, max_gap, width_choices):
        pos = []
        p = int(rng.integers(0, 40))
        while True:
            pos.append(p)
            p += int(rng.integers(min_gap, max_gap))
            if p >= pos[0] + N - min_gap:
                break
        return pos
    vx = lines(150, 260, None)
    hy = lines(150, 260, None)
    street = np.zeros((N, N), bool)
    avenue = np.zeros((N, N), bool)
    xs = np.arange(N)
    col_id = np.full(N, -1); row_id = np.full(N, -1)
    for i, p in enumerate(vx):
        wdt = 14 if i % 3 == 0 else 9
        m = ((xs - p) % N) < wdt
        street[:, m] = True
        if i % 3 == 0:
            avenue[:, m] = True
    for i, p in enumerate(hy):
        wdt = 14 if i % 3 == 0 else 9
        m = ((xs - p) % N) < wdt
        street[m, :] = True
        if i % 3 == 0:
            avenue[m, :] = True
    # block ids: interval between consecutive street lines
    def interval_ids(lines_):
        ids = np.zeros(N, int)
        L = sorted(lines_)
        for x in range(N):
            k = 0
            for i, p in enumerate(L):
                if (x - p) % N < N and x >= p:
                    k = i
            ids[x] = k
        return ids
    bid_x = interval_ids(vx); bid_y = interval_ids(hy)
    alb = np.zeros((N, N)); h = np.zeros((N, N))
    roof_noise = spectral(rng, 1.6, f_lo=20, f_hi=120)
    ground_noise = spectral(rng, 1.8, f_lo=10, f_hi=120)
    # iterate blocks
    Lx = sorted(vx); Ly = sorted(hy)
    for iy in range(len(Ly)):
        for ix in range(len(Lx)):
            x0 = Lx[ix] + (14 if ix % 3 == 0 else 9)
            x1 = Lx[(ix + 1) % len(Lx)] + (N if ix + 1 == len(Lx) else 0)
            y0 = Ly[iy] + (14 if iy % 3 == 0 else 9)
            y1 = Ly[(iy + 1) % len(Ly)] + (N if iy + 1 == len(Ly) else 0)
            lots = []
            _split_rect(rng, x0 + 3, y0 + 3, x1 - 3, y1 - 3, 6, lots, 22)
            # occasionally merge: large buildings handled by random early stop inside the splitter
            park = rng.random() < 0.08
            for (a0, b0, a1, b1) in lots:
                lw, lh = a1 - a0, b1 - b0
                if lw < 8 or lh < 8:
                    continue
                if park:
                    ys = np.arange(b0, b1) % N; xs2 = np.arange(a0, a1) % N
                    alb[np.ix_(ys, xs2)] = 0.50 + 0.025 * ground_noise[np.ix_(ys, xs2)]
                    continue
                mx = int(rng.integers(2, 6)); my = int(rng.integers(2, 6))
                if rng.random() < 0.12 or lw - 2 * mx < 6 or lh - 2 * my < 6:
                    # empty lot / yard
                    ys = np.arange(b0, b1) % N; xs2 = np.arange(a0, a1) % N
                    alb[np.ix_(ys, xs2)] = 0.43 + 0.04 * ground_noise[np.ix_(ys, xs2)]
                    h[np.ix_(ys, xs2)] = 0.05
                    continue
                ys = np.arange(b0, b1) % N; xs2 = np.arange(a0, a1) % N
                alb[np.ix_(ys, xs2)] = 0.40 + 0.04 * ground_noise[np.ix_(ys, xs2)]   # yard
                by0, by1, bx0, bx1 = b0 + my, b1 - my, a0 + mx, a1 - mx
                ys = np.arange(by0, by1) % N; xs2 = np.arange(bx0, bx1) % N
                tone = rng.uniform(0.48, 0.80)
                hgt = rng.uniform(0.4, 1.0) ** 1.5 * 1.6 + 0.3
                sub = np.ix_(ys, xs2)
                alb[sub] = tone + 0.015 * roof_noise[sub]
                h[sub] = hgt
                # roof detail: darker parapet rim
                if by1 - by0 > 8 and bx1 - bx0 > 8:
                    ys2 = np.arange(by0 + 2, by1 - 2) % N; xs3 = np.arange(bx0 + 2, bx1 - 2) % N
                    alb[np.ix_(ys2, xs3)] += 0.03
    # streets
    alb = np.where(street, 0.33 + 0.02 * roof_noise, alb)
    h = np.where(street, 0.0, h)
    alb = np.where(avenue, 0.31 + 0.02 * roof_noise, alb)
    # building edge darkening (ambient occlusion at walls) in albedo
    wall = np.zeros((N, N))
    for sh in [(1, 0), (-1, 0), (0, 1), (0, -1)]:
        wall = np.maximum(wall, (np.roll(np.roll(h, sh[0], 0), sh[1], 1) - h) > 0.2)
    alb = alb - 0.07 * wall * (h < 0.2)
    return np.clip(alb, 0.15, 0.88), h, 9.0

def bare(rng):
    # bare / sparse ground: dry soil and gravel, scattered pebbles and stones, faint erosion rills,
    # occasional thin desiccation cracks in patches
    wx = spectral(rng, 2.5, f_lo=6, f_hi=40); wy = spectral(rng, 2.5, f_lo=6, f_hi=40)
    f1, f2, fid, edge = worley(rng, 14, want_edge=True)
    crackmask = smoothstep(0.45, 0.7, norm01(spectral(rng, 3.0, f_lo=1.5, f_hi=5)))
    cracks = (1 - smoothstep(0.0, 0.025, edge)) * crackmask
    p1, p2, pid = worley(rng, 70)
    peb = dome(warp(p1, wx, wy, 3), 0.42) * (cell_rand(rng, pid, 70) > 0.45)
    q1, q2, qid = worley(rng, 24)
    stones = dome(warp(q1, wx, wy, 6), 0.32, 1.5) * (cell_rand(rng, qid, 24) > 0.6)
    soil = spectral(rng, 2.3, f_lo=2, f_hi=30)
    gravel = spectral(rng, 1.3, f_lo=30, f_hi=160)
    rills = 1 - np.abs(spectral(rng, 2.0, f_lo=8, f_hi=40, stretch=3.0, angle=0.9))
    h = 0.5 * norm01(soil) - 0.4 * cracks + 0.35 * peb + 0.5 * stones + 0.12 * norm01(gravel) + 0.1 * rills
    alb = 0.4 * norm01(soil) - 0.25 * cracks + 0.28 * peb + 0.3 * stones + 0.18 * norm01(gravel) + 0.1 * rills
    return grey(alb, 0.52, 0.10), h, 1.8

def water(rng, variant):
    # open-water ripples: a few crossing wave trains with different wavelengths, plus capillary chop.
    # Two variants with different directions/phases for cross-fading or scrolling animation.
    if variant == 0:
        trains = [(14, 9, 1.0), (-6, 21, 0.6), (27, -4, 0.35), (3, 5, 0.8)]
    else:
        trains = [(-11, 13, 1.0), (19, 7, 0.6), (5, -29, 0.35), (-4, -2, 0.8)]
    h = np.zeros((N, N))
    for kx, ky, amp in trains:
        h += amp * grating(rng, kx, ky, warp_amp=2.5, warp_scale=2.0)
    chop = spectral(rng, 1.8, f_lo=18, f_hi=90)          # fine capillary chop, kept subtle
    swell = spectral(rng, 2.6, f_lo=3, f_hi=12)          # broad swell
    h += 0.10 * chop + 0.45 * swell
    h = np.sign(h) * np.abs(h) ** 0.9
    return None, h, 0.9


MATERIALS = {
    "rock": rock, "sand": sand, "snow": snow, "cropland": cropland, "grassland": grassland,
    "shrubland": shrubland, "forest_canopy": forest, "wetland": wetland, "urban": urban, "bare_ground": bare,
}



def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "..", "assets", "terrain"))
    ap.add_argument("--only", default=None)
    a = ap.parse_args()
    out = os.path.abspath(a.out)
    os.makedirs(out, exist_ok=True)
    only = set(a.only.split(",")) if a.only else None
    for i, (name, fn) in enumerate(MATERIALS.items()):
        if only and name not in only:
            continue
        t = time.time()
        alb, h, s = fn(np.random.default_rng(SEED + 101 * i))
        save_albedo(alb, os.path.join(out, name + "_albedo.png"))
        save_normal(height_to_normal(h, s), os.path.join(out, name + "_normal.png"))
        print("%-14s %.1fs  albedo mean %.3f std %.3f" % (name, time.time() - t, alb.mean(), alb.std()), flush=True)
    for v, nm in enumerate(["water_normal_a", "water_normal_b"]):
        if only and nm not in only:
            continue
        _, h, s = water(np.random.default_rng(SEED + 7000 + v), v)
        save_normal(height_to_normal(h, s), os.path.join(out, nm + ".png"))
        print(nm)


if __name__ == "__main__":
    main()
