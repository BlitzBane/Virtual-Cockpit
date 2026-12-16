"""Procedural cloud sprite atlases for assets2 section 4 (assets/sky/clouds/).

  python3 tools/assets2/sky_clouds.py [--only cumulus,...] [--seed N]

Pure numpy + Pillow. Each sprite is a 2D thickness field (union of puffs or sheets, broken up with fractal noise),
turned into alpha with Beer-Lambert style falloff and lit with a baked sun from the upper left (about 45 deg
elevation): Lambert term from the thickness gradient, a self-shadow march toward the sun, darker flat bases and
an ambient sky term. Output is premultiplied alpha, sRGB, 2048x2048, every sprite inside its own cell with a
4 px fully transparent margin, and every sprite fades to zero alpha before its rect border.
All output is original work (CC0).
"""
import json
import math
import os
import subprocess
import sys

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from sky_png import quantize_premultiplied  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "assets", "sky", "clouds")
S = 2048
PAD = 4

SUN = np.array([1.0, 0.975, 0.94])
AMB = np.array([0.50, 0.56, 0.66])


# ---------------------------------------------------------------- noise helpers
def up(grid, w, h):
    return np.asarray(Image.fromarray(grid.astype(np.float32), "F").resize((w, h), Image.BICUBIC))


def fbm(rng, w, h, base_px, octaves=5, gain=0.5, sx=1.0, sy=1.0):
    """Fractal value noise in [0,1]; base_px = feature size of the first octave; sx/sy stretch features."""
    acc = np.zeros((h, w), np.float32)
    amp, tot = 1.0, 0.0
    f = 1.0
    for _ in range(octaves):
        gw = max(2, int(w / (base_px * sx) * f) + 3)
        gh = max(2, int(h / (base_px * sy) * f) + 3)
        acc += amp * up(rng.random((gh, gw)), w, h)
        tot += amp
        amp *= gain
        f *= 2.0
    acc /= tot
    lo, hi = np.percentile(acc, 1), np.percentile(acc, 99)
    return np.clip((acc - lo) / max(1e-6, hi - lo), 0, 1)


def blur(a, sigma):
    if sigma <= 0:
        return a
    h, w = a.shape
    fy = np.fft.fftfreq(h)[:, None]
    fx = np.fft.fftfreq(w)[None, :]
    g = np.exp(-2 * (math.pi ** 2) * (sigma ** 2) * (fx ** 2 + fy ** 2))
    p = int(3 * sigma) + 2
    ap = np.pad(a, p, mode="constant")
    H, W = ap.shape
    fy = np.fft.fftfreq(H)[:, None]
    fx = np.fft.fftfreq(W)[None, :]
    g = np.exp(-2 * (math.pi ** 2) * (sigma ** 2) * (fx ** 2 + fy ** 2))
    r = np.real(np.fft.ifft2(np.fft.fft2(ap) * g))
    return r[p:p + h, p:p + w].astype(np.float32)


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def shift(a, dx, dy):
    """Return b with b[y, x] = a[y + dy, x + dx] (zero outside)."""
    h, w = a.shape
    b = np.zeros_like(a)
    xs0, xs1 = max(0, -dx), min(w, w - dx)
    ys0, ys1 = max(0, -dy), min(h, h - dy)
    if xs0 < xs1 and ys0 < ys1:
        b[ys0:ys1, xs0:xs1] = a[ys0 + dy:ys1 + dy, xs0 + dx:xs1 + dx]
    return b


def puffs(w, h, items):
    """Union (max) of hemispherical puffs; items = (cx, cy, rx, ry). Thickness in px."""
    T = np.zeros((h, w), np.float32)
    for cx, cy, rx, ry in items:
        x0, x1 = int(max(0, cx - rx - 1)), int(min(w, cx + rx + 2))
        y0, y1 = int(max(0, cy - ry - 1)), int(min(h, cy + ry + 2))
        if x0 >= x1 or y0 >= y1:
            continue
        yy, xx = np.mgrid[y0:y1, x0:x1]
        d2 = ((xx - cx) / rx) ** 2 + ((yy - cy) / ry) ** 2
        v = (0.5 * (rx + ry)) * np.sqrt(np.clip(1 - d2, 0, 1))
        T[y0:y1, x0:x1] = np.maximum(T[y0:y1, x0:x1], v)
    return T


def blobs(w, h, items):
    """Sum of anisotropic Gaussian blobs (smooth union -> merged cells); items = (cx, cy, sx, sy, amp)."""
    F = np.zeros((h, w), np.float32)
    for cx, cy, sx, sy, amp in items:
        x0, x1 = int(max(0, cx - 3 * sx)), int(min(w, cx + 3 * sx + 1))
        y0, y1 = int(max(0, cy - 3 * sy)), int(min(h, cy + 3 * sy + 1))
        if x0 >= x1 or y0 >= y1:
            continue
        yy, xx = np.mgrid[y0:y1, x0:x1]
        F[y0:y1, x0:x1] += amp * np.exp(-0.5 * (((xx - cx) / sx) ** 2 + ((yy - cy) / sy) ** 2))
    return F


def edge_window(w, h, m):
    """1 inside, falling smoothly to 0 within m px of the border (so every sprite has soft, zero edges)."""
    x = np.arange(w)[None, :]
    y = np.arange(h)[:, None]
    wx = smoothstep(0, m, x) * smoothstep(0, m, w - 1 - x)
    wy = smoothstep(0, m, y) * smoothstep(0, m, h - 1 - y)
    return (wx * wy).astype(np.float32)


# ---------------------------------------------------------------- shading
def shade(T, alpha, base_y=None, top_y=None, r0=40.0, amb=AMB, sun=SUN, shadow=1.0, gloss=0.45):
    """Lit colour (straight, 0-1) from a thickness field T (px). r0 = typical puff radius in px."""
    h, w = T.shape
    H = blur(T, max(2.0, r0 * 0.10))
    gy, gx = np.gradient(H)
    nx, nu, nz = -gx * 0.8, gy * 0.8, np.ones_like(H)
    inv = 1.0 / np.sqrt(nx * nx + nu * nu + nz * nz)
    nx, nu, nz = nx * inv, nu * inv, nz * inv
    L = np.array([-0.45, 0.72, 0.53])
    L = L / np.linalg.norm(L)
    lam = 0.5 + 0.5 * (nx * L[0] + nu * L[1] + nz * L[2])          # wrapped Lambert (soft, scattering medium)
    d = np.array([-0.53, -0.85])
    acc = np.zeros_like(T)
    step = max(2, int(r0 / 10))
    for k in range(1, 40):
        acc += shift(T, int(round(d[0] * k * step)), int(round(d[1] * k * step)))
    acc *= step
    sh = np.exp(-acc * shadow / (2.2 * r0 * r0))
    sh = 0.25 + 0.75 * sh
    hf = np.ones_like(T)
    if base_y is not None and top_y is not None:
        y = np.arange(h, dtype=np.float32)[:, None]
        hf = np.clip((base_y - y) / max(1.0, (base_y - top_y)), 0, 1) * np.ones_like(T)
        hf = np.sqrt(hf)
    ambient = (0.50 + 0.38 * hf)[..., None] * amb[None, None, :]
    direct = (lam * sh)[..., None] * sun[None, None, :] * 0.78
    rim = (alpha * (1 - alpha) * 4.0) * np.clip(-nx * 0.9 + nu * 0.6, 0, 1) * gloss
    col = ambient * 0.75 + direct + rim[..., None] * sun[None, None, :]
    return np.clip(col, 0, 1)


def to_rgba(col, alpha):
    a = np.clip(alpha, 0, 1)
    rgb = np.clip(col, 0, 1) * a[..., None]
    out = np.dstack([rgb, a])
    return (np.round(out * 255)).astype(np.uint8)


def perturb(T, n1, n2, r0, a1=0.45, a2=0.3):
    """Break up a puff field with noise, but only where there is cloud (no speckles in clear air)."""
    m = smoothstep(0, r0 * 0.35, T)
    return np.maximum(0, T * (1 - a1 / 2 + a1 * n1) + (n2 - 0.5) * r0 * a2 * m) * (T > 0)


def alpha_from(T, tau, win):
    a = (1.0 - np.exp(-np.maximum(T, 0) / tau)) * smoothstep(0, tau * 0.6, T)
    return np.clip(a * win, 0, 1).astype(np.float32)


# ---------------------------------------------------------------- cloud types
def cumulus(rng, w, h, tall):
    base = h * rng.uniform(0.80, 0.86)
    span = w * rng.uniform(0.55, 0.78)
    x0 = (w - span) / 2 + rng.uniform(-0.05, 0.05) * w
    r0 = h * rng.uniform(0.13, 0.17) * (1.0 + 0.25 * tall)
    items = []
    n = int(span / (r0 * 1.1)) + 2
    for i in range(n):
        cx = x0 + span * (i + 0.5) / n + rng.normal(0, r0 * 0.15)
        items.append((cx, base - r0 * 0.35, r0 * rng.uniform(0.95, 1.25), r0 * rng.uniform(0.75, 0.95)))
    rows = 2 + int(round(tall * 2))
    cxm, sp = x0 + span * rng.uniform(0.4, 0.6), span
    for rrow in range(1, rows + 1):
        sp *= rng.uniform(0.55, 0.72)
        r = r0 * (0.95 - 0.08 * rrow) * rng.uniform(0.9, 1.15)
        cy = base - r0 * 0.35 - rrow * r0 * (0.95 + 0.25 * tall)
        m = max(1, int(sp / (r * 1.2)) + 1)
        for i in range(m):
            cx = cxm - sp / 2 + sp * (i + 0.5) / m + rng.normal(0, r * 0.25)
            items.append((cx, cy + rng.normal(0, r * 0.12), r * rng.uniform(0.8, 1.1), r * rng.uniform(0.8, 1.0)))
        cxm += rng.normal(0, r * 0.3)
    lim = h * 0.10
    topy = min(i[1] - i[3] for i in items)
    if topy < lim:
        k = (base - lim) / (base - topy)
        items = [(cx, base - (base - cy) * k, rx, ry * (0.6 + 0.4 * k)) for cx, cy, rx, ry in items]
    # cauliflower: small knobs on the upper outline
    big = list(items)
    for cx, cy, rx, ry in big:
        for _ in range(3):
            a = rng.uniform(math.pi * 0.05, math.pi * 0.95)
            items.append((cx + math.cos(a) * rx * 0.75, cy - math.sin(a) * ry * 0.75, rx * 0.38, ry * 0.36))
    T = puffs(w, h, items)
    top = base - (base - min(i[1] - i[3] for i in items))
    n1 = fbm(rng, w, h, r0 * 0.9, 5)
    n2 = fbm(rng, w, h, r0 * 0.25, 4)
    T = perturb(T, n1, n2, r0, 0.45, 0.35)
    y = np.arange(h, dtype=np.float32)[:, None]
    ragged = (fbm(rng, w, 1, r0 * 0.4, 3)[0] - 0.5) * r0 * 0.08
    T *= smoothstep(base + 3 + ragged[None, :], base - 8 + ragged[None, :], y)
    win = edge_window(w, h, 14)
    alpha = alpha_from(T, r0 * 0.12, win)
    col = shade(T, alpha, base, top, r0=r0)
    return to_rgba(col, alpha), {"base_v": round(float(base / h), 3)}


def towering(rng, w, h):
    base = h * 0.93
    r0 = w * rng.uniform(0.13, 0.16)
    items = []
    cx = w * 0.5 + rng.normal(0, w * 0.03)
    bw = w * rng.uniform(0.62, 0.74)
    for i in range(5):
        items.append((w / 2 - bw / 2 + bw * (i + 0.5) / 5, base - r0 * 0.4, r0 * 1.15, r0 * 0.8))
    y = base - r0
    width = bw * 0.9
    top_target = h * rng.uniform(0.08, 0.16)
    while y > top_target + r0 * 0.6:
        m = max(1, int(width / (r0 * 1.15)))
        for i in range(m):
            items.append((cx - width / 2 + width * (i + 0.5) / m + rng.normal(0, r0 * 0.15), y + rng.normal(0, r0 * 0.1),
                          r0 * rng.uniform(0.85, 1.15), r0 * rng.uniform(0.8, 1.05)))
        y -= r0 * rng.uniform(0.75, 0.95)
        width *= rng.uniform(0.9, 1.0)
        cx += rng.normal(0, r0 * 0.25)
        cx = np.clip(cx, w * 0.35, w * 0.65)
    for k in range(4):
        items.append((cx + rng.normal(0, r0 * 0.6), top_target + r0 * 0.9 + rng.normal(0, r0 * 0.2), r0 * 0.9, r0 * 0.85))
    big = list(items)
    for icx, icy, rx, ry in big:
        for _ in range(3):
            a = rng.uniform(0.0, math.pi)
            items.append((icx + math.cos(a) * rx * 0.75, icy - math.sin(a) * ry * 0.75, rx * 0.36, ry * 0.34))
    T = puffs(w, h, items)
    top = min(i[1] - i[3] for i in items)
    n1 = fbm(rng, w, h, r0, 5)
    n2 = fbm(rng, w, h, r0 * 0.25, 4)
    T = perturb(T, n1, n2, r0, 0.45, 0.3)
    yy = np.arange(h, dtype=np.float32)[:, None]
    T *= smoothstep(base + 3, base - 8, yy)
    win = edge_window(w, h, 14)
    alpha = alpha_from(T, r0 * 0.12, win)
    col = shade(T, alpha, base, top, r0=r0)
    return to_rgba(col, alpha), {"base_v": round(float(base / h), 3)}


def cumulonimbus(rng, w, h):
    """Wide cell (2:1): tower flaring into a flat-topped anvil spreading downwind (+x), dark base, rain shaft."""
    base = h * 0.80
    anv_top = h * rng.uniform(0.06, 0.08)
    cx = w * rng.uniform(0.36, 0.42)
    r0 = h * 0.07
    xs = np.arange(w, dtype=np.float32)[None, :]
    ys = np.arange(h, dtype=np.float32)[:, None]
    items = []
    y = base - r0 * 0.5
    while y > h * 0.30:
        f = (base - y) / (base - h * 0.30)
        width = w * (0.24 - 0.04 * math.sin(math.pi * f) + 0.14 * f ** 4)
        m = max(2, int(width / (r0 * 1.0)))
        for i in range(m):
            items.append((cx - width / 2 + width * (i + 0.5) / m + rng.normal(0, r0 * 0.2), y + rng.normal(0, r0 * 0.12),
                          r0 * rng.uniform(0.9, 1.25), r0 * rng.uniform(0.85, 1.05)))
        y -= r0 * 0.75
        cx += rng.normal(0, r0 * 0.1)
    big = list(items)
    for icx, icy, rx, ry in big:
        for _ in range(2):
            a = rng.uniform(0.0, math.pi)
            items.append((icx + math.cos(a) * rx * 0.75, icy - math.sin(a) * ry * 0.75, rx * 0.4, ry * 0.38))
    T = puffs(w, h, items)
    # anvil between a flat top hi(x) and an underside lo(x) that meets the tower and thins toward the edges
    left = cx - w * rng.uniform(0.20, 0.26)
    right = cx + w * rng.uniform(0.48, 0.56)
    fib = fbm(rng, w, h, h * 0.05, 5, sx=7.0, sy=0.5)
    edge_n = fbm(rng, w, 1, w * 0.03, 4)[0][None, :]
    u = np.where(xs < cx, (cx - xs) / (cx - left), (xs - cx) / (right - cx))
    u = np.clip(u, 0, 1.2)
    dome = np.exp(-((xs - cx) / (w * 0.08)) ** 2) * h * 0.025
    hi = anv_top + h * 0.012 * u - dome
    uu = np.clip((u - 0.15) / 0.85, 0, 1)
    lo = anv_top + h * (0.035 + 0.22 * (1 - uu) ** 1.6) + (edge_n - 0.5) * h * 0.03
    inside = np.clip((ys - hi) / (h * 0.02), 0, 1) * np.clip((lo - ys) / (h * 0.03), 0, 1)
    depth = np.clip(np.minimum(ys - hi, lo - ys), 0, None)
    anvil = (depth * 1.2 + r0 * 0.25) * inside * smoothstep(1.15, 0.85, u) * (0.6 + 0.6 * fib)
    T = np.maximum(T, anvil)
    n1 = fbm(rng, w, h, r0, 5)
    n2 = fbm(rng, w, h, r0 * 0.25, 4)
    T = perturb(T, n1, n2, r0, 0.35, 0.25)
    T *= smoothstep(base + 3, base - 10, ys)
    win = edge_window(w, h, 16)
    alpha = alpha_from(T, r0 * 0.12, win)
    col = shade(T, alpha, base, anv_top, r0=r0, amb=AMB * 0.9, shadow=0.7)
    # darker, bluish underside of the anvil and lower tower
    under = np.clip((ys - anv_top) / (h * 0.25), 0, 1) * smoothstep(0.1, 0.9, u)
    col = col * (1 - 0.25 * under[..., None])
    streak = fbm(rng, w, h, h * 0.03, 4, sx=0.35, sy=12.0)
    bw = w * 0.22
    shaft = smoothstep(cx - bw * 0.5, cx - bw * 0.2, xs) * smoothstep(cx + bw * 0.6, cx + bw * 0.25, xs)
    rain = shaft * smoothstep(base - 6, base + 10, ys) * smoothstep(h * 0.985, h * 0.84, ys) * (0.3 + 0.45 * streak)
    rain = rain * win
    a2 = alpha + rain * (1 - alpha)
    rain_col = np.array([0.33, 0.37, 0.43])
    col2 = (col * alpha[..., None] + rain_col[None, None, :] * (rain * (1 - alpha))[..., None]) / np.maximum(a2, 1e-6)[..., None]
    return to_rgba(col2, a2), {"base_v": round(float(base / h), 3), "anvil_top_v": round(float(anv_top / h), 3)}


def stratocumulus(rng, w, h):
    """Layer of merged rolls and cells: a thin merged slab (metaballs) with cumuliform knobs on top, flat base, gaps."""
    base = h * 0.78
    top = h * 0.30
    items, knobs = [], []
    period = h * rng.uniform(0.30, 0.42)
    x = w * 0.06
    while x < w * 0.94:
        hgt = rng.uniform(0.35, 1.0)
        if rng.random() > 0.18:
            items.append((x, base - (base - top) * 0.22, period * rng.uniform(0.40, 0.55), (base - top) * 0.20, 1.0))
            n = rng.integers(2, 5)
            for k in range(n):
                r = (base - top) * rng.uniform(0.16, 0.26) * (0.6 + 0.5 * hgt)
                knobs.append((x + rng.uniform(-0.5, 0.5) * period * 0.8, base - (base - top) * hgt * rng.uniform(0.35, 0.7), r * 1.25, r))
        x += period * rng.uniform(0.75, 1.15)
    r0 = (base - top) * 0.2
    T = np.clip(blobs(w, h, items) - 0.5, 0, None) * r0 * 2.0
    big = list(knobs)
    for cx, cy, rx, ry in big:
        for _ in range(2):
            a = rng.uniform(0.1, math.pi - 0.1)
            knobs.append((cx + math.cos(a) * rx * 0.75, cy - math.sin(a) * ry * 0.75, rx * 0.4, ry * 0.38))
    T = np.maximum(T, puffs(w, h, knobs))
    ys = np.arange(h, dtype=np.float32)[:, None]
    xs = np.arange(w, dtype=np.float32)[None, :]
    T *= smoothstep(base + 4, base - 12, ys) * (smoothstep(0, w * 0.08, xs) * smoothstep(w, w * 0.92, xs))
    n1 = fbm(rng, w, h, r0 * 1.2, 5)
    n2 = fbm(rng, w, h, r0 * 0.3, 4)
    T = perturb(T, n1, n2, r0, 0.45, 0.3)
    win = edge_window(w, h, 14)
    alpha = alpha_from(T, r0 * 0.15, win)
    col = shade(T, alpha, base, top, r0=r0, amb=AMB * 0.95, sun=SUN * 0.95)
    return to_rgba(col, alpha), {"base_v": round(float(base / h), 3)}


def altostratus(rng, w, h):
    xs = np.arange(w, dtype=np.float32)[None, :] / w - 0.5
    ys = np.arange(h, dtype=np.float32)[:, None] / h - 0.5
    ang = np.arctan2(ys, xs)
    rad = np.sqrt(xs ** 2 + ys ** 2)
    edge_n = fbm(rng, w, h, w * 0.08, 5)
    R = 0.36 + 0.08 * (edge_n - 0.5) * 2 + 0.03 * np.sin(3 * ang + rng.uniform(0, 6))
    cover = smoothstep(R + 0.02, R - 0.14, rad)
    stri = blur(fbm(rng, w, h, w * 0.08, 4, sx=3.0, sy=0.8), 3)
    body = fbm(rng, w, h, w * 0.2, 5)
    alpha = cover * (0.55 + 0.25 * body + 0.08 * stri)
    alpha = np.clip(alpha * edge_window(w, h, 12), 0, 0.92).astype(np.float32)
    g = 0.70 + 0.12 * body + 0.03 * stri
    col = np.dstack([g * 0.97, g * 0.99, g * 1.04])
    return to_rgba(col, alpha), {"base_v": 0.5}


def cirrus(rng, w, h):
    acc = np.zeros((h, w), np.float32)
    xs = np.arange(w, dtype=np.float32)
    ys = np.arange(h, dtype=np.float32)[:, None]
    n = rng.integers(5, 9)
    for _ in range(n):
        x0 = rng.uniform(0.05, 0.45) * w
        x1 = x0 + rng.uniform(0.35, 0.55) * w
        yc = rng.uniform(0.3, 0.7) * h
        amp = rng.uniform(0.03, 0.1) * h
        ph = rng.uniform(0, 6.28)
        t = np.clip((xs - x0) / (x1 - x0), 0, 1)
        path = yc + amp * np.sin(t * math.pi * rng.uniform(0.8, 1.6) + ph) + (t ** 3) * rng.uniform(0.06, 0.16) * h  # hook (mares' tail)
        sn = np.clip(np.sin(np.pi * t), 0, 1)
        width = h * rng.uniform(0.012, 0.03) * (0.4 + 1.2 * sn ** 0.6) + h * 0.004
        inside = ((xs >= x0) & (xs <= x1)).astype(np.float32) * sn ** 0.5
        d = (ys - path[None, :]) / width[None, :]
        strand = np.exp(-0.5 * d * d) * inside[None, :]
        # fall streaks trailing below the strand head
        tail = np.exp(-np.clip(ys - path[None, :], 0, None) / (h * 0.08)) * (ys > path[None, :]) * np.exp(-0.5 * ((xs - x1 + (x1 - x0) * 0.1) / ((x1 - x0) * 0.12)) ** 2)[None, :] * 0.6
        acc = np.maximum(acc, strand * rng.uniform(0.6, 1.0) + tail * 0.5 * strand.max(axis=0, keepdims=True) * 0)
        acc = np.maximum(acc, tail * rng.uniform(0.3, 0.6))
    fib = fbm(rng, w, h, h * 0.03, 5, sx=14.0, sy=0.35)
    fib2 = fbm(rng, w, h, h * 0.2, 4, sx=4.0)
    alpha = acc * (0.25 + 0.85 * fib) * (0.6 + 0.6 * fib2)
    alpha = blur(alpha, 1.2)
    alpha = np.clip(alpha * 0.8, 0, 0.8) * edge_window(w, h, 16)
    g = 0.93 + 0.07 * fib
    col = np.dstack([g * 0.98, g * 0.99, g])
    return to_rgba(col, alpha.astype(np.float32)), {"base_v": 0.5}


def stratus(rng, w, h):
    xs = np.arange(w, dtype=np.float32)[None, :]
    ys = np.arange(h, dtype=np.float32)[:, None]
    tn = fbm(rng, w, 1, w * 0.1, 4)[0]
    bn = fbm(rng, w, 1, w * 0.07, 4)[0]
    top = h * (0.28 + 0.06 * (tn - 0.5))
    bot = h * (0.70 + 0.12 * (bn - 0.5))
    body = fbm(rng, w, h, h * 0.4, 5, sx=3.0)
    rag = blur(fbm(rng, w, h, h * 0.12, 4, sx=3.0), 4)
    a = smoothstep(top[None, :] - h * 0.05, top[None, :] + h * 0.08, ys) * smoothstep(bot[None, :] + h * 0.06 * rag, bot[None, :] - h * 0.10, ys)
    a = a * (0.75 + 0.2 * body) * smoothstep(0, w * 0.15, xs) * smoothstep(w, w * 0.85, xs)
    alpha = np.clip(a * edge_window(w, h, 12), 0, 0.95).astype(np.float32)
    v = ((ys - top[None, :]) / np.maximum(1, bot - top)[None, :])
    g = np.clip(0.80 - 0.18 * v + 0.06 * (body - 0.5), 0.5, 0.9)
    col = np.dstack([g * 0.97, g * 0.99, g * 1.03])
    return to_rgba(col, alpha), {"base_v": round(float(np.mean(bot) / h), 3)}


def fog_bank(rng, w, h):
    xs = np.arange(w, dtype=np.float32)[None, :]
    ys = np.arange(h, dtype=np.float32)[:, None]
    tn = fbm(rng, w, 1, w * 0.12, 5)[0]
    top = h * (0.30 + 0.22 * tn)
    body = fbm(rng, w, h, h * 0.25, 5, sx=3.0)
    wisp = fbm(rng, w, h, h * 0.05, 4, sx=4.0)
    v = np.clip((ys - top[None, :]) / (h * 0.40), 0, 1)
    a = (v ** 0.75) * (0.85 + 0.15 * body) + smoothstep(top[None, :] - h * 0.10, top[None, :], ys) * 0.15 * wisp
    a = a * smoothstep(0, w * 0.18, xs) * smoothstep(w, w * 0.82, xs) * smoothstep(h - 2, h - 34, ys)
    alpha = np.clip(a * edge_window(w, h, 8), 0, 0.96).astype(np.float32)
    g = 0.82 + 0.06 * body
    col = np.dstack([g * 0.98, g * 0.99, g * 1.01])
    return to_rgba(col, alpha), {"base_v": 0.99}


# name: (generator, cell w, cell h, world_size_m [w, h] per sprite, sprite names, notes)
TYPES = {
    "cumulus": (lambda r, w, h, i: cumulus(r, w, h, tall=(i % 4) / 3.0), 1024, 512, [1600, 800],
                "Cumulus humilis to mediocris (fair-weather Cu); sprites 0-7 grow taller with the index modulo 4."),
    "towering_cumulus": (lambda r, w, h, i: towering(r, w, h), 512, 1024, [2500, 5000],
                         "Towering cumulus (TCU, Cu congestus): narrow tall towers with cauliflower tops."),
    "cumulonimbus": (lambda r, w, h, i: cumulonimbus(r, w, h), 2048, 1024, [24000, 12000],
                     "Cumulonimbus with anvil (incus), dark base and rain shaft below base_v."),
    "stratocumulus": (lambda r, w, h, i: stratocumulus(r, w, h), 2048, 512, [6000, 1500],
                      "Stratocumulus patch: rows of flat-based rolls and cells with gaps."),
    "altostratus": (lambda r, w, h, i: altostratus(r, w, h), 1024, 1024, [12000, 12000],
                    "Altostratus patch: grey translucent sheet with faint striations; intended to be drawn as a horizontal layer quad."),
    "cirrus": (lambda r, w, h, i: cirrus(r, w, h), 2048, 512, [16000, 4000],
               "Cirrus (fibratus / uncinus): fibrous strands with hooked mares' tails; mostly translucent; horizontal layer quad or distant billboard."),
    "stratus": (lambda r, w, h, i: stratus(r, w, h), 2048, 512, [8000, 2000],
                "Stratus layer: grey uniform layer with a ragged base; side-on billboard for layer edges."),
    "fog_bank": (lambda r, w, h, i: fog_bank(r, w, h), 2048, 512, [4000, 1000],
                 "Fog bank: ground based (base_v 0.99 sits on the ground), dense at the bottom, wispy top."),
}


def build(name, seed):
    gen, cw, ch, world, notes = TYPES[name]
    rng = np.random.default_rng(seed)
    img = np.zeros((S, S, 4), np.uint8)
    sprites = []
    idx = 0
    for gy in range(S // ch):
        for gx in range(S // cw):
            w, h = cw - 2 * PAD, ch - 2 * PAD
            rgba, meta = gen(rng, w, h, idx)
            x, y = gx * cw + PAD, gy * ch + PAD
            img[y:y + h, x:x + w] = rgba
            s = {"name": "%s_%d" % (name, idx), "x": x, "y": y, "w": w, "h": h, "world_size_m": world}
            s.update(meta)
            sprites.append(s)
            idx += 1
    path = os.path.join(OUT, name + ".png")
    Image.fromarray(img, "RGBA").save(path, optimize=True)
    quantize_premultiplied(path)
    return {"file": name + ".png", "size": [S, S], "cell": [cw, ch], "padding_px": PAD, "notes": notes, "sprites": sprites}


def main():
    os.makedirs(OUT, exist_ok=True)
    only = None
    seed = 4242
    a = sys.argv[1:]
    if "--only" in a:
        only = a[a.index("--only") + 1].split(",")
    if "--seed" in a:
        seed = int(a[a.index("--seed") + 1])
    meta_path = os.path.join(OUT, "clouds.json")
    atl = {}
    if os.path.exists(meta_path):
        atl = json.load(open(meta_path)).get("atlases", {})
    for k, name in enumerate(TYPES):
        if only and name not in only:
            continue
        atl[name] = build(name, seed + 101 * k)
        print("built", name, os.path.getsize(os.path.join(OUT, name + ".png")))
    doc = {
        "schema": "vc.sky.clouds.v1",
        "licence": "CC0-1.0 (original procedural work, tools/assets2/sky_clouds.py)",
        "colour_space": "sRGB",
        "premultiplied_alpha": True,
        "storage": "8-bit palette PNG with a full alpha table (pngquant); decodes to RGBA",
        "blend": "GL_ONE, GL_ONE_MINUS_SRC_ALPHA (premultiplied)",
        "lighting": "baked: sun from the upper left at about 45 deg elevation, neutral white; tint RGB at runtime by sun/ambient colour",
        "rect_units": "pixels, origin top-left; every rect sits in its own cell with >= 4 px fully transparent padding and alpha fades to 0 inside the rect",
        "world_size_m": "suggested default [width, height] in metres for a billboard or layer quad; scale to the METAR layer (docs/research/metar-to-sky.md)",
        "base_v": "fraction of the rect height (from the top) where the cloud base sits; anchor the billboard there",
        "atlases": {k: atl[k] for k in TYPES if k in atl},
    }
    json.dump(doc, open(meta_path, "w"), indent=1)


if __name__ == "__main__":
    main()
