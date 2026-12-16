"""Procedural texture atlases for section 6 (airport extras).

Writes (all 2048x2048, RGB, sRGB, 4 px edge-replicated padding around every rect):
  assets/kit/atlas/airport2.png         day atlas
  assets/kit/atlas/airport2_night.png   same layout, black except lit areas (lamp lenses, sign faces, windows, beacons)
  assets/kit/atlas/airport2.json        {name: {x, y, w, h}} in pixels (top-left origin)
  assets/kit/atlas/sign_font.png        taxiway-sign glyph atlas in the three ICAO sign colour schemes
  assets/kit/atlas/sign_font_night.png  internally lit version (same layout)
  assets/kit/atlas/sign_font.json       glyph metrics {scheme: {glyphs: {char: {x, y, w, h, advance}}}}

Everything is drawn from code (numpy noise + Pillow shapes); no photos or third-party textures.
Glyph outlines come from the Barlow typeface (SIL Open Font License 1.1, see docs/licences/ASSETS2.md);
arrows are drawn as original polygons. No normal maps are produced for this section.

CC0 1.0 (the generated images) - original work for Virtual Cockpit.
"""
import json
import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
ATLAS_DIR = os.path.join(ROOT, "assets", "kit", "atlas")
SIZE = 2048
PAD = 4
FONT_PATH = "/usr/share/fonts/truetype/sand-box/google/Barlow/Barlow-SemiBold.ttf"
RNG = np.random.default_rng(20261216)


# ------------------------------------------------------------------ helpers
def noise(w, h, scale, octaves=3):
    out = np.zeros((h, w), np.float32)
    amp, tot = 1.0, 0.0
    for o in range(octaves):
        sw, sh = max(2, int(w / scale) + 2), max(2, int(h / scale) + 2)
        g = (RNG.random((sh, sw)) * 255).astype(np.uint8)
        im = Image.fromarray(g).resize((w, h), Image.BICUBIC)
        out += amp * (np.asarray(im, np.float32) / 255.0 - 0.5)
        tot += amp
        amp *= 0.5
        scale = max(1.0, scale / 2.0)
    return out / tot


def solid(w, h, rgb, amp=10, scale=24, grime=0.0):
    a = np.empty((h, w, 3), np.float32)
    a[:] = rgb
    a += noise(w, h, scale)[..., None] * amp * 2
    if grime:
        g = np.clip(noise(w, h, max(w, h) / 3.0, 2) + 0.15, 0, 1)
        a *= (1.0 - grime * g)[..., None]
    return a


def vgrad(a, top=1.0, bottom=1.0):
    f = np.linspace(top, bottom, a.shape[0], dtype=np.float32)[:, None, None]
    return a * f


def to8(a):
    return np.clip(a, 0, 255).astype(np.uint8)


# ------------------------------------------------------------------ painters (day, night)
def p_tunnel_side(w, h):
    a = solid(w, h, (196, 200, 204), 6, 30, 0.10)
    x = np.arange(w)
    rib = (np.sin(x / w * 2 * np.pi * 48) > 0.6).astype(np.float32)   # 48 ribs, seamless
    a -= rib[None, :, None] * 18
    y0, y1 = int(h * 0.30), int(h * 0.58)
    a[y0:y1] = vgrad(solid(w, y1 - y0, (54, 70, 84), 6, 12), 1.15, 0.8)
    for k in range(12):      # mullions, seamless (w/12 spacing)
        xx = int(k * w / 12)
        a[y0:y1, xx:xx + 4] = (150, 154, 158)
    a[y0 - 4:y0] = (120, 124, 128)
    a[y1:y1 + 4] = (120, 124, 128)
    a[h - 10:] *= 0.7
    return a


def n_tunnel_side(w, h):
    a = np.zeros((h, w, 3), np.float32)
    y0, y1 = int(h * 0.30), int(h * 0.58)
    a[y0:y1] = solid(w, y1 - y0, (255, 214, 150), 20, 10) * 0.85
    for k in range(12):
        xx = int(k * w / 12)
        a[y0:y1, xx:xx + 4] = 0
    return a


def p_rotunda_side(w, h):
    a = solid(w, h, (206, 208, 210), 6, 30, 0.12)
    y0, y1 = int(h * 0.28), int(h * 0.62)
    a[y0:y1] = vgrad(solid(w, y1 - y0, (60, 76, 90), 6, 12), 1.1, 0.8)
    for k in range(16):
        xx = int(k * w / 16)
        a[y0:y1, xx:xx + 5] = (140, 144, 148)
    a[:12] = (150, 152, 154)
    return a


def n_rotunda_side(w, h):
    a = np.zeros((h, w, 3), np.float32)
    y0, y1 = int(h * 0.28), int(h * 0.62)
    a[y0:y1] = solid(w, y1 - y0, (255, 210, 150), 18, 10) * 0.8
    for k in range(16):
        xx = int(k * w / 16)
        a[y0:y1, xx:xx + 5] = 0
    return a


def p_cab_side(w, h):
    a = solid(w, h, (200, 202, 205), 6, 24, 0.12)
    y0, y1, x0, x1 = int(h * .22), int(h * .62), int(w * .12), int(w * .88)
    a[y0:y1, x0:x1] = vgrad(solid(x1 - x0, y1 - y0, (56, 72, 88), 5, 10), 1.1, .85)
    a[int(h * .85):] *= 0.75
    return a


def n_cab_side(w, h):
    a = np.zeros((h, w, 3), np.float32)
    a[int(h * .22):int(h * .62), int(w * .12):int(w * .88)] = (255, 220, 160)
    return a * 0.8


def p_bellows(w, h):
    a = solid(w, h, (34, 34, 36), 4, 16)
    y = np.arange(h)
    a += (np.sin(y / h * 2 * np.pi * 10) * 10)[:, None, None]
    return a


def p_roof(w, h):
    return solid(w, h, (150, 152, 150), 8, 20, 0.25)


def p_floor(w, h):
    return solid(w, h, (70, 72, 74), 6, 20, 0.2)


def p_steel(w, h):
    return solid(w, h, (120, 124, 128), 8, 16, 0.15)


def p_frame(w, h):
    return solid(w, h, (64, 66, 70), 5, 16, 0.1)


def p_white(w, h):
    return solid(w, h, (224, 226, 226), 5, 24, 0.1)


def p_concrete(w, h):
    return solid(w, h, (162, 160, 154), 14, 10, 0.2)


def p_yellow(w, h):
    return solid(w, h, (226, 178, 30), 8, 20, 0.15)


def p_hazard(w, h):
    a = solid(w, h, (226, 178, 30), 6, 20, 0.1)
    yy, xx = np.mgrid[0:h, 0:w]
    band = ((xx + yy) // max(8, h // 2)) % 2 == 1
    a[band] = (30, 30, 30)
    return a


def p_tyre(w, h):
    a = solid(w, h, (30, 30, 32), 4, 8)
    yy, xx = np.mgrid[0:h, 0:w]
    r = np.hypot(xx - w / 2, yy - h / 2) / (w / 2)
    a[r < 0.45] = (150, 152, 156)
    a[(r > 0.40) & (r < 0.46)] = (60, 60, 62)
    a[r < 0.12] = (90, 92, 96)
    return a


def p_lens(rgb):
    def f(w, h):
        a = np.empty((h, w, 3), np.float32)
        a[:] = rgb
        yy, xx = np.mgrid[0:h, 0:w]
        r = np.hypot(xx - w / 2, yy - h / 2) / (w / 2)
        return a * (1.15 - 0.35 * np.clip(r, 0, 1))[..., None]
    return f


def n_lens(rgb):
    def f(w, h):
        a = np.empty((h, w, 3), np.float32)
        a[:] = rgb
        return a
    return f


def p_housing(w, h):
    return solid(w, h, (52, 54, 58), 5, 12)


def p_sign_face(w, h):
    return solid(w, h, (236, 236, 232), 3, 30)


def n_sign_face(w, h):
    return solid(w, h, (230, 230, 220), 3, 30)


def p_sign_frame(w, h):
    return solid(w, h, (58, 60, 62), 4, 16)


def p_sign_back(w, h):
    return solid(w, h, (24, 24, 26), 3, 16)


def p_stop_board(w, h):
    """Generic aircraft stop board: yellow face, black horizontal stop bar, black/yellow side bands.
    Deliberately text-free (the app may overlay glyphs from sign_font)."""
    a = solid(w, h, (232, 186, 34), 5, 30)
    a[int(h * .44):int(h * .56), int(w * .08):int(w * .92)] = (24, 24, 24)
    k = max(8, h // 6)
    band = ((np.arange(h) // k) % 2 == 0)
    a[band, :int(w * .05)] = (24, 24, 24)
    a[band, int(w * .95):] = (24, 24, 24)
    a[:6] = (24, 24, 24)
    a[-6:] = (24, 24, 24)
    return a


def n_stop_board(w, h):
    return p_stop_board(w, h) * 0.75


def p_stand_blank(w, h):
    a = solid(w, h, (22, 22, 22), 3, 20)
    b = max(6, w // 20)
    for sl in (np.s_[:b], np.s_[-b:]):
        a[sl] = (232, 186, 34)
        a[:, sl] = (232, 186, 34)
    return a


def n_stand_blank(w, h):
    return p_stand_blank(w, h) * 0.8


def p_paint(rgb):
    def f(w, h):
        a = solid(w, h, rgb, 5, 24, 0.12)
        for k in (0.33, 0.66):
            a[:, int(w * k):int(w * k) + 2] *= 0.8
        a[int(h * .9):] *= 0.8
        return a
    return f


def p_chassis(w, h):
    return solid(w, h, (40, 42, 44), 5, 12, 0.1)


def frame_edges(a, px, rgb):
    a[:px] = rgb
    a[-px:] = rgb
    a[:, :px] = rgb
    a[:, -px:] = rgb
    return a


def p_window(w, h):
    return frame_edges(vgrad(solid(w, h, (46, 60, 74), 5, 10), 1.25, 0.75), 6, (30, 30, 32))


def p_windscreen(w, h):
    a = frame_edges(vgrad(solid(w, h, (52, 68, 84), 4, 14), 1.3, 0.7), 8, (28, 28, 30))
    a[:, w // 2 - 3:w // 2 + 3] = (28, 28, 30)
    return a


def p_headlight(w, h):
    a = solid(w, h, (40, 40, 42), 3, 8)
    a[h // 4:3 * h // 4, w // 8:3 * w // 8] = (235, 235, 225)
    a[h // 4:3 * h // 4, 5 * w // 8:7 * w // 8] = (235, 235, 225)
    return a


def n_headlight(w, h):
    a = np.zeros((h, w, 3), np.float32)
    a[h // 4:3 * h // 4, w // 8:3 * w // 8] = (255, 250, 230)
    a[h // 4:3 * h // 4, 5 * w // 8:7 * w // 8] = (255, 250, 230)
    return a


def p_uld_side(w, h):
    a = solid(w, h, (176, 180, 184), 5, 16, 0.12)
    x = np.arange(w)
    a -= ((np.sin(x / w * 2 * np.pi * 10) > 0.85).astype(np.float32) * 22)[None, :, None]
    return frame_edges(a, 8, (120, 124, 128))


def p_uld_front(w, h):
    a = solid(w, h, (176, 180, 184), 5, 16, 0.12)
    y0, y1, x0, x1 = int(h * .08), int(h * .92), int(w * .08), int(w * .92)
    a[y0:y1, x0:x1] = solid(x1 - x0, y1 - y0, (70, 82, 96), 6, 10)
    for k in range(1, 4):   # cargo net straps
        y = int(h * (0.08 + 0.84 * k / 4))
        a[y - 3:y + 3, x0:x1] = (220, 200, 60)
    return frame_edges(a, 8, (120, 124, 128))


def p_curtain(w, h):
    a = solid(w, h, (52, 64, 78), 6, 12)
    x = np.arange(w)
    return a + (np.sin(x / w * 2 * np.pi * 8) * 9)[None, :, None]


def p_belt(w, h):
    a = solid(w, h, (30, 30, 32), 3, 8)
    y = np.arange(h)
    a += ((y % 16) < 3).astype(np.float32)[:, None, None] * 22
    a[:, :10] = (226, 178, 30)
    a[:, -10:] = (226, 178, 30)
    return a


def p_rollers(w, h):
    a = solid(w, h, (110, 112, 116), 5, 8)
    x = np.arange(w)
    return a + (np.cos(x / 16 * 2 * np.pi) * 25)[None, :, None]


def p_cone(w, h):
    a = solid(w, h, (236, 92, 22), 6, 16)
    for t0, t1 in ((0.22, 0.34), (0.48, 0.60)):
        a[int(h * t0):int(h * t1)] = (238, 238, 232)
    return a


def p_grille(w, h):
    a = solid(w, h, (60, 62, 66), 4, 8)
    a[(np.arange(h) % 10) < 4] = (24, 24, 26)
    return frame_edges(a, 6, (90, 92, 96))


def p_panel(w, h):
    a = solid(w, h, (210, 212, 212), 4, 16, 0.08)
    a[int(h * .15):int(h * .45), int(w * .1):int(w * .9)] = (40, 44, 48)
    for i in range(4):
        cx = int(w * (0.2 + 0.2 * i))
        a[int(h * .6):int(h * .7), cx - 5:cx + 5] = (200, 40, 30) if i == 0 else (40, 160, 70)
    return a


def p_catering_body(w, h):
    a = solid(w, h, (228, 230, 230), 4, 24, 0.10)
    x = np.arange(w)
    a -= ((np.sin(x / w * 2 * np.pi * 24) > 0.8).astype(np.float32) * 14)[None, :, None]
    a[:10] = (170, 172, 174)
    a[-10:] = (170, 172, 174)
    return a


def p_scissor(w, h):
    im = Image.fromarray(to8(solid(w, h, (40, 42, 44), 4, 10)))
    d = ImageDraw.Draw(im)
    for k in range(3):
        x0 = k * w / 3
        d.line([(x0, h - 4), (x0 + w / 3, 4)], fill=(226, 178, 30), width=max(4, w // 20))
        d.line([(x0, 4), (x0 + w / 3, h - 4)], fill=(226, 178, 30), width=max(4, w // 20))
    return np.asarray(im, np.float32)


# name: (w, h, day_painter, night_painter_or_None)
REGIONS = {
    "jb_tunnel_side": (512, 256, p_tunnel_side, n_tunnel_side),
    "jb_tunnel_roof": (512, 128, p_roof, None),
    "jb_floor": (256, 128, p_floor, None),
    "jb_rotunda_side": (512, 256, p_rotunda_side, n_rotunda_side),
    "jb_cab_side": (256, 256, p_cab_side, n_cab_side),
    "jb_bellows": (256, 256, p_bellows, None),
    "jb_frame": (128, 128, p_frame, None),
    "column_white": (128, 256, p_white, None),
    "steel_grey": (128, 128, p_steel, None),
    "concrete": (128, 128, p_concrete, None),
    "safety_yellow": (128, 128, p_yellow, None),
    "hazard_stripe": (256, 64, p_hazard, None),
    "tyre": (128, 128, p_tyre, None),
    "rubber_black": (64, 64, p_bellows, None),
    "lens_white": (64, 64, p_lens((246, 244, 230)), n_lens((255, 250, 235))),
    "lens_red": (64, 64, p_lens((210, 40, 36)), n_lens((255, 40, 30))),
    "lens_green": (64, 64, p_lens((40, 190, 110)), n_lens((40, 255, 130))),
    "lens_amber": (64, 64, p_lens((240, 150, 20)), n_lens((255, 160, 20))),
    "lamp_housing": (64, 64, p_housing, None),
    "sign_face_blank": (256, 192, p_sign_face, n_sign_face),
    "sign_frame": (128, 64, p_sign_frame, None),
    "sign_back": (128, 96, p_sign_back, None),
    "stop_board_face": (512, 192, p_stop_board, n_stop_board),
    "stand_sign_blank": (256, 256, p_stand_blank, n_stand_blank),
    "paint_white": (256, 256, p_paint((226, 228, 228)), None),
    "paint_grey": (256, 256, p_paint((150, 154, 158)), None),
    "paint_yellow": (256, 256, p_paint((228, 180, 34)), None),
    "chassis_black": (128, 128, p_chassis, None),
    "cab_window": (128, 128, p_window, None),
    "windscreen": (256, 128, p_windscreen, None),
    "headlights": (128, 64, p_headlight, n_headlight),
    "uld_side": (256, 256, p_uld_side, None),
    "uld_front": (256, 256, p_uld_front, None),
    "cart_curtain": (256, 128, p_curtain, None),
    "belt": (128, 256, p_belt, None),
    "dolly_rollers": (256, 128, p_rollers, None),
    "cone_orange": (128, 128, p_cone, None),
    "grille": (128, 128, p_grille, None),
    "gpu_panel": (128, 128, p_panel, None),
    "catering_body": (512, 256, p_catering_body, None),
    "scissor": (256, 128, p_scissor, None),
}
EMISSIVE = sorted(k for k, v in REGIONS.items() if v[3] is not None)


def pack(sizes, size=SIZE, pad=PAD):
    """Shelf packer. Each rect gets PAD px of padding on every side (so >= 2*PAD px between rects)."""
    order = sorted(sizes, key=lambda k: (-sizes[k][1], -sizes[k][0], k))
    x = y = shelf_h = 0
    rects = {}
    for k in order:
        w, h = sizes[k]
        if x + w + 2 * pad > size:
            x, y, shelf_h = 0, y + shelf_h, 0
        if y + h + 2 * pad > size:
            raise ValueError("atlas full at " + k)
        rects[k] = (x + pad, y + pad, w, h)
        x += w + 2 * pad
        shelf_h = max(shelf_h, h + 2 * pad)
    return rects


def blit(canvas, rect, tile):
    x, y, w, h = rect
    canvas[y - PAD:y + h + PAD, x - PAD:x + w + PAD] = np.pad(to8(tile), ((PAD, PAD), (PAD, PAD), (0, 0)), mode="edge")


def build_airport2():
    rects = pack({k: (v[0], v[1]) for k, v in REGIONS.items()})
    day = np.zeros((SIZE, SIZE, 3), np.uint8)
    day[:] = (128, 128, 128)
    night = np.zeros((SIZE, SIZE, 3), np.uint8)
    for k, (w, h, pd, pn) in REGIONS.items():
        blit(day, rects[k], pd(w, h))
        if pn is not None:
            blit(night, rects[k], pn(w, h))
    Image.fromarray(day, "RGB").save(os.path.join(ATLAS_DIR, "airport2.png"), optimize=True)
    Image.fromarray(night, "RGB").save(os.path.join(ATLAS_DIR, "airport2_night.png"), optimize=True)
    with open(os.path.join(ATLAS_DIR, "airport2.json"), "w") as f:
        json.dump({k: {"x": r[0], "y": r[1], "w": r[2], "h": r[3]} for k, r in sorted(rects.items())}, f, indent=1)
        f.write("\n")
    return rects


# ------------------------------------------------------------------ sign font
SCHEMES = {
    # ICAO Annex 14 5.4 sign colour schemes (sRGB approximations; not colourimetric)
    "mandatory": {"bg": (196, 28, 36), "fg": (246, 246, 242), "desc": "mandatory instruction sign: white inscription on red"},
    "location": {"bg": (18, 18, 18), "fg": (244, 196, 30), "desc": "location sign: yellow inscription on black (the yellow border comes from the panel, not the glyphs)"},
    "direction": {"bg": (244, 196, 30), "fg": (18, 18, 18), "desc": "direction / destination sign: black inscription on yellow"},
}
ARROWS = {  # unicode arrow -> direction in degrees (0 = right, counter-clockwise)
    "\u2192": 0, "\u2197": 45, "\u2191": 90, "\u2196": 135, "\u2190": 180, "\u2199": 225, "\u2193": 270, "\u2198": 315,
}
CHARS = [chr(c) for c in range(ord("A"), ord("Z") + 1)] + [str(d) for d in range(10)] + ["-", ".", " "] + list(ARROWS)
CELL_H = 160
CAP_PX = 104
SIDE_BEARING = 12


def arrow_poly(cx, cy, size, ang):
    """Original arrow outline (shaft + triangular head) pointing +x, rotated counter-clockwise by ang."""
    L, sw, hw, hl = size, size * 0.16, size * 0.42, size * 0.46
    pts = [(-L / 2, -sw / 2), (L / 2 - hl, -sw / 2), (L / 2 - hl, -hw), (L / 2, 0), (L / 2 - hl, hw), (L / 2 - hl, sw / 2), (-L / 2, sw / 2)]
    c, s = math.cos(math.radians(ang)), math.sin(math.radians(ang))
    return [(cx + x * c - y * s, cy - (x * s + y * c)) for x, y in pts]


def glyph_tile(ch, fg, bg, font, scale=4):
    """Render one glyph cell at 4x, then downsample (anti-aliasing). Returns (array, width_px)."""
    H = CELL_H * scale
    if ch in ARROWS:
        w = int(CELL_H * 0.86)
    elif ch == " ":
        w = int(CELL_H * 0.36)
    else:
        bb = font.getbbox(ch, anchor="ls")
        w = int(math.ceil((bb[2] - bb[0]) / scale)) + 2 * SIDE_BEARING
    W = w * scale
    im = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(im)
    base = (CELL_H - (CELL_H - CAP_PX) / 2.0) * scale     # baseline so caps sit vertically centred
    if ch in ARROWS:
        d.polygon(arrow_poly(W / 2, H / 2, CAP_PX * scale * 1.05, ARROWS[ch]), fill=fg)
    elif ch != " ":
        bb = font.getbbox(ch, anchor="ls")
        d.text((SIDE_BEARING * scale - bb[0], base), ch, font=font, fill=fg, anchor="ls")
    im = im.resize((w, CELL_H), Image.LANCZOS)
    return np.asarray(im, np.float32), w


def build_sign_font():
    font = ImageFont.truetype(FONT_PATH, 400)
    bb = font.getbbox("H", anchor="ls")
    cap = bb[3] - bb[1]
    font = ImageFont.truetype(FONT_PATH, int(round(400 * CAP_PX * 4 / cap)))
    tiles = {}
    for sname, sc in SCHEMES.items():
        for ch in CHARS:
            tiles[(sname, ch)] = glyph_tile(ch, sc["fg"], sc["bg"], font)
    x = y = 0
    rects = {}
    for sname in SCHEMES:
        for ch in CHARS:
            w = tiles[(sname, ch)][1]
            if x + w + 2 * PAD > SIZE:
                x, y = 0, y + CELL_H + 2 * PAD
            rects[(sname, ch)] = (x + PAD, y + PAD, w, CELL_H)
            x += w + 2 * PAD
        x, y = 0, y + CELL_H + 2 * PAD
    if y > SIZE:
        raise ValueError("sign font atlas overflow")
    day = np.zeros((SIZE, SIZE, 3), np.uint8)
    night = np.zeros((SIZE, SIZE, 3), np.uint8)
    for k, r in rects.items():
        blit(day, r, tiles[k][0])
        blit(night, r, tiles[k][0] * 0.85)
    Image.fromarray(day, "RGB").save(os.path.join(ATLAS_DIR, "sign_font.png"), optimize=True)
    Image.fromarray(night, "RGB").save(os.path.join(ATLAS_DIR, "sign_font_night.png"), optimize=True)
    meta = {
        "schema": "vc.sign_font.v1",
        "image": "sign_font.png", "night_image": "sign_font_night.png", "size_px": [SIZE, SIZE], "padding_px": PAD,
        "cell_height_px": CELL_H, "cap_height_px": CAP_PX,
        "layout": "Each glyph cell is filled edge to edge with its scheme's background colour; place cells side by side "
                  "using 'advance' (= w) to build a continuous inscription strip. Caps are vertically centred in the cell. "
                  "Arrow keys are U+2190..U+2199; ' ' is a blank background cell.",
        "font": {"name": "Barlow SemiBold, version 1.408", "licence": "SIL Open Font License 1.1",
                 "copyright": "Copyright 2017 The Barlow Project Authors (https://github.com/jpt/barlow)",
                 "note": "Arrows are original polygons, not font glyphs. Barlow is an open typeface, not a proprietary sign typeface."},
        "colours_note": "sRGB approximations of the ICAO sign colour schemes; not a colourimetric specification.",
        "schemes": {},
    }
    for sname, sc in SCHEMES.items():
        meta["schemes"][sname] = {"description": sc["desc"], "bg": list(sc["bg"]), "fg": list(sc["fg"]),
                                  "glyphs": {ch: {"x": rects[(sname, ch)][0], "y": rects[(sname, ch)][1], "w": rects[(sname, ch)][2],
                                                  "h": rects[(sname, ch)][3], "advance": rects[(sname, ch)][2]} for ch in CHARS}}
    with open(os.path.join(ATLAS_DIR, "sign_font.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, indent=1, ensure_ascii=False)
        f.write("\n")
    return meta


def main():
    os.makedirs(ATLAS_DIR, exist_ok=True)
    rects = build_airport2()
    meta = build_sign_font()
    print("airport2 atlas: %d regions; sign font: %d glyphs x %d schemes" % (len(rects), len(CHARS), len(meta["schemes"])))


if __name__ == "__main__":
    main()
