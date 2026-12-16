#!/usr/bin/env python3
"""Section 3 (landmark kit) atlases: assets/kit/atlas/landmark.png (day), landmark_night.png (night) and
landmark.json ({name: {x, y, w, h}} in pixels, 2048 x 2048, 4 px edge-replicated padding around every rect).

All textures are procedural and original (numpy noise, stripes, simple shapes). No photographs, brands, logos or
copies of real buildings. Regions marked periodic tile seamlessly along the axis the geometry repeats them on
(facades around a ring, bridge decks and girders along the span, the dam face along the crest), because the
periodic noise used here is generated in the Fourier domain.

  python3 tools/assets2/atlas_landmark.py

CC0 1.0 - original work for Virtual Cockpit.
"""
import json
import os
import sys

import numpy as np
from PIL import Image, ImageDraw

sys.path.insert(0, os.path.dirname(__file__))
from atlas_airport2 import pack, blit, SIZE, PAD  # noqa: E402  (shelf packer + edge-padded blit)

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ATLAS_DIR = os.path.join(ROOT, "assets", "kit", "atlas")
RNG = np.random.default_rng(30303)


# ------------------------------------------------------------------ helpers
def pn(w, h, sx, sy=None):
    """Periodic (both axes) smooth noise, about -0.5..0.5. sx, sy: feature size in px."""
    sy = sx if sy is None else sy
    F = np.fft.fft2(RNG.standard_normal((h, w)))
    fy = np.fft.fftfreq(h)[:, None]
    fx = np.fft.fftfreq(w)[None, :]
    k = np.exp(-2 * np.pi ** 2 * ((sx * fx) ** 2 + (sy * fy) ** 2))
    a = np.real(np.fft.ifft2(F * k))
    return a / (a.std() * 4 + 1e-9)


def base(w, h, rgb, amp=10.0, s=18, fine=4.0):
    a = np.empty((h, w, 3), np.float32)
    a[:] = rgb
    a += (pn(w, h, s) * amp * 2 + pn(w, h, 1.5) * fine * 2)[..., None]
    return a


def black(w, h):
    return np.zeros((h, w, 3), np.float32)


def hlines(a, period, rgb_mul, width=1, offset=0):
    for y in range(offset % period, a.shape[0], period):
        a[y:y + width] *= rgb_mul
    return a


def vlines(a, period, rgb_mul, width=1, offset=0):
    for x in range(offset % period, a.shape[1], period):
        a[:, x:x + width] *= rgb_mul
    return a


def frame(a, px, mul):
    a[:px] *= mul; a[-px:] *= mul; a[:, :px] *= mul; a[:, -px:] *= mul
    return a


def mask_draw(w, h, fn):
    im = Image.new("L", (w, h), 0)
    fn(ImageDraw.Draw(im))
    return np.asarray(im, np.float32) / 255.0


def paint(a, mask, rgb):
    m = mask[..., None]
    return a * (1 - m) + np.asarray(rgb, np.float32) * m


# ------------------------------------------------------------------ painters (day / night)
def p_concrete(w, h):
    a = base(w, h, (176, 174, 168), 9, 20)
    return a * (1 + 0.06 * pn(w, h, 2, 40))[..., None]


def p_concrete_dark(w, h):
    return base(w, h, (112, 110, 106), 8, 16)


def p_stadium_facade(w, h):
    # periodic along s (wraps around the bowl): cladding with fins every 32 px, a glazed concourse band
    a = base(w, h, (198, 199, 203), 6, 24)
    g0, g1 = int(h * 0.50), int(h * 0.72)
    a[g0:g1] = base(w, g1 - g0, (58, 68, 80), 5, 10)
    vlines(a, 32, 0.80, 2)
    a[g0 - 3:g0] *= 0.7
    a[int(h * 0.16):int(h * 0.20)] *= 0.86
    return a


def n_stadium_facade(w, h):
    a = black(w, h)
    g0, g1 = int(h * 0.50), int(h * 0.72)
    a[g0:g1] = (255, 214, 150)
    a[g0:g1] *= (0.75 + 0.25 * pn(w, g1 - g0, 30))[..., None] + 0.0
    vlines(a, 32, 0.15, 2)
    return a


SEAT_PAL = [(70, 92, 132), (84, 98, 112), (62, 112, 122), (96, 104, 120)]


def p_stadium_seats(w, h):
    a = np.zeros((h, w, 3), np.float32)
    for i, x in enumerate(range(0, w, 64)):
        a[:, x:x + 64] = SEAT_PAL[i % len(SEAT_PAL)]
    a += pn(w, h, 1.2)[..., None] * 18
    for y in range(0, h, 8):
        a[y:y + 2] *= 0.45            # risers between seat rows
    vlines(a, 64, 0.55, 3)            # aisles (stairs)
    return a


def n_stadium_seats(w, h):
    return p_stadium_seats(w, h) * 0.22


def p_pitch(w, h):
    a = np.zeros((h, w, 3), np.float32)
    for i, x in enumerate(range(0, w, 32)):
        a[:, x:x + 32] = (62, 122, 52) if i % 2 == 0 else (72, 136, 60)
    a += pn(w, h, 6)[..., None] * 16
    m = mask_draw(w, h, lambda d: (
        d.rectangle((int(w * .05), int(h * .07), int(w * .95), int(h * .93)), outline=255, width=3),
        d.line((w // 2, int(h * .07), w // 2, int(h * .93)), fill=255, width=3),
        d.ellipse((w // 2 - h * .17, h / 2 - h * .17, w // 2 + h * .17, h / 2 + h * .17), outline=255, width=3),
        d.rectangle((int(w * .05), int(h * .3), int(w * .19), int(h * .7)), outline=255, width=3),
        d.rectangle((int(w * .81), int(h * .3), int(w * .95), int(h * .7)), outline=255, width=3)))
    return paint(a, m, (236, 238, 232))


def n_pitch(w, h):
    return p_pitch(w, h) * 0.5


def p_surround(w, h):
    return base(w, h, (78, 110, 64), 10, 10)


def n_surround(w, h):
    return p_surround(w, h) * 0.3


def p_roof_membrane(w, h):
    a = base(w, h, (230, 232, 234), 4, 30)
    vlines(a, 32, 0.9, 2)
    return a


def p_roof_under(w, h):
    a = base(w, h, (132, 134, 140), 6, 20)
    vlines(a, 32, 0.7, 3)
    hlines(a, 32, 0.8, 2)
    return a


def p_floodlight(w, h):
    a = base(w, h, (90, 92, 96), 4, 8)
    for y in range(6, h - 6, 14):
        for x in range(6, w - 6, 14):
            a[y:y + 10, x:x + 10] = (238, 238, 228)
    return a


def n_floodlight(w, h):
    a = black(w, h)
    for y in range(6, h - 6, 14):
        for x in range(6, w - 6, 14):
            a[y:y + 10, x:x + 10] = (255, 252, 238)
    return a


def p_steel_white(w, h):
    return base(w, h, (224, 225, 228), 5, 12)


def p_steel_grey(w, h):
    return base(w, h, (126, 130, 134), 6, 12)


def p_steel_truss(w, h):
    return base(w, h, (98, 112, 106), 8, 10)


def p_asphalt_deck(w, h):
    # periodic along t (the span): edge lines solid, two lane dividers dashed with a 256 px period
    a = base(w, h, (64, 64, 66), 7, 6, 6)
    a = paint(a, np.pad(np.ones((h, 4)), ((0, 0), (int(w * .06), w - int(w * .06) - 4)))[:, :w], (220, 220, 214))
    a = paint(a, np.pad(np.ones((h, 4)), ((0, 0), (int(w * .94) - 4, w - int(w * .94))))[:, :w], (220, 220, 214))
    for fx in (1 / 3, 2 / 3):
        x = int(w * fx) - 2
        m = np.zeros((h, w), np.float32)
        for y0 in range(0, h, 256):
            m[y0:y0 + 64, x:x + 4] = 1
        a = paint(a, m, (226, 226, 220))
    a[:, :int(w * .03)] = base(int(w * .03), h, (150, 148, 142), 6, 6)
    a[:, w - int(w * .03):] = base(int(w * .03), h, (150, 148, 142), 6, 6)
    return a


def p_girder_side(w, h):
    # periodic along s: concrete girder face, barrier strip on top with a lamp every 128 px, drip shadow below
    a = base(w, h, (166, 164, 158), 7, 16)
    a[:int(h * .22)] = base(w, int(h * .22), (196, 196, 192), 4, 10)
    a[int(h * .22):int(h * .26)] *= 0.72
    a[int(h * .86):] *= 0.70
    vlines(a, 128, 0.85, 2, 64)
    for x in range(64, w, 128):
        a[2:10, x - 3:x + 3] = (240, 236, 214)
    return a


def n_girder_side(w, h):
    a = black(w, h)
    for x in range(64, w, 128):
        a[2:10, x - 3:x + 3] = (255, 214, 150)
        a[10:int(h * .5), x - 10:x + 10] = (70, 52, 30)
    return a


def p_cable(w, h):
    return base(w, h, (214, 216, 218), 3, 8)


def p_pylon(w, h):
    a = base(w, h, (184, 182, 176), 8, 22)
    hlines(a, 32, 0.9, 1)
    return a * (1 + 0.05 * pn(w, h, 2, 60))[..., None]


def p_aviation_red(w, h):
    a = base(w, h, (90, 20, 20), 3, 4)
    a[w // 4:-w // 4, w // 4:-w // 4] = (210, 40, 34)
    return a


def n_aviation_red(w, h):
    a = black(w, h)
    a[:] = (255, 40, 28)
    return a


def p_lamp_warm(w, h):
    a = base(w, h, (90, 90, 92), 3, 4)
    a[3:-3, 3:-3] = (236, 230, 206)
    return a


def n_lamp_warm(w, h):
    a = black(w, h)
    a[:] = (255, 212, 146)
    return a


def p_dam_face(w, h):
    # periodic along s: contraction joints every 128 px, lift lines every 32 px, vertical staining
    a = base(w, h, (170, 168, 160), 7, 26)
    a *= (1 - 0.10 * (pn(w, h, 3, 90) + 0.5))[..., None]
    hlines(a, 32, 0.93, 1)
    vlines(a, 128, 0.62, 3, 60)
    a[int(h * .9):] *= np.linspace(1.0, 0.82, h - int(h * .9))[:, None, None]
    return a


def p_dam_crest(w, h):
    a = base(w, h, (86, 86, 88), 6, 8)
    a[:, :int(w * .08)] = base(int(w * .08), h, (172, 170, 164), 5, 8)
    a[:, w - int(w * .08):] = base(int(w * .08), h, (172, 170, 164), 5, 8)
    return a


def p_parapet(w, h):
    a = base(w, h, (188, 186, 180), 5, 10)
    a[:int(h * .2)] *= 1.06
    vlines(a, 64, 0.8, 2)
    return a


def _arch_windows(w, h, period, top, bot):
    def fn(d):
        for x0 in range(0, w, period):
            cx = x0 + period / 2
            hw = period * 0.18
            d.rectangle((cx - hw, h * top + hw, cx + hw, h * bot), fill=255)
            d.ellipse((cx - hw, h * top, cx + hw, h * top + 2 * hw), fill=255)
    return mask_draw(w, h, fn)


def p_worship_wall(w, h):
    a = base(w, h, (222, 210, 186), 7, 22)
    a[int(h * .9):] *= 0.86
    a[:int(h * .06)] *= 0.9
    return paint(a, _arch_windows(w, h, 128, 0.22, 0.78), (58, 68, 84))


def n_worship_wall(w, h):
    return paint(black(w, h), _arch_windows(w, h, 128, 0.22, 0.78), (250, 196, 120))


def p_stone_plain(w, h):
    a = base(w, h, (222, 210, 186), 7, 22)
    hlines(a, 32, 0.94, 1)
    return a


def p_dome_metal(w, h):
    a = base(w, h, (96, 148, 128), 10, 14)
    vlines(a, 32, 0.78, 2)
    return a


def p_roof_slate(w, h):
    a = base(w, h, (72, 76, 84), 6, 8)
    hlines(a, 12, 0.72, 2)
    return a


def p_roof_tile_dark(w, h):
    a = base(w, h, (62, 68, 64), 6, 8)
    vlines(a, 16, 0.7, 3)
    hlines(a, 64, 0.8, 2)
    return a


def _lattice(w, h):
    def fn(d):
        for x0 in range(0, w, 64):
            d.rectangle((x0 + 14, h * .25, x0 + 50, h * .75), fill=255)
    return mask_draw(w, h, fn)


def p_temple_wall(w, h):
    a = base(w, h, (148, 56, 42), 8, 12)
    m = _lattice(w, h)
    lat = base(w, h, (70, 40, 30), 4, 4)
    for y in range(0, h, 8):
        lat[y:y + 2] *= 1.6
    for x in range(0, w, 8):
        lat[:, x:x + 2] *= 1.6
    a = a * (1 - m[..., None]) + lat * m[..., None]
    a[int(h * .88):] = base(w, h - int(h * .88), (196, 190, 178), 5, 8)
    return a


def n_temple_wall(w, h):
    m = _lattice(w, h)
    a = black(w, h)
    a[:] = (240, 180, 100)
    grid = np.ones((h, w), np.float32)
    for y in range(0, h, 8):
        grid[y:y + 2] = 0.2
    for x in range(0, w, 8):
        grid[:, x:x + 2] = 0.2
    return a * (m * grid)[..., None]


def p_tower_shaft(w, h):
    a = base(w, h, (190, 188, 182), 7, 24)
    hlines(a, 48, 0.92, 2)
    return a * (1 + 0.05 * pn(w, h, 2, 80))[..., None]


def p_pod_glass(w, h):
    a = base(w, h, (186, 186, 182), 5, 10)
    g0, g1 = int(h * .25), int(h * .80)
    a[g0:g1] = base(w, g1 - g0, (44, 62, 82), 5, 12)
    vlines(a[g0:g1], 16, 0.55, 2)
    return a


def n_pod_glass(w, h):
    a = black(w, h)
    g0, g1 = int(h * .25), int(h * .80)
    a[g0:g1] = (248, 236, 210)
    vlines(a[g0:g1], 16, 0.1, 2)
    return a


def p_antenna_bands(w, h):
    a = np.zeros((h, w, 3), np.float32)
    n = 8
    for i in range(n):
        a[i * h // n:(i + 1) * h // n] = (204, 44, 36) if i % 2 == 0 else (236, 236, 232)
    return a + pn(w, h, 4)[..., None] * 10


def p_crane_paint(w, h):
    a = base(w, h, (54, 92, 138), 8, 14)
    hlines(a, 64, 0.8, 2)
    vlines(a, 64, 0.8, 2)
    return a


def p_machinery_house(w, h):
    a = base(w, h, (226, 228, 230), 4, 10)
    vlines(a, 16, 0.9, 1)
    for x in range(24, w - 16, 48):
        a[int(h * .3):int(h * .55), x:x + 20] = (60, 72, 86)
    return a


def n_machinery_house(w, h):
    a = black(w, h)
    for x in range(24, w - 16, 48):
        a[int(h * .3):int(h * .55), x:x + 20] = (236, 236, 214)
    return a


def p_hazard(w, h):
    yy, xx = np.mgrid[0:h, 0:w]
    m = (((xx + yy) // 16) % 2 == 0).astype(np.float32)
    a = base(w, h, (28, 28, 28), 3, 6)
    return paint(a, m, (226, 182, 30))


CONT_PAL = [(150, 44, 36), (40, 88, 140), (32, 108, 80), (196, 156, 44), (118, 118, 116), (166, 82, 34),
            (72, 62, 110), (206, 206, 200), (58, 120, 150), (128, 40, 52)]


def p_containers_side(w, h):
    # 4 columns x 8 rows of container side panels (one 40 ft box each), corrugated, varied plain colours
    a = np.zeros((h, w, 3), np.float32)
    cw, ch = w // 4, h // 8
    for r in range(8):
        for c in range(4):
            a[r * ch:(r + 1) * ch, c * cw:(c + 1) * cw] = CONT_PAL[int(RNG.integers(len(CONT_PAL)))]
    a += pn(w, h, 8)[..., None] * 14
    vlines(a, 6, 0.82, 2)
    hlines(a, ch, 0.45, 3)
    vlines(a, cw, 0.5, 3)
    return a


def p_containers_end(w, h):
    a = np.zeros((h, w, 3), np.float32)
    ch = h // 8
    for r in range(8):
        a[r * ch:(r + 1) * ch] = CONT_PAL[int(RNG.integers(len(CONT_PAL)))]
    a += pn(w, h, 6)[..., None] * 12
    vlines(a, w // 2, 0.55, 2, w // 2 - 1)   # door split
    for x in (int(w * .2), int(w * .38), int(w * .62), int(w * .8)):
        a[:, x:x + 2] *= 0.6                # locking bars
    hlines(a, ch, 0.45, 3)
    return a


def p_containers_top(w, h):
    return base(w, h, (112, 104, 98), 10, 6)


def p_cladding(w, h):
    a = base(w, h, (178, 186, 192), 5, 24)
    vlines(a, 8, 0.88, 2)
    g0, g1 = int(h * .14), int(h * .26)
    a[g0:g1] = base(w, g1 - g0, (56, 66, 78), 4, 8)
    vlines(a[g0:g1], 32, 0.6, 2)
    a[int(h * .93):] *= 0.75
    return a


def n_cladding(w, h):
    a = black(w, h)
    g0, g1 = int(h * .14), int(h * .26)
    a[g0:g1] = (150, 138, 104)
    vlines(a[g0:g1], 32, 0.1, 2)
    return a


def p_roof_metal(w, h):
    a = base(w, h, (140, 144, 148), 6, 16)
    vlines(a, 12, 0.85, 2)
    return a


def p_cooling_concrete(w, h):
    # periodic along s (around the shell); the bottom band shows the open column ring (dark gaps)
    a = base(w, h, (178, 174, 166), 7, 30)
    a *= (1 - 0.12 * (pn(w, h, 3, 70) + 0.5))[..., None]
    a[:int(h * .06)] *= 0.8
    b0 = int(h * .90)
    band = base(w, h - b0, (40, 40, 42), 3, 6)
    yy, xx = np.mgrid[0:h - b0, 0:w]
    leg = (np.abs(((xx + yy * 0.6) % 32) - 16) < 4) | (np.abs(((xx - yy * 0.6) % 32) - 16) < 4)
    band[leg] = (150, 148, 142)
    a[b0:] = band
    return a


def p_cooling_inner(w, h):
    return base(w, h, (92, 90, 86), 8, 20)


def p_water_dark(w, h):
    return base(w, h, (36, 44, 48), 6, 20)


def p_chimney(w, h):
    a = base(w, h, (170, 166, 158), 7, 20)
    a *= (1 - 0.10 * (pn(w, h, 3, 60) + 0.5))[..., None]
    top = int(h * 0.22)
    nb = 5
    for i in range(nb):
        a[i * top // nb:(i + 1) * top // nb] = base(w, (i + 1) * top // nb - i * top // nb,
                                                    (196, 48, 38) if i % 2 == 0 else (232, 230, 226), 5, 8)
    a[:4] *= 0.4
    return a


def p_turbine_white(w, h):
    return base(w, h, (232, 234, 236), 3, 16)


def p_blade(w, h):
    a = base(w, h, (236, 238, 240), 3, 10)
    a[:, :4] *= 0.86
    a[:int(h * .06)] = (200, 52, 44)      # tip marking band (common obstruction marking, generic)
    return a


def p_tank_metal(w, h):
    a = base(w, h, (194, 202, 208), 5, 14)
    vlines(a, 32, 0.9, 1)
    hlines(a, 32, 0.92, 1)
    return a


def p_oil_tank(w, h):
    a = base(w, h, (234, 234, 230), 4, 18)
    hlines(a, 21, 0.92, 1)
    vlines(a, 64, 0.95, 1)
    return a


def p_lighthouse_bands(w, h):
    a = np.zeros((h, w, 3), np.float32)
    n = 4
    for i in range(n):
        a[i * h // n:(i + 1) * h // n] = (196, 46, 40) if i % 2 == 0 else (236, 234, 228)
    return a + pn(w, h, 5)[..., None] * 10


def p_lantern_glass(w, h):
    a = base(w, h, (180, 196, 200), 4, 6)
    vlines(a, 16, 0.4, 2)
    hlines(a, h // 2, 0.4, 2)
    a[:4] *= 0.4; a[-4:] *= 0.4
    return a


def n_lantern_glass(w, h):
    a = black(w, h)
    a[:] = (255, 248, 220)
    vlines(a, 16, 0.5, 2)
    return a


def p_lantern_roof(w, h):
    return base(w, h, (120, 34, 30), 6, 8)


def p_window_wall(w, h):
    a = base(w, h, (214, 208, 196), 6, 16)
    for x in range(16, w - 16, 48):
        a[int(h * .3):int(h * .7), x:x + 20] = (60, 70, 84)
    return a


def n_window_wall(w, h):
    a = black(w, h)
    for x in range(16, w - 16, 48):
        a[int(h * .3):int(h * .7), x:x + 20] = (246, 206, 140)
    return a


def p_opening_dark(w, h):
    return base(w, h, (26, 26, 28), 3, 6)


def p_door_dark(w, h):
    a = base(w, h, (150, 152, 150), 4, 8)
    a[int(h * .15):, int(w * .25):int(w * .75)] = (48, 52, 56)
    return a


# name: (w, h, day painter, night painter or None)
REGIONS = {
    "concrete": (256, 256, p_concrete, None),
    "concrete_dark": (256, 256, p_concrete_dark, None),
    "stadium_facade": (512, 256, p_stadium_facade, n_stadium_facade),
    "stadium_seats": (512, 256, p_stadium_seats, n_stadium_seats),
    "pitch": (512, 256, p_pitch, n_pitch),
    "surround": (128, 128, p_surround, n_surround),
    "roof_membrane": (256, 128, p_roof_membrane, None),
    "roof_under": (256, 128, p_roof_under, None),
    "floodlight": (64, 64, p_floodlight, n_floodlight),
    "steel_white": (128, 128, p_steel_white, None),
    "steel_grey": (128, 128, p_steel_grey, None),
    "steel_truss": (128, 128, p_steel_truss, None),
    "asphalt_deck": (256, 512, p_asphalt_deck, None),
    "girder_side": (512, 128, p_girder_side, n_girder_side),
    "cable": (32, 32, p_cable, None),
    "pylon": (256, 512, p_pylon, None),
    "aviation_red": (32, 32, p_aviation_red, n_aviation_red),
    "lamp_warm": (32, 32, p_lamp_warm, n_lamp_warm),
    "dam_face": (512, 256, p_dam_face, None),
    "dam_crest": (256, 256, p_dam_crest, None),
    "parapet": (256, 64, p_parapet, None),
    "worship_wall": (512, 256, p_worship_wall, n_worship_wall),
    "dome_metal": (256, 256, p_dome_metal, None),
    "stone_plain": (128, 128, p_stone_plain, None),
    "roof_slate": (256, 256, p_roof_slate, None),
    "roof_tile_dark": (256, 256, p_roof_tile_dark, None),
    "temple_wall": (256, 256, p_temple_wall, n_temple_wall),
    "tower_shaft": (256, 512, p_tower_shaft, None),
    "pod_glass": (512, 128, p_pod_glass, n_pod_glass),
    "antenna_bands": (64, 256, p_antenna_bands, None),
    "crane_paint": (256, 256, p_crane_paint, None),
    "machinery_house": (256, 128, p_machinery_house, n_machinery_house),
    "hazard": (128, 64, p_hazard, None),
    "containers_side": (512, 256, p_containers_side, None),
    "containers_end": (64, 256, p_containers_end, None),
    "containers_top": (128, 128, p_containers_top, None),
    "cladding": (512, 256, p_cladding, n_cladding),
    "roof_metal": (256, 256, p_roof_metal, None),
    "cooling_concrete": (512, 256, p_cooling_concrete, None),
    "cooling_inner": (256, 128, p_cooling_inner, None),
    "water_dark": (128, 128, p_water_dark, None),
    "chimney": (128, 512, p_chimney, None),
    "turbine_white": (128, 128, p_turbine_white, None),
    "blade": (64, 256, p_blade, None),
    "tank_metal": (256, 128, p_tank_metal, None),
    "oil_tank": (256, 128, p_oil_tank, None),
    "lighthouse_bands": (128, 512, p_lighthouse_bands, None),
    "lantern_glass": (128, 64, p_lantern_glass, n_lantern_glass),
    "lantern_roof": (64, 64, p_lantern_roof, None),
    "window_wall": (256, 128, p_window_wall, n_window_wall),
    "opening_dark": (64, 64, p_opening_dark, None),
    "door_dark": (64, 64, p_door_dark, None),
}
EMISSIVE = sorted(k for k, v in REGIONS.items() if v[3] is not None)
PERIODIC = {  # region -> axis along which it tiles seamlessly ('s' = u / horizontal, 't' = v / vertical)
    "stadium_facade": "s", "stadium_seats": "s", "roof_membrane": "s", "roof_under": "s", "asphalt_deck": "t",
    "girder_side": "s", "dam_face": "s", "dam_crest": "t", "parapet": "s", "worship_wall": "s", "dome_metal": "s",
    "pod_glass": "s", "cladding": "s", "cooling_concrete": "s", "chimney": "s", "tank_metal": "s", "oil_tank": "s",
    "lighthouse_bands": "s", "lantern_glass": "s", "steel_truss": "s", "concrete_dark": "s", "concrete": "s",
    "stone_plain": "s",
}


def build():
    rects = pack({k: (v[0], v[1]) for k, v in REGIONS.items()})
    day = np.zeros((SIZE, SIZE, 3), np.uint8)
    day[:] = (128, 128, 128)
    night = np.zeros((SIZE, SIZE, 3), np.uint8)
    for k, (w, h, pd, pn_) in REGIONS.items():
        blit(day, rects[k], pd(w, h))
        if pn_ is not None:
            blit(night, rects[k], pn_(w, h))
    Image.fromarray(day, "RGB").save(os.path.join(ATLAS_DIR, "landmark.png"), optimize=True)
    Image.fromarray(night, "RGB").save(os.path.join(ATLAS_DIR, "landmark_night.png"), optimize=True)
    with open(os.path.join(ATLAS_DIR, "landmark.json"), "w") as f:
        json.dump({k: {"x": r[0], "y": r[1], "w": r[2], "h": r[3]} for k, r in sorted(rects.items())}, f, indent=1)
        f.write("\n")
    return rects


if __name__ == "__main__":
    r = build()
    print("landmark atlas: %d regions" % len(r))
