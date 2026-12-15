"""Procedural texture atlases (one 2048x2048 PNG + JSON per category).
Every pixel is generated here with numpy - no third-party images.

Usage (inside Blender): from atlas import build_atlas; build_atlas("airport")
CC0 1.0 - see assets/kit/LICENSE.
"""
import math

import numpy as np

from common import Atlas, Canvas, pnoise

# ---------------------------------------------------------------- shared painters


NIGHT = {"lit": False}  # set per category: glazing becomes lit windows in the night atlas


def light_glass(c, x0, y0, x1, y1, seed, bay_m=1.5, p_on=0.62):
    """Night atlas: split a glazed rectangle into bays and switch each bay on/off pseudo-randomly."""
    rng = np.random.default_rng(seed + 7919)
    p = c.ppm
    nb = max(1, int(round((x1 - x0) / bay_m)))
    bw = (x1 - x0) / nb
    for i in range(nb):
        if rng.random() > p_on:
            continue
        level = 0.55 + 0.45 * rng.random()
        ys, xs = c._idx((x0 + i * bw) * p, c.h - y1 * p, (x0 + (i + 1) * bw) * p, c.h - y0 * p, True)
        if len(xs) and len(ys):
            c.light(ys, xs, level)


def glass(c, x0, y0, x1, y1, lo=(0.14, 0.2, 0.25), hi=(0.48, 0.58, 0.66), seed=5, streak=True):
    c.vgrad_m(x0, y0, x1, y1, lo, hi)
    if NIGHT["lit"]:
        light_glass(c, x0, y0, x1, y1, seed)
    p = c.ppm
    ys, xs = c._idx(x0 * p, c.h - y1 * p, x1 * p, c.h - y0 * p, True)
    if len(xs) and len(ys) and streak:
        n = pnoise(c.h, c.w, (2, 3), seed, 3)
        sub = n[np.ix_(ys, xs)]
        c.a[np.ix_(ys, xs, [0, 1, 2])] *= (0.85 + 0.3 * sub)[..., None]


def ribs(c, spacing_px, amp=0.12, vertical=True, x0=0, x1=None, y0=0, y1=None):
    """Sinusoidal corrugation shading. spacing must divide the tile size to stay seamless."""
    x1 = c.w if x1 is None else x1
    y1 = c.h if y1 is None else y1
    if vertical:
        k = np.arange(c.w)
        s = 1 + amp * np.sin(2 * np.pi * k / spacing_px)
        c.a[y0:y1, x0:x1, :3] *= s[x0:x1][None, :, None]
    else:
        k = np.arange(c.h)
        s = 1 + amp * np.sin(2 * np.pi * k / spacing_px)
        c.a[y0:y1, x0:x1, :3] *= s[y0:y1][:, None, None]


def radial(size, inner, outer, edge=0.8):
    y, x = np.mgrid[0:size, 0:size]
    r = np.hypot(x - (size - 1) / 2, y - (size - 1) / 2) / (size / 2)
    t = np.clip(r, 0, 1)[..., None]
    a = np.zeros((size, size, 4), np.float32)
    a[..., :3] = np.asarray(inner) * (1 - t) + np.asarray(outer) * edge * t
    a[..., 3] = 1
    return a


def window(c, x0, y0, x1, y1, frame=(0.92, 0.92, 0.9), fw=0.06, mull=True, lo=None, hi=None, seed=5):
    c.rect_m(x0, y0, x1, y1, frame)
    glass(c, x0 + fw, y0 + fw, x1 - fw, y1 - fw, lo or (0.16, 0.21, 0.27), hi or (0.45, 0.54, 0.6), seed)
    if mull:
        m = (x0 + x1) / 2
        c.rect_m(m - fw / 2, y0, m + fw / 2, y1, frame)


# ---------------------------------------------------------------- airport


def airport():
    A = Atlas("airport")
    MUL = (0.80, 0.82, 0.84)
    # glass curtain wall: 6 m x 4.5 m tile
    c = Canvas(384, 288, (0.3, 0.4, 0.45), ppm=64)
    glass(c, 0, 0, 6, 4.5, seed=3)
    c.rect_m(0, 0.0, 6, 0.42, (0.2, 0.23, 0.26))
    for k in range(4):
        c.rect_m(k * 1.5 - 0.05, 0, k * 1.5 + 0.05, 4.5, MUL)
    c.rect_m(0, -0.05, 6, 0.05, MUL)
    c.rect_m(0, 0.40, 6, 0.46, MUL)
    c.rect_m(0, 2.95, 6, 3.01, MUL)
    A.add("glass_curtain", c.clamp(), kind="tile", tile_m=(6, 4.5), pad=12)

    # terminal lower level (airside): 8 m wide, fitted to 5.5 m height
    c = Canvas(512, 352, (0.79, 0.8, 0.79), ppm=64)
    c.noise(0.06, (4, 4), 11)
    c.rect_m(0, 0, 8, 0.45, (0.46, 0.46, 0.45))
    for x in (0, 2, 4, 6):
        c.rect_m(x - 0.02, 0.45, x + 0.02, 5.5, (0.6, 0.61, 0.61))
    for y in (1.6, 2.7, 5.0):
        c.rect_m(0, y - 0.02, 8, y + 0.02, (0.6, 0.61, 0.61))
    glass(c, 0, 3.4, 8, 4.6, seed=12)
    for x in range(8):
        c.rect_m(x - 0.04, 3.4, x + 0.04, 4.6, (0.7, 0.72, 0.74))
    c.rect_m(0, 3.36, 8, 3.42, (0.7, 0.72, 0.74))
    c.rect_m(0, 4.58, 8, 4.64, (0.7, 0.72, 0.74))
    A.add("terminal_lower", c.clamp(), kind="tile", tile_m=(8, 5.5), pad=12)

    # terminal lower level (landside): glazed frontage with a sliding door pair per 8 m
    c = Canvas(512, 352, (0.85, 0.86, 0.85), ppm=64)
    glass(c, 0, 0.15, 8, 5.0, lo=(0.12, 0.16, 0.2), hi=(0.42, 0.5, 0.56), seed=13)
    c.rect_m(0, 0, 8, 0.15, (0.5, 0.5, 0.5))
    c.rect_m(0, 5.0, 8, 5.5, (0.88, 0.88, 0.86))
    for x in (0, 2, 6):
        c.rect_m(x - 0.05, 0.15, x + 0.05, 5.0, (0.3, 0.32, 0.34))
    for y in (2.7, 4.0):
        c.rect_m(0, y - 0.04, 8, y + 0.04, (0.3, 0.32, 0.34))
    c.rect_m(2.9, 0.15, 5.1, 2.7, (0.25, 0.27, 0.29))
    glass(c, 3.0, 0.15, 3.97, 2.6, lo=(0.08, 0.1, 0.12), hi=(0.25, 0.3, 0.33), seed=14)
    glass(c, 4.03, 0.15, 5.0, 2.6, lo=(0.08, 0.1, 0.12), hi=(0.25, 0.3, 0.33), seed=15)
    A.add("terminal_landside", c.clamp(), kind="tile", tile_m=(8, 5.5), pad=12)

    # roof membrane 12 m
    c = Canvas(256, 256, (0.63, 0.64, 0.63), ppm=256 / 12)
    c.noise(0.1, (6, 6), 21)
    for k in range(6):
        c.rect_m(k * 2 - 0.05, 0, k * 2 + 0.05, 12, (0.7, 0.71, 0.7))
    A.add("roof_membrane", c.clamp(), kind="tile", tile_m=(12, 12), pad=8)

    # profiled metal cladding, 4 m tile, three colours
    for name, col, seed in (("cladding_grey", (0.74, 0.76, 0.77), 31), ("cladding_blue", (0.42, 0.5, 0.58), 32),
                            ("cladding_sand", (0.76, 0.72, 0.6), 33)):
        c = Canvas(256, 256, col, ppm=64)
        ribs(c, 16, 0.13)
        c.noise(0.06, (4, 8), seed)
        c.rect(0, 0, 256, 2, mul=0.75)
        A.add(name, c.clamp(), kind="tile", tile_m=(4, 4), pad=8)

    # hangar door leaf: 6 m wide, fitted vertically to the door height
    c = Canvas(384, 512, (0.73, 0.75, 0.77), ppm=64)
    ribs(c, 12, 0.1, vertical=False)
    c.rect(0, 0, 384, 512, mul=1.0)
    c.rect(-3, 0, 3, 512, (0.35, 0.37, 0.39))
    c.rect(189, 0, 195, 512, (0.6, 0.62, 0.64))
    for k in range(3):
        x0 = 20 + k * 120
        c.rect(x0, 60, x0 + 104, 112, (0.86, 0.87, 0.88))
        g = Canvas(96, 44, (0, 0, 0), ppm=1)
        glass(g, 0, 0, 96, 44, seed=40 + k)
        c.a[64:108, x0 + 4:x0 + 100] = g.a
    c.rect(0, 496, 384, 512, (0.15, 0.15, 0.16))
    c.rect(0, 0, 384, 10, (0.5, 0.52, 0.54))
    c.noise(0.05, (4, 4), 41)
    A.add("hangar_door", c.clamp(), kind="tile", tile_m=(6, 0), pad=8, notes="tile horizontally every 6 m, fit vertically to door height")

    # roller shutter door, fitted
    c = Canvas(256, 256, (0.7, 0.72, 0.74))
    ribs(c, 8, 0.15, vertical=False)
    c.rect(0, 0, 256, 30, (0.5, 0.52, 0.54))
    c.rect(0, 0, 12, 256, (0.4, 0.42, 0.44))
    c.rect(244, 0, 256, 256, (0.4, 0.42, 0.44))
    c.rect(0, 248, 256, 256, (0.2, 0.2, 0.2))
    A.add("roller_door", c.clamp(), kind="fit", pad=6, pad_mode="edge")

    # board-formed concrete, 6 m tile
    c = Canvas(256, 256, (0.74, 0.73, 0.7), ppm=256 / 6)
    c.noise(0.14, (6, 6), 51)
    for k in range(4):
        c.rect_m(k * 1.5 - 0.03, 0, k * 1.5 + 0.03, 6, (0.66, 0.65, 0.63))
        c.rect_m(0, k * 1.5 - 0.03, 6, k * 1.5 + 0.03, (0.66, 0.65, 0.63))
    for i in range(8):
        for j in range(8):
            c.rect_m(i * 0.75 + 0.36, j * 0.75 + 0.36, i * 0.75 + 0.42, j * 0.75 + 0.42, (0.56, 0.55, 0.53))
    A.add("concrete", c.clamp(), kind="tile", tile_m=(6, 6), pad=8)

    # tower cab glazing, one facet per region
    c = Canvas(128, 256, (0.85, 0.86, 0.87))
    g = Canvas(116, 244, (0, 0, 0), ppm=1)
    glass(g, 0, 0, 116, 244, lo=(0.08, 0.16, 0.18), hi=(0.36, 0.5, 0.55), seed=61)
    c.a[6:250, 6:122] = g.a
    c.rect(0, 70, 128, 74, (0.85, 0.86, 0.87))
    A.add("tower_glass", c.clamp(), kind="fit", pad=6, pad_mode="edge")

    # radome panel lines, 2 m tile
    c = Canvas(256, 256, (0.93, 0.93, 0.91))
    Y, X = np.mgrid[0:256, 0:256]
    m = ((X + 2 * Y) % 256 < 2) | ((X - 2 * Y) % 256 < 2) | (Y % 128 < 2)
    c.a[m, :3] = (0.8, 0.8, 0.79)
    c.noise(0.04, (4, 4), 71)
    A.add("radome_panels", c.clamp(), kind="tile", tile_m=(2, 2), pad=8)

    # tank shell: fitted to a 12 m high tank, seams every 2 m
    c = Canvas(256, 256, (0.9, 0.9, 0.88))
    n = pnoise(256, 256, (2, 16), 81, 3)
    c.a[..., :3] *= (0.95 + 0.07 * n)[..., None]
    for k in range(1, 6):
        c.rect(0, k * 256 / 6 - 1, 256, k * 256 / 6 + 1, (0.74, 0.75, 0.74))
    c.rect(-1, 0, 1, 256, (0.74, 0.75, 0.74))
    c.rect(0, 246, 256, 256, (0.55, 0.55, 0.53))
    A.add("tank_shell", c.clamp(), kind="tile", tile_m=(6.28, 12), pad=8)

    # jet bridge tunnel side: 6 m tile, fitted to 3 m height
    c = Canvas(384, 192, (0.82, 0.83, 0.84), ppm=64)
    ribs(c, 16, 0.08)
    glass(c, 0, 1.0, 6, 2.25, lo=(0.1, 0.13, 0.16), hi=(0.35, 0.42, 0.47), seed=91)
    for k in range(4):
        c.rect_m(k * 1.5 - 0.06, 1.0, k * 1.5 + 0.06, 2.25, (0.75, 0.76, 0.77))
    c.rect_m(0, 0, 6, 0.18, (0.45, 0.46, 0.47))
    c.rect_m(0, 2.85, 6, 3.0, (0.6, 0.61, 0.62))
    A.add("jetbridge_side", c.clamp(), kind="tile", tile_m=(6, 3), pad=8)

    # office windows (tower bases, annexes): 6 m x 4 m
    c = Canvas(384, 256, (0.86, 0.86, 0.84), ppm=64)
    c.noise(0.06, (4, 4), 101)
    for cx in (1.5, 4.5):
        window(c, cx - 1.0, 1.0, cx + 1.0, 2.7, frame=(0.75, 0.77, 0.78), seed=int(cx * 10))
    c.rect_m(0, -0.04, 6, 0.04, (0.7, 0.7, 0.68))
    A.add("office_windows", c.clamp(), kind="tile", tile_m=(6, 4), pad=8)

    # personnel door, fitted
    c = Canvas(128, 256, (0.55, 0.58, 0.6))
    c.rect(0, 0, 128, 8, (0.3, 0.3, 0.3))
    c.rect(0, 0, 8, 256, (0.3, 0.3, 0.3))
    c.rect(120, 0, 128, 256, (0.3, 0.3, 0.3))
    c.rect(40, 40, 88, 100, (0.2, 0.25, 0.3))
    c.rect(96, 130, 110, 140, (0.8, 0.8, 0.8))
    A.add("door_personnel", c.clamp(), kind="fit", pad=6, pad_mode="edge")

    A.add("lamp_red", radial(32, (1.0, 0.2, 0.12), (0.9, 0.05, 0.03)), kind="fit", pad=4, pad_mode="edge", emissive=True)
    A.swatches({
        "concrete_light": (0.75, 0.74, 0.71), "concrete_dark": (0.48, 0.48, 0.47), "white": (0.9, 0.9, 0.88),
        "panel_grey": (0.65, 0.67, 0.68), "dark_metal": (0.22, 0.23, 0.25), "black": (0.06, 0.06, 0.06),
        "glass_dark": (0.12, 0.17, 0.2), "roof_grey": (0.55, 0.56, 0.56), "steel": (0.6, 0.62, 0.64),
        "bellows": (0.16, 0.16, 0.17), "safety_yellow": (0.95, 0.75, 0.1), "orange": (0.9, 0.42, 0.1),
        "rubber": (0.08, 0.08, 0.08), "radome_white": (0.93, 0.93, 0.9), "blue_grey": (0.42, 0.5, 0.58),
        "sand": (0.76, 0.72, 0.6), "red_white_mast": (0.85, 0.2, 0.15),
    })
    return A


# ---------------------------------------------------------------- airside


def airside():
    A = Atlas("airside")
    # windsock: five bands along the sock (t = 0 at the mouth)
    c = Canvas(64, 320, (1, 1, 1))
    for k in range(5):
        col = (0.96, 0.42, 0.05) if k % 2 == 0 else (0.95, 0.95, 0.93)
        c.rect(0, 320 - (k + 1) * 64, 64, 320 - k * 64, col, wrap=False)
    c.noise(0.08, (2, 8), 201)
    A.add("windsock", c.clamp(), kind="fit", pad=4, pad_mode="edge")

    # apron bus side, fitted (front at u=0)
    ppm = 1024 / 13.1
    c = Canvas(1024, 256, (0.88, 0.89, 0.9), ppm=ppm)
    c.noise(0.03, (2, 8), 211)
    H = 256 / ppm
    c.rect_m(0, 0, 13.1, 0.45, (0.3, 0.31, 0.32))
    glass(c, 0.35, 1.05, 12.8, 2.6, lo=(0.08, 0.1, 0.13), hi=(0.3, 0.36, 0.42), seed=212)
    x = 0.35
    while x < 12.8:
        c.rect_m(x - 0.05, 1.05, x + 0.05, 2.6, (0.15, 0.16, 0.17))
        x += 1.45
    for d0 in (4.0, 7.2):
        c.rect_m(d0 - 0.06, 0.3, d0 + 1.66, 2.72, (0.2, 0.21, 0.22))
        glass(c, d0, 0.35, d0 + 0.78, 2.65, lo=(0.06, 0.08, 0.1), hi=(0.28, 0.33, 0.38), seed=213)
        glass(c, d0 + 0.82, 0.35, d0 + 1.6, 2.65, lo=(0.06, 0.08, 0.1), hi=(0.28, 0.33, 0.38), seed=214)
    Y, X = np.mgrid[0:256, 0:1024]
    for wx in (2.4, 10.7):
        m = (np.hypot(X / ppm - wx, (256 - Y) / ppm - 0.35) < 0.62)
        c.a[m, :3] = (0.08, 0.08, 0.08)
    c.rect_m(0, H - 0.12, 13.1, H, (0.8, 0.81, 0.82))
    A.add("bus_side", c.clamp(), kind="fit", pad=4, pad_mode="edge")

    def vehicle_face(name, kind):
        c = Canvas(256, 256, (0.88, 0.89, 0.9) if kind != "truck" else (0.9, 0.9, 0.88))
        c.rect(0, 226, 256, 256, (0.25, 0.25, 0.26))
        if kind == "bus_front":
            g = Canvas(224, 120, (0, 0, 0), ppm=1)
            glass(g, 0, 0, 224, 120, lo=(0.06, 0.08, 0.1), hi=(0.3, 0.36, 0.42), seed=221)
            c.a[24:144, 16:240] = g.a
            c.rect(126, 24, 130, 144, (0.15, 0.15, 0.15))
            c.rect(10, 6, 246, 20, (0.12, 0.12, 0.13))
            for x0 in (20, 196):
                c.rect(x0, 182, x0 + 40, 200, (0.95, 0.95, 0.85))
        elif kind == "bus_rear":
            g = Canvas(180, 70, (0, 0, 0), ppm=1)
            glass(g, 0, 0, 180, 70, lo=(0.06, 0.08, 0.1), hi=(0.3, 0.36, 0.42), seed=222)
            c.a[40:110, 38:218] = g.a
            for x0 in (14, 222):
                c.rect(x0, 150, x0 + 20, 200, (0.7, 0.08, 0.06))
            c.rect(70, 160, 186, 200, (0.75, 0.76, 0.77))
        elif kind == "truck":
            g = Canvas(230, 90, (0, 0, 0), ppm=1)
            glass(g, 0, 0, 230, 90, lo=(0.06, 0.08, 0.1), hi=(0.3, 0.36, 0.42), seed=223)
            c.a[16:106, 13:243] = g.a
            for k in range(6):
                c.rect(70, 140 + k * 10, 186, 145 + k * 10, (0.18, 0.18, 0.19))
            for x0 in (18, 200):
                c.rect(x0, 150, x0 + 38, 172, (0.95, 0.95, 0.85))
        elif kind == "truck_side":
            c.rect(30, 30, 230, 226, (0.78, 0.79, 0.8))
            c.rect(34, 34, 226, 222, (0.9, 0.9, 0.88))
            g = Canvas(170, 80, (0, 0, 0), ppm=1)
            glass(g, 0, 0, 170, 80, lo=(0.06, 0.08, 0.1), hi=(0.3, 0.36, 0.42), seed=224)
            c.a[44:124, 46:216] = g.a
            c.rect(180, 140, 210, 148, (0.3, 0.3, 0.3))
        c.noise(0.03, (2, 2), 225)
        A.add(name, c.clamp(), kind="fit", pad=4, pad_mode="edge")
    vehicle_face("bus_front", "bus_front")
    vehicle_face("bus_rear", "bus_rear")
    vehicle_face("truck_front", "truck")
    vehicle_face("truck_side", "truck_side")

    # vehicle window (cab glazing with frame), fitted
    c = Canvas(128, 128, (0.2, 0.2, 0.21))
    g = Canvas(116, 116, (0, 0, 0), ppm=1)
    glass(g, 0, 0, 116, 116, lo=(0.06, 0.08, 0.1), hi=(0.32, 0.38, 0.44), seed=231)
    c.a[6:122, 6:122] = g.a
    A.add("cab_window", c.clamp(), kind="fit", pad=4, pad_mode="edge")

    c = Canvas(128, 128, (0.95, 0.75, 0.1))
    Y, X = np.mgrid[0:128, 0:128]
    c.a[((X + Y) // 32) % 2 == 1, :3] = (0.08, 0.08, 0.08)
    A.add("hazard_stripes", c.clamp(), kind="tile", tile_m=(1, 1), pad=8)

    c = Canvas(128, 128, (0.58, 0.6, 0.62))
    for i in range(8):
        for j in range(8):
            x0, y0 = i * 16 + (8 if j % 2 else 0), j * 16
            if (i + j) % 2:
                c.rect(x0 + 3, y0 + 6, x0 + 13, y0 + 9, (0.72, 0.74, 0.76))
            else:
                c.rect(x0 + 6, y0 + 3, x0 + 9, y0 + 13, (0.72, 0.74, 0.76))
    A.add("tread_plate", c.clamp(), kind="tile", tile_m=(1, 1), pad=8)

    # aluminium fuel tank shell: s around (128 px), t along the tank (512 px)
    c = Canvas(128, 512, (0.8, 0.82, 0.83))
    n = pnoise(512, 128, (16, 2), 241, 3)
    c.a[..., :3] *= (0.94 + 0.1 * n)[..., None]
    for k in range(1, 5):
        c.rect(0, k * 512 / 5 - 2, 128, k * 512 / 5 + 2, (0.66, 0.68, 0.7))
    A.add("tank_truck_shell", c.clamp(), kind="fit", pad=4, pad_mode="edge")

    c = Canvas(64, 64, (0, 0, 0))
    Y, X = np.mgrid[0:64, 0:64]
    r = np.hypot(X - 31.5, Y - 31.5) / 32
    c.a[..., :3] = np.where((r > 0.62)[..., None], (0.07, 0.07, 0.07), np.where((r > 0.25)[..., None], (0.62, 0.63, 0.64), (0.4, 0.41, 0.42)))
    A.add("wheel_hub", c.clamp(), kind="fit", pad=4, pad_mode="edge")

    for name, inner in (("lens_white", (1.0, 0.97, 0.86)), ("lens_green", (0.35, 1.0, 0.5)), ("lens_red", (1.0, 0.22, 0.14)),
                        ("lens_yellow", (1.0, 0.82, 0.3))):
        A.add(name, radial(64, inner, tuple(v * 0.85 for v in inner), edge=1.0), kind="fit", pad=4, pad_mode="edge", emissive=True)

    A.swatches({
        "safety_yellow": (0.96, 0.74, 0.08), "white": (0.92, 0.92, 0.9), "light_grey": (0.75, 0.76, 0.77),
        "mid_grey": (0.5, 0.51, 0.52), "dark_grey": (0.22, 0.23, 0.24), "black": (0.05, 0.05, 0.05),
        "rubber": (0.07, 0.07, 0.07), "glass_dark": (0.1, 0.14, 0.17), "red": (0.75, 0.1, 0.08),
        "orange": (0.95, 0.42, 0.05), "concrete": (0.66, 0.65, 0.62), "steel": (0.6, 0.62, 0.64),
        "amber": (0.95, 0.6, 0.1), "olive_grey": (0.42, 0.44, 0.4), "fixture_yellow": (0.9, 0.72, 0.12),
    })
    return A


# ---------------------------------------------------------------- city

FACADES = {
    # name: (tile width m, tile height m, px w, px h)
    "facade_residential": (6.0, 3.0, 512, 256),
    "facade_residential_ground": (6.0, 3.5, 512, 299),
    "facade_commercial": (8.0, 4.0, 512, 256),
    "facade_commercial_ground": (8.0, 5.0, 512, 320),
    "facade_industrial": (6.0, 6.0, 512, 512),
    "facade_industrial_ground": (6.0, 6.0, 512, 512),
    "facade_highrise": (4.5, 3.75, 512, 427),
    "facade_highrise_ground": (4.5, 6.0, 512, 683),
}


def city():
    A = Atlas("city")

    def cv(name, col):
        tw, th, pw, ph = FACADES[name]
        return Canvas(pw, ph, col, ppm=pw / tw)

    def add(name, c, **meta):
        tw, th, _, _ = FACADES[name]
        A.add(name, c.clamp(), kind="tile", tile_m=(tw, th), pad=16, **meta)

    WIN = (0.93, 0.93, 0.9)
    # residential upper floor: two 3 m bays, one with a balcony
    c = cv("facade_residential", (0.84, 0.8, 0.72))
    c.noise(0.08, (4, 4), 301)
    c.rect_m(0, 0, 6, 0.25, (0.76, 0.72, 0.66))
    c.rect_m(0, 0.25, 6, 0.28, (0.7, 0.66, 0.6))
    window(c, 0.8, 0.9, 2.2, 2.4, WIN, seed=302)
    c.rect_m(0.75, 0.82, 2.25, 0.9, (0.9, 0.88, 0.84))
    c.rect_m(0.8, 2.4, 2.2, 2.48, (0.74, 0.7, 0.64))
    window(c, 3.6, 0.3, 4.5, 2.45, WIN, mull=False, seed=303)
    window(c, 4.7, 0.9, 5.6, 2.4, WIN, mull=False, seed=304)
    c.rect_m(3.3, 0.15, 5.9, 0.32, (0.66, 0.64, 0.6))
    c.rect_m(3.3, 1.12, 5.9, 1.2, (0.22, 0.23, 0.24))
    c.rect_m(3.3, 0.32, 5.9, 0.38, (0.22, 0.23, 0.24))
    x = 3.3
    while x < 5.9:
        c.rect_m(x, 0.32, x + 0.025, 1.12, (0.22, 0.23, 0.24))
        x += 0.12
    add("facade_residential", c, set="residential", role="upper", floor_height_m=3.0, bay_width_m=3.0)

    c = cv("facade_residential_ground", (0.84, 0.8, 0.72))
    c.noise(0.08, (4, 4), 311)
    c.rect_m(0, 0, 6, 0.6, (0.6, 0.58, 0.54))
    for x in (0.0, 1.5, 3.0, 4.5):
        c.rect_m(x - 0.015, 0, x + 0.015, 0.6, (0.48, 0.46, 0.43))
    c.rect_m(0, 0.3, 6, 0.32, (0.48, 0.46, 0.43))
    c.rect_m(0.8, 0.0, 2.2, 2.6, (0.9, 0.88, 0.84))
    c.rect_m(0.9, 0.0, 2.1, 2.5, (0.34, 0.25, 0.18))
    for y0 in (0.25, 1.35):
        c.rect_m(1.0, y0, 2.0, y0 + 0.9, (0.3, 0.22, 0.16))
    window(c, 3.8, 1.0, 5.2, 2.4, WIN, seed=312)
    x = 3.85
    while x < 5.2:
        c.rect_m(x, 1.0, x + 0.03, 2.4, (0.2, 0.2, 0.2))
        x += 0.18
    c.rect_m(0, 3.25, 6, 3.5, (0.76, 0.72, 0.66))
    add("facade_residential_ground", c, set="residential", role="ground", floor_height_m=3.5, bay_width_m=3.0)

    c = cv("facade_commercial", (0.7, 0.68, 0.64))
    c.noise(0.05, (4, 4), 321)
    glass(c, 0, 1.0, 8, 3.6, lo=(0.14, 0.23, 0.28), hi=(0.5, 0.62, 0.68), seed=322)
    for k in range(5):
        c.rect_m(k * 1.6 - 0.04, 1.0, k * 1.6 + 0.04, 3.6, (0.75, 0.77, 0.79))
    c.rect_m(0, 0.97, 8, 1.03, (0.75, 0.77, 0.79))
    c.rect_m(0, 3.57, 8, 3.63, (0.75, 0.77, 0.79))
    c.rect_m(0, -0.02, 8, 0.02, (0.6, 0.58, 0.55))
    add("facade_commercial", c, set="commercial", role="upper", floor_height_m=4.0, bay_width_m=1.6)

    c = cv("facade_commercial_ground", (0.7, 0.68, 0.64))
    c.noise(0.05, (4, 4), 331)
    glass(c, 0, 0.2, 8, 3.4, lo=(0.2, 0.22, 0.24), hi=(0.46, 0.52, 0.56), seed=332)
    n = pnoise(320, 512, (2, 8), 333, 2)
    c.a[int(320 - 1.6 * 64):int(320 - 0.2 * 64), :, :3] *= (0.9 + 0.35 * n[int(320 - 1.6 * 64):int(320 - 0.2 * 64)])[..., None]
    for x in (0, 2, 6):
        c.rect_m(x - 0.06, 0.2, x + 0.06, 3.4, (0.25, 0.27, 0.29))
    c.rect_m(3.1, 0.2, 4.9, 2.6, (0.25, 0.27, 0.29))
    glass(c, 3.2, 0.2, 3.97, 2.5, lo=(0.1, 0.11, 0.12), hi=(0.3, 0.33, 0.36), seed=334)
    glass(c, 4.03, 0.2, 4.8, 2.5, lo=(0.1, 0.11, 0.12), hi=(0.3, 0.33, 0.36), seed=335)
    c.rect_m(0, 2.6, 8, 2.66, (0.25, 0.27, 0.29))
    c.rect_m(0, 3.4, 8, 3.6, (0.25, 0.27, 0.29))
    c.rect_m(0.3, 3.65, 7.7, 4.45, (0.32, 0.35, 0.38))
    c.rect_m(0, 0, 8, 0.2, (0.5, 0.5, 0.5))
    add("facade_commercial_ground", c, set="commercial", role="ground", floor_height_m=5.0, bay_width_m=2.0)

    c = cv("facade_industrial", (0.72, 0.74, 0.73))
    ribs(c, 16, 0.12)
    c.noise(0.06, (4, 8), 341)
    p = c.ppm
    y0, y1 = int(c.h - 5.2 * p), int(c.h - 4.4 * p)
    c.a[y0:y1, :, :3] = (0.82, 0.84, 0.8)
    ribs(c, 16, 0.06, y0=y0, y1=y1)
    c.rect_m(0, 4.36, 6, 4.44, (0.5, 0.52, 0.52))
    c.rect_m(0, 5.16, 6, 5.24, (0.5, 0.52, 0.52))
    c.rect_m(0, -0.03, 6, 0.03, (0.45, 0.47, 0.47))
    c.rect_m(-0.04, 0, 0.04, 6, (0.55, 0.57, 0.57))
    add("facade_industrial", c, set="industrial", role="upper", floor_height_m=6.0, bay_width_m=6.0)

    c = cv("facade_industrial_ground", (0.72, 0.74, 0.73))
    ribs(c, 16, 0.12)
    c.noise(0.06, (4, 8), 351)
    c.rect_m(0, 0, 6, 1.2, (0.66, 0.65, 0.62))
    c.rect_m(0, 1.18, 6, 1.24, (0.5, 0.5, 0.48))
    c.rect_m(0.9, 0, 5.1, 4.75, (0.4, 0.42, 0.44))
    c.rect_m(1.0, 0, 5.0, 4.6, (0.66, 0.68, 0.7))
    ribs(c, 8, 0.15, vertical=False, x0=int(1.0 * c.ppm), x1=int(5.0 * c.ppm), y0=int(c.h - 4.6 * c.ppm), y1=c.h)
    c.rect_m(0.9, 4.6, 5.1, 5.1, (0.5, 0.52, 0.54))
    c.rect_m(-0.04, 0, 0.04, 6, (0.55, 0.57, 0.57))
    add("facade_industrial_ground", c, set="industrial", role="ground", floor_height_m=6.0, bay_width_m=6.0)

    c = cv("facade_highrise", (0.16, 0.18, 0.21))
    glass(c, 0, 0.9, 4.5, 3.75, lo=(0.12, 0.2, 0.28), hi=(0.44, 0.57, 0.68), seed=361)
    n = pnoise(c.h, c.w, (2, 2), 362, 2)
    c.a[..., :3] *= (0.92 + 0.16 * n)[..., None]
    for k in range(3):
        c.rect_m(k * 1.5 - 0.05, 0, k * 1.5 + 0.05, 3.75, (0.7, 0.72, 0.75))
    c.rect_m(0, -0.04, 4.5, 0.04, (0.7, 0.72, 0.75))
    c.rect_m(0, 0.87, 4.5, 0.93, (0.7, 0.72, 0.75))
    add("facade_highrise", c, set="highrise", role="upper", floor_height_m=3.75, bay_width_m=1.5)

    c = cv("facade_highrise_ground", (0.72, 0.7, 0.66))
    c.noise(0.05, (4, 4), 371)
    glass(c, 0, 0, 4.5, 4.8, lo=(0.1, 0.13, 0.16), hi=(0.38, 0.46, 0.52), seed=372)
    for k in range(3):
        c.rect_m(k * 1.5 - 0.06, 0, k * 1.5 + 0.06, 4.8, (0.3, 0.32, 0.34))
    c.rect_m(0, 2.97, 4.5, 3.03, (0.3, 0.32, 0.34))
    c.rect_m(0, 4.8, 4.5, 5.3, (0.28, 0.29, 0.3))
    add("facade_highrise_ground", c, set="highrise", role="ground", floor_height_m=6.0, bay_width_m=1.5)

    # roofs
    c = Canvas(256, 256, (0.56, 0.56, 0.55))
    n = pnoise(256, 256, (64, 64), 381, 2)
    c.a[..., :3] *= (0.75 + 0.5 * n)[..., None]
    A.add("roof_gravel", c.clamp(), kind="tile", tile_m=(5, 5), pad=8)
    c = Canvas(256, 256, (0.7, 0.71, 0.7), ppm=32)
    c.noise(0.08, (4, 4), 382)
    for k in range(4):
        c.rect_m(k * 2 - 0.04, 0, k * 2 + 0.04, 8, (0.76, 0.77, 0.76))
    A.add("roof_membrane", c.clamp(), kind="tile", tile_m=(8, 8), pad=8)
    for name, col, seed in (("roof_tiles_terracotta", (0.66, 0.33, 0.2), 383), ("roof_tiles_slate", (0.33, 0.35, 0.38), 384)):
        c = Canvas(256, 256, col)
        rows = 6
        rh = 256 // rows + (1 if 256 % rows else 0)
        for rI in range(rows):
            ys = int(rI * 256 / rows)
            ye = int((rI + 1) * 256 / rows)
            t = np.linspace(0, 1, ye - ys)[:, None, None]
            c.a[ys:ye, :, :3] *= (1.05 - 0.3 * t)
            off = 16 if rI % 2 else 0
            for x in range(0, 256, 32):
                c.rect(x + off - 1, ys, x + off + 1, ye, mul=0.7)
        c.noise(0.12, (8, 8), seed)
        A.add(name, c.clamp(), kind="tile", tile_m=(2, 2), pad=8)
    c = Canvas(256, 256, (0.88, 0.86, 0.82))
    c.noise(0.07, (6, 6), 385)
    A.add("plaster", c.clamp(), kind="tile", tile_m=(4, 4), pad=8)
    c = Canvas(128, 128, (0.55, 0.27, 0.2))
    for j in range(8):
        y0 = j * 16
        c.rect(0, y0, 128, y0 + 2, (0.78, 0.75, 0.7))
        off = 16 if j % 2 else 0
        for x in range(0, 128, 32):
            c.rect(x + off, y0, x + off + 2, y0 + 16, (0.78, 0.75, 0.7))
    c.noise(0.15, (8, 8), 386)
    A.add("brick", c.clamp(), kind="tile", tile_m=(1, 1), pad=8)
    c = Canvas(128, 128, (0.62, 0.64, 0.66))
    Y, X = np.mgrid[0:128, 0:128]
    r = np.hypot(X - 64, Y - 64)
    c.a[r < 50, :3] = (0.22, 0.23, 0.24)
    c.a[(r < 50) & ((np.arctan2(Y - 64, X - 64) * 6 / np.pi) % 2 < 0.5), :3] = (0.5, 0.52, 0.54)
    c.a[r < 10, :3] = (0.4, 0.4, 0.42)
    A.add("ac_fan", c.clamp(), kind="fit", pad=4, pad_mode="edge")
    c = Canvas(128, 128, (0.66, 0.68, 0.7))
    ribs(c, 8, 0.2, vertical=False)
    A.add("louvre", c.clamp(), kind="fit", pad=4, pad_mode="edge")
    c = Canvas(128, 256, (0.5, 0.53, 0.56))
    c.rect(0, 0, 128, 8, (0.3, 0.3, 0.3))
    c.rect(0, 0, 8, 256, (0.3, 0.3, 0.3))
    c.rect(120, 0, 128, 256, (0.3, 0.3, 0.3))
    c.rect(96, 130, 110, 140, (0.8, 0.8, 0.8))
    A.add("door_service", c.clamp(), kind="fit", pad=4, pad_mode="edge")
    A.swatches({"coping": (0.72, 0.72, 0.7), "soffit": (0.86, 0.85, 0.82), "dark_metal": (0.24, 0.25, 0.27),
                "white": (0.9, 0.9, 0.88), "black": (0.06, 0.06, 0.06), "ridge_terracotta": (0.55, 0.27, 0.17),
                "ridge_slate": (0.26, 0.28, 0.3), "glass_dark": (0.12, 0.17, 0.2), "steel": (0.6, 0.62, 0.64)})
    return A


# ---------------------------------------------------------------- nature

IMPOSTORS = ("palm", "broadleaf", "conifer", "shrub")


def nature():
    A = Atlas("nature")
    c = Canvas(128, 128, (0.5, 0.44, 0.36))
    n = pnoise(128, 128, (2, 32), 401, 3)
    c.a[..., :3] *= (0.85 + 0.25 * n)[..., None]
    for k in range(4):
        y0 = k * 32
        t = np.linspace(0, 1, 32)[:, None, None]
        c.a[y0:y0 + 32, :, :3] *= 0.7 + 0.35 * np.sin(np.pi * t) ** 0.5
    A.add("bark_palm", c.clamp(), kind="tile", tile_m=(1, 1), pad=8)
    c = Canvas(128, 128, (0.38, 0.29, 0.21))
    n = pnoise(128, 128, (3, 16), 402, 3)
    c.a[..., :3] *= np.where(n < 0.42, 0.55, 1.0)[..., None] * (0.85 + 0.3 * pnoise(128, 128, (16, 16), 403, 2))[..., None]
    A.add("bark_brown", c.clamp(), kind="tile", tile_m=(1, 1), pad=8)

    def foliage(name, dark, light, cells, seed, gamma=1.4):
        n = pnoise(256, 256, cells, seed, 4)
        m = pnoise(256, 256, (cells[0] * 4, cells[1] * 4), seed + 1, 2)
        t = np.clip(n ** gamma * 0.8 + m * 0.4, 0, 1)[..., None]
        a = np.zeros((256, 256, 4), np.float32)
        a[..., :3] = np.asarray(dark) * (1 - t) + np.asarray(light) * t
        a[..., 3] = 1
        A.add(name, a, kind="tile", tile_m=(2, 2), pad=8)
    foliage("leaves_broadleaf", (0.06, 0.16, 0.05), (0.36, 0.53, 0.18), (12, 12), 411)
    foliage("leaves_conifer", (0.04, 0.12, 0.07), (0.2, 0.34, 0.2), (20, 6), 421)
    foliage("leaves_shrub", (0.08, 0.2, 0.06), (0.4, 0.52, 0.2), (16, 16), 431)

    # palm frond, cutout: rachis along v (t=0 base at the bottom row, tip at the top)
    W, H = 128, 512
    a = np.zeros((H, W, 4), np.float32)
    Y, X = np.mgrid[0:H, 0:W]
    s = 1 - Y / (H - 1)  # 0 at base, 1 at tip
    rach = np.abs(X - W / 2) < (3.5 - 2 * s)
    a[rach, :3] = (0.42, 0.45, 0.22)
    a[rach, 3] = 1
    rng = np.random.default_rng(441)
    for k in range(46):
        sk = 0.04 + 0.94 * k / 45
        yb = (1 - sk) * (H - 1)
        L = (W / 2 - 4) * (1 - 0.65 * sk) * (0.9 + 0.2 * rng.random())
        for side in (-1, 1):
            x1 = W / 2 + side * L * 0.95
            y1 = yb - L * 0.55
            dx, dy = x1 - W / 2, y1 - yb
            ll = dx * dx + dy * dy
            ys0, ys1 = int(max(0, min(yb, y1) - 4)), int(min(H, max(yb, y1) + 4))
            xs0, xs1 = int(max(0, min(W / 2, x1) - 4)), int(min(W, max(W / 2, x1) + 4))
            yy, xx = Y[ys0:ys1, xs0:xs1], X[ys0:ys1, xs0:xs1]
            t = np.clip(((xx - W / 2) * dx + (yy - yb) * dy) / ll, 0, 1)
            d = np.hypot(xx - (W / 2 + t * dx), yy - (yb + t * dy))
            width = 2.6 * (1 - 0.7 * t) + 0.4
            m = d < width
            col = np.asarray((0.16, 0.36, 0.1)) * (1 - t[..., None]) + np.asarray((0.42, 0.56, 0.18)) * t[..., None]
            sub = a[ys0:ys1, xs0:xs1]
            sub[m, :3] = col[m]
            sub[m, 3] = 1
    A.add("palm_frond", a, kind="fit", pad=4, pad_mode="transparent", alpha=True)
    for name in IMPOSTORS:
        A.add("impostor_" + name, np.zeros((512, 512, 4), np.float32), kind="impostor", pad=8, pad_mode="transparent", alpha=True)
    A.swatches({"palm_trunk": (0.5, 0.44, 0.36), "trunk_brown": (0.36, 0.28, 0.2), "coconut": (0.36, 0.32, 0.12),
                "dark_green": (0.1, 0.22, 0.08), "frond_base": (0.4, 0.42, 0.2)})
    return A


BUILDERS = {"airport": airport, "airside": airside, "city": city, "nature": nature}


def build_atlas(cat):
    NIGHT["lit"] = cat in ("airport", "city")
    A = BUILDERS[cat]()
    A.save()
    return A
