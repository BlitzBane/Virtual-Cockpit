"""Sun, moon and moon-phase textures for assets2 section 4 (assets/sky/).

  python3 tools/assets2/sky_bodies.py

sun.png (512x512 RGBA, premultiplied): limb-darkened disc of radius SUN_R px plus a soft glow that reaches zero
before the edge. Intended for additive or premultiplied blending; size the quad so the disc spans 0.53 deg.
moon.png (512x512 RGBA): full moon. moon_phases.png (4096x512 RGBA): 8 phases, index 0 = new, 2 = first quarter,
4 = full, 6 = last quarter, lit limb on the right while waxing (northern-hemisphere view).
The lunar surface is procedural (noise maria + random craters); it is NOT a map of the real Moon. CC0.
"""
import json
import math
import os

import sys

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from sky_png import quantize_premultiplied  # noqa: E402

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "assets", "sky")
N = 512
SUN_R = 40
MOON_R = 240


def up(grid, w, h):
    return np.asarray(Image.fromarray(grid.astype(np.float32), "F").resize((w, h), Image.BICUBIC))


def fbm(rng, n, base_px, octaves=5, gain=0.5):
    acc = np.zeros((n, n), np.float32)
    amp, tot, f = 1.0, 0.0, 1.0
    for _ in range(octaves):
        g = max(2, int(n / base_px * f) + 3)
        acc += amp * up(rng.random((g, g)), n, n)
        tot += amp
        amp *= gain
        f *= 2
    acc /= tot
    lo, hi = np.percentile(acc, 1), np.percentile(acc, 99)
    return np.clip((acc - lo) / (hi - lo), 0, 1)


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def save_premul(rgb, a, path):
    a = np.clip(a, 0, 1)
    rgb = np.minimum(np.clip(rgb, 0, 1) * a[..., None], a[..., None])
    Image.fromarray((np.round(np.dstack([rgb, a]) * 255)).astype(np.uint8), "RGBA").save(path, optimize=True)


def sun():
    c = (N - 1) / 2.0
    y, x = np.mgrid[0:N, 0:N].astype(np.float32)
    r = np.sqrt((x - c) ** 2 + (y - c) ** 2)
    mu = np.sqrt(np.clip(1 - (r / SUN_R) ** 2, 0, 1))
    limb = 1 - 0.6 * (1 - mu)                       # linear limb darkening, u = 0.6 (approximate, visible band)
    disc = smoothstep(SUN_R + 1.0, SUN_R - 1.0, r)
    d = np.maximum(r - SUN_R, 0)
    glow = (0.40 * np.exp(-d / 9.0) + 0.18 * np.exp(-d / 35.0) + 0.08 * np.exp(-d / 100.0)) * smoothstep(N / 2 - 2, 90, r)
    disc_col = np.array([1.0, 0.97, 0.90])
    glow_col = np.array([1.0, 0.86, 0.62])
    lum_disc = disc * limb
    a = np.clip(lum_disc + glow * (1 - disc), 0, 1)
    rgb = (disc_col * lum_disc[..., None] + glow_col * (glow * (1 - disc))[..., None]) / np.maximum(a, 1e-6)[..., None]
    save_premul(rgb, a, os.path.join(OUT, "sun.png"))


def moon_surface(seed=7):
    """Albedo and height on the visible hemisphere (orthographic, radius MOON_R in an N x N tile)."""
    rng = np.random.default_rng(seed)
    c = (N - 1) / 2.0
    y, x = np.mgrid[0:N, 0:N].astype(np.float32)
    X, Y = (x - c) / MOON_R, (c - y) / MOON_R
    R2 = X * X + Y * Y
    Z = np.sqrt(np.clip(1 - R2, 0, 1))
    warp = fbm(rng, N, 90, 4)
    base = fbm(rng, N, 170, 6, 0.55)
    base = np.asarray(Image.fromarray(base.astype(np.float32), 'F').transform((N, N), Image.AFFINE, (1, 0.25, -60, 0.15, 1, -40), Image.BICUBIC)) * 0.6 + base * 0.4 + 0.25 * (warp - 0.5)
    maria = smoothstep(0.50, 0.78, base)
    detail = fbm(rng, N, 14, 4)
    mid = fbm(rng, N, 50, 4)
    albedo = 0.80 - 0.26 * maria + 0.07 * (mid - 0.5) + 0.06 * (detail - 0.5)
    height = np.zeros((N, N), np.float32)
    # craters: power-law sizes, foreshortened toward the limb
    nc = 420
    for i in range(nc):
        rad = 0.012 * (1.0 / (1 - rng.random() * 0.985)) ** 0.6
        rad = min(rad, 0.14)
        u, v = rng.uniform(-1, 1), rng.uniform(-1, 1)
        if u * u + v * v > 0.97:
            continue
        px, py = int(c + u * MOON_R), int(c - v * MOON_R)
        if maria[py, px] > 0.5 and rng.random() < 0.75:
            continue
        zc = math.sqrt(max(0.0, 1 - u * u - v * v))
        # local distance on the sphere surface (approx.): undo foreshortening along the radial direction
        rr = math.sqrt(u * u + v * v) + 1e-6
        ru, rv = u / rr, v / rr
        du, dv = X - u, Y - v
        along = du * ru + dv * rv
        perp = -du * rv + dv * ru
        d = np.sqrt((along / max(zc, 0.15)) ** 2 + perp ** 2) / rad
        m = d < 1.6
        if not m.any():
            continue
        bowl = np.where(d < 1.0, -(1 - d * d) * 0.8, 0) + np.exp(-((d - 1.0) / 0.18) ** 2) * 0.35
        height[m] += (bowl[m] * rad)
        fresh = rng.random() < 0.08 and rad < 0.05
        albedo[m] += np.exp(-((d[m] - 1.0) / 0.25) ** 2) * (0.06 if fresh else 0.025)
        if fresh:  # bright ray system
            ang = np.arctan2(perp, along)
            rays = np.clip(np.cos(ang * rng.integers(5, 9) + rng.uniform(0, 6)), 0, 1) ** 3
            mm = (d > 1.0) & (d < 7.0)
            albedo[mm] += rays[mm] * 0.035 * np.exp(-(d[mm] - 1) / 2.5)
    disc = smoothstep(1.0 + 1.0 / MOON_R, 1.0 - 1.0 / MOON_R, np.sqrt(R2))
    return X, Y, Z, np.clip(albedo, 0.2, 1.0), height, disc


def moon_image(X, Y, Z, albedo, height, disc, elong_deg):
    """elong_deg: Sun-Moon elongation; 0 = new, 180 = full. Waxing: Sun to the right."""
    e = math.radians(elong_deg)
    s = np.array([math.sin(e), 0.0, -math.cos(e)])
    gy, gx = np.gradient(height * MOON_R)
    nx, ny, nz = X - gx * 0.12, Y + gy * 0.12, Z
    inv = 1 / np.sqrt(nx * nx + ny * ny + nz * nz + 1e-9)
    nx, ny, nz = nx * inv, ny * inv, nz * inv
    mu0 = nx * s[0] + ny * s[1] + nz * s[2]
    mu = np.clip(nz, 1e-3, 1)
    ls = np.where(mu0 > 0, 2 * np.maximum(mu0, 0) / (np.maximum(mu0, 0) + mu), 0)              # Lommel-Seeliger: nearly flat full disc
    lit = np.clip(ls, 0, 1.2) * smoothstep(-0.01, 0.05, mu0)
    col = np.array([0.98, 0.96, 0.92])
    rgb = albedo[..., None] * col * np.clip(lit, 0, 1)[..., None]
    earthshine = 0.035 * albedo[..., None] * np.array([0.8, 0.88, 1.0]) * (1 - np.clip(lit, 0, 1))[..., None]
    rgb = rgb + earthshine
    cover = np.clip(lit, 0, 1)
    a = disc * (0.12 + 0.88 * cover)
    rgb = np.minimum(rgb / np.maximum(a, 1e-6)[..., None], 1.0)
    return rgb, a


def main():
    os.makedirs(OUT, exist_ok=True)
    sun()
    X, Y, Z, albedo, height, disc = moon_surface()
    rgb, a = moon_image(X, Y, Z, albedo, height, disc, 180)
    a = disc  # full moon: opaque disc
    save_premul(rgb, a, os.path.join(OUT, "moon.png"))
    strip = np.zeros((N, N * 8, 4), np.float32)
    names = ["new", "waxing_crescent", "first_quarter", "waxing_gibbous", "full", "waning_gibbous", "last_quarter", "waning_crescent"]
    for k in range(8):
        el = k * 45.0 if k <= 4 else (360 - k * 45.0)
        rgb, a = moon_image(X, Y, Z, albedo, height, disc, el)
        if k > 4:                      # waning: lit limb on the left
            rgb, a = rgb[:, ::-1], a[:, ::-1]
            rgb_al, a_al = rgb, a
        strip[:, k * N:(k + 1) * N, :3] = np.minimum(np.clip(rgb, 0, 1) * a[..., None], a[..., None])
        strip[:, k * N:(k + 1) * N, 3] = a
    Image.fromarray(np.round(strip * 255).astype(np.uint8), "RGBA").save(os.path.join(OUT, "moon_phases.png"), optimize=True)
    quantize_premultiplied(os.path.join(OUT, "moon_phases.png"))
    return names


if __name__ == "__main__":
    print(main())
