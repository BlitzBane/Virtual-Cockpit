"""Section 7 store and brand media (original CC0 artwork, drawn with Pillow).

Writes to media/: adaptive icon layers (432 px), Play icon (512 px), Play feature graphic (1024x500),
device frames (PNG with a transparent screen + JSON screen rect). Also writes QA previews
(circle / squircle icon masks, frames over a test pattern) to /workspace/vc-studio/previews/assets2/.

Run: python3 tools/assets2/media_images.py
"""
import json
import math
import os

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MEDIA = os.path.join(ROOT, "media")
PREV = "/workspace/vc-studio/previews/assets2"
FONTS = "/usr/share/fonts/truetype/sand-box/google"
F_HEAD = os.path.join(FONTS, "Barlow Semi Condensed", "BarlowSemiCondensed-Bold.ttf")
F_HEAD_L = os.path.join(FONTS, "Barlow Semi Condensed", "BarlowSemiCondensed-Light.ttf")
F_BODY = os.path.join(FONTS, "Inter", "Inter-VariableFont_opsz,wght.ttf")

# brand palette
BG0 = (3, 5, 9)
BG1 = (10, 20, 36)
CYAN = (34, 227, 255)
MAGENTA = (255, 43, 214)
WHITE = (244, 247, 250)
SKY = (14, 44, 74)
GROUND = (46, 30, 20)

SS = 4  # supersampling factor


def font(path, size, weight=None):
    f = ImageFont.truetype(path, size)
    if weight is not None:
        try:
            f.set_variation_by_axes([14 if "opsz" in path else weight, weight] if "opsz" in path else [weight])
        except Exception:
            pass
    return f


def gradient(w, h, c0, c1, radial=True, centre=(0.5, 0.42)):
    im = Image.new("RGB", (w, h))
    px = im.load()
    cx, cy = centre[0] * w, centre[1] * h
    rmax = math.hypot(max(cx, w - cx), max(cy, h - cy))
    for y in range(h):
        for x in range(w):
            t = math.hypot(x - cx, y - cy) / rmax if radial else y / (h - 1)
            t = min(1.0, t)
            px[x, y] = tuple(int(c1[i] + (c0[i] - c1[i]) * t) for i in range(3))
    return im


def _rot(cx, cy, x, y, a):
    ca, sa = math.cos(a), math.sin(a)
    return (cx + x * ca - y * sa, cy + x * sa + y * ca)


def motif(size, R, cx=None, cy=None, bank_deg=-8.0, pitch_px=0.0, ball=True):
    """Generic attitude-indicator motif on a transparent RGBA canvas (supersampled internally).
    R = outer ring radius in output px. Original design: ring + bank ticks, attitude ball, pitch marks,
    magenta command chevron and a white own-ship symbol."""
    W = size[0] * SS
    H = size[1] * SS
    cx = (size[0] / 2 if cx is None else cx) * SS
    cy = (size[1] / 2 if cy is None else cy) * SS
    R = R * SS
    im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    a = math.radians(bank_deg)
    rb = R * 0.80
    if ball:
        # attitude ball: sky / ground split by a banked horizon, clipped to a circle
        ballim = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        bd = ImageDraw.Draw(ballim)
        big = R * 3
        hy = pitch_px * SS
        sky = [_rot(cx, cy, x, y, a) for x, y in ((-big, hy - big * 2), (big, hy - big * 2), (big, hy), (-big, hy))]
        gnd = [_rot(cx, cy, x, y, a) for x, y in ((-big, hy), (big, hy), (big, hy + big * 2), (-big, hy + big * 2))]
        bd.polygon(sky, fill=SKY + (255,))
        bd.polygon(gnd, fill=GROUND + (255,))
        # pitch marks
        step = rb * 0.22
        for k in (-2, -1, 1, 2):
            half = rb * (0.30 if k % 2 == 0 else 0.16)
            y = hy - k * step
            p0 = _rot(cx, cy, -half, y, a)
            p1 = _rot(cx, cy, half, y, a)
            bd.line([p0, p1], fill=WHITE + (200,), width=int(R * 0.035))
        # horizon line
        bd.line([_rot(cx, cy, -big, hy, a), _rot(cx, cy, big, hy, a)], fill=WHITE + (255,), width=int(R * 0.05))
        mask = Image.new("L", (W, H), 0)
        ImageDraw.Draw(mask).ellipse([cx - rb, cy - rb, cx + rb, cy + rb], fill=255)
        im.paste(ballim, (0, 0), Image.composite(ballim.getchannel("A"), Image.new("L", (W, H), 0), mask))
        d.ellipse([cx - rb, cy - rb, cx + rb, cy + rb], outline=(0, 0, 0, 255), width=int(R * 0.03))
    # bank scale ring (top arc) with ticks
    rw = int(R * 0.07)
    d.arc([cx - R, cy - R, cx + R, cy + R], start=210, end=330, fill=CYAN + (255,), width=rw)
    for deg, ln in ((-60, 0.16), (-45, 0.10), (-30, 0.16), (-20, 0.10), (-10, 0.10), (10, 0.10), (20, 0.10), (30, 0.16), (45, 0.10), (60, 0.16)):
        t = math.radians(deg - 90)
        p0 = (cx + R * math.cos(t), cy + R * math.sin(t))
        p1 = (cx + R * (1 + ln) * math.cos(t), cy + R * (1 + ln) * math.sin(t))
        d.line([p0, p1], fill=CYAN + (255,), width=int(R * 0.05))
    # zero-bank index: cyan triangle above the ring; bank pointer: white triangle inside, rotated with bank
    s = R * 0.13
    d.polygon([(cx, cy - R - rw / 2), (cx - s, cy - R - s * 1.6), (cx + s, cy - R - s * 1.6)], fill=CYAN + (255,))
    tip = _rot(cx, cy, 0, -R + rw * 0.9, a)
    l = _rot(cx, cy, -s * 0.9, -R + rw * 0.9 + s * 1.5, a)
    r = _rot(cx, cy, s * 0.9, -R + rw * 0.9 + s * 1.5, a)
    d.polygon([tip, l, r], fill=WHITE + (255,))
    # magenta command chevron (flight-director style, generic shape)
    cw, ch, th = R * 0.62, R * 0.20, R * 0.10
    oy = cy - R * 0.02
    for sgn in (-1, 1):
        d.polygon([(cx, oy), (cx + sgn * cw, oy + ch), (cx + sgn * cw, oy + ch + th), (cx, oy + th)], fill=MAGENTA + (255,))
    # own-ship symbol: white wing bars + centre square, thin black outline
    wl, wy, wt = R * 0.34, cy + R * 0.02, R * 0.07
    for sgn in (-1, 1):
        x0 = cx + sgn * R * 0.30
        box = [min(x0, x0 + sgn * wl), wy - wt / 2, max(x0, x0 + sgn * wl), wy + wt / 2]
        d.rectangle(box, fill=WHITE + (255,), outline=(0, 0, 0, 255), width=int(R * 0.015))
    q = R * 0.055
    d.rectangle([cx - q, wy - q, cx + q, wy + q], fill=WHITE + (255,), outline=(0, 0, 0, 255), width=int(R * 0.015))
    return im.resize(size, Image.LANCZOS)


def save_png(im, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    im.save(path, optimize=True)
    return path


def icon_background(n=432):
    im = gradient(n, n, BG0, BG1, True, (0.5, 0.40))
    ov = Image.new("RGBA", (n * SS, n * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    # faint cyan perspective grid in the lower half (horizon glow), extends to full bleed
    hy = n * 0.62 * SS
    for k in range(-12, 13):
        d.line([(n * SS / 2 + k * 6 * SS, hy), (n * SS / 2 + k * 70 * SS, n * SS)], fill=CYAN + (28,), width=SS)
    y = hy
    gap = 6 * SS
    while y < n * SS:
        d.line([(0, y), (n * SS, y)], fill=CYAN + (24,), width=SS)
        gap *= 1.45
        y += gap
    d.line([(0, hy), (n * SS, hy)], fill=CYAN + (60,), width=2 * SS)
    ov = ov.resize((n, n), Image.LANCZOS)
    glow = Image.new("RGBA", (n, n), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([n * 0.15, n * 0.52, n * 0.85, n * 0.72], fill=MAGENTA + (40,))
    glow = glow.filter(ImageFilter.GaussianBlur(n * 0.06))
    out = im.convert("RGBA")
    out.alpha_composite(glow)
    out.alpha_composite(ov)
    return out.convert("RGB")


def icon_foreground(n=432):
    # key content inside the central 264 px (radius 132): ring radius 92; ticks and index reach about 110 px
    return motif((n, n), 92, bank_deg=-8.0, pitch_px=4.0)


def feature_graphic():
    w, h = 1024, 500
    im = gradient(w, h, BG0, BG1, True, (0.74, 0.45)).convert("RGBA")
    ov = Image.new("RGBA", (w * SS, h * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    hy = h * 0.70 * SS
    vx = w * 0.74 * SS
    for k in range(-30, 31):
        d.line([(vx + k * 10 * SS, hy), (vx + k * 120 * SS, h * SS)], fill=CYAN + (22,), width=SS)
    y, gap = hy, 5 * SS
    while y < h * SS:
        d.line([(0, y), (w * SS, y)], fill=CYAN + (20,), width=SS)
        gap *= 1.4
        y += gap
    d.line([(0, hy), (w * SS, hy)], fill=CYAN + (70,), width=2 * SS)
    im.alpha_composite(ov.resize((w, h), Image.LANCZOS))
    glow = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse([600, 250, 1000, 450], fill=MAGENTA + (36,))
    im.alpha_composite(glow.filter(ImageFilter.GaussianBlur(40)))
    im.alpha_composite(motif((w, h), 150, cx=760, cy=245, bank_deg=-10.0, pitch_px=6.0))
    d = ImageDraw.Draw(im)
    fh = font(F_HEAD, 92)
    fl = font(F_HEAD_L, 92)
    fb = font(F_BODY, 26, 450)
    x0 = 64
    d.text((x0, 140), "VIRTUAL", font=fl, fill=WHITE)
    d.text((x0, 224), "COCKPIT", font=fh, fill=WHITE)
    d.rectangle([x0, 336, x0 + 120, 341], fill=MAGENTA)
    d.text((x0, 362), "Glass-cockpit flight display", font=fb, fill=CYAN)
    return im.convert("RGB")


FRAMES = {
    # name: screen size, bezel (side, top, bottom), body corner radius, camera position ("top" / "top_right" / None)
    "phone": ((1080, 2400), (34, 46, 46), 110, "top"),
    "foldable_inner": ((2256, 2504), (40, 40, 40), 70, "top_right"),
    "cover": ((1080, 2520), (32, 52, 44), 96, "top"),
}
MARGIN = 8  # transparent margin around the body for side buttons


def device_frame(name):
    (sw, sh), (bs, bt, bb), rad, cam = FRAMES[name]
    bw, bh = sw + 2 * bs, sh + bt + bb
    W, H = bw + 2 * MARGIN, bh + 2 * MARGIN
    im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    x0, y0 = MARGIN, MARGIN
    # side buttons (right edge)
    for (yy, ll) in ((0.20, 0.10), (0.33, 0.06)):
        d.rounded_rectangle([x0 + bw - 4, y0 + bh * yy, x0 + bw + MARGIN - 1, y0 + bh * (yy + ll)], radius=3, fill=(40, 44, 50, 255))
    d.rounded_rectangle([x0, y0, x0 + bw - 1, y0 + bh - 1], radius=rad, fill=(52, 57, 64, 255))
    d.rounded_rectangle([x0 + 4, y0 + 4, x0 + bw - 5, y0 + bh - 5], radius=rad - 4, fill=(22, 24, 28, 255))
    d.rounded_rectangle([x0 + 10, y0 + 10, x0 + bw - 11, y0 + bh - 11], radius=rad - 10, fill=(6, 7, 9, 255))
    sx, sy = x0 + bs, y0 + bt
    if cam == "top":
        r = min(bt * 0.28, 14)
        d.ellipse([x0 + bw / 2 - r, y0 + bt / 2 - r, x0 + bw / 2 + r, y0 + bt / 2 + r], fill=(18, 22, 30, 255), outline=(40, 46, 58, 255), width=2)
    elif cam == "top_right":
        r = 11
        d.ellipse([sx + sw - 140 - r, y0 + bt / 2 - r, sx + sw - 140 + r, y0 + bt / 2 + r], fill=(18, 22, 30, 255), outline=(40, 46, 58, 255), width=2)
    # screen: fully transparent rectangle
    d.rectangle([sx, sy, sx + sw - 1, sy + sh - 1], fill=(0, 0, 0, 0))
    meta = {
        "name": name,
        "image": name + ".png",
        "outer_px": [W, H],
        "screen_px": [sw, sh],
        "screen_rect_px": {"x": sx, "y": sy, "w": sw, "h": sh},
        "screen_corner_radius_px": 0,
        "note": "Generic original device frame (no brand). Place the screenshot at screen_rect_px under the frame; the screen area is fully transparent.",
    }
    return im, meta


def squircle_mask(n, e=4.0):
    m = Image.new("L", (n * SS, n * SS), 0)
    pts = []
    R = n * SS / 2
    for i in range(720):
        t = 2 * math.pi * i / 720
        c, s = math.cos(t), math.sin(t)
        pts.append((R + R * math.copysign(abs(c) ** (2 / e), c), R + R * math.copysign(abs(s) ** (2 / e), s)))
    ImageDraw.Draw(m).polygon(pts, fill=255)
    return m.resize((n, n), Image.LANCZOS)


def previews(bg, fg, play, frames):
    os.makedirs(PREV, exist_ok=True)
    comp = bg.convert("RGBA")
    comp.alpha_composite(fg)
    vis = comp.crop((72, 72, 360, 360))  # launcher shows the central 288 px (72/108 dp) of each layer
    n = 288
    circ = Image.new("L", (n * SS, n * SS), 0)
    ImageDraw.Draw(circ).ellipse([0, 0, n * SS - 1, n * SS - 1], fill=255)
    circ = circ.resize((n, n), Image.LANCZOS)
    sq = squircle_mask(n)
    rr = Image.new("L", (n, n), 0)
    ImageDraw.Draw(rr).rounded_rectangle([0, 0, n - 1, n - 1], radius=int(n * 0.22), fill=255)
    sheet = Image.new("RGB", (4 * (n + 40) + 432 + 40, 432 + 120), (128, 128, 128))
    d = ImageDraw.Draw(sheet)
    f = font(F_BODY, 20, 500)
    full = comp.copy()
    ImageDraw.Draw(full).ellipse([216 - 132, 216 - 132, 216 + 132, 216 + 132], outline=(255, 255, 0, 255), width=2)
    ImageDraw.Draw(full).rectangle([72, 72, 359, 359], outline=(255, 80, 80, 255), width=2)
    sheet.paste(full.convert("RGB"), (20, 60))
    d.text((20, 20), "432 layers: yellow = 264 safe zone, red = 288 visible", font=f, fill=(0, 0, 0))
    x = 432 + 60
    for label, m in (("circle", circ), ("squircle", sq), ("rounded square", rr)):
        sheet.paste(vis.convert("RGB"), (x, 60 + 72), m)
        d.text((x, 20 + 72), label, font=f, fill=(0, 0, 0))
        x += n + 40
    sheet.paste(play.resize((n, n), Image.LANCZOS).convert("RGB"), (x, 60 + 72))
    d.text((x, 20 + 72), "play 512 (scaled)", font=f, fill=(0, 0, 0))
    sheet.save(os.path.join(PREV, "media_icon_masks.png"))
    # frames over a test pattern
    tiles = []
    for name, (im, meta) in frames.items():
        r = meta["screen_rect_px"]
        pat = Image.new("RGBA", im.size, (0, 0, 0, 0))
        scr = gradient(64, 64, (20, 30, 60), (220, 60, 200), False).resize((r["w"], r["h"]))
        ImageDraw.Draw(scr).rectangle([0, 0, r["w"] - 1, r["h"] - 1], outline=(0, 255, 0), width=6)
        pat.paste(scr, (r["x"], r["y"]))
        pat.alpha_composite(im)
        bgc = Image.new("RGBA", im.size, (235, 235, 235, 255))
        bgc.alpha_composite(pat)
        s = 900 / im.size[1]
        tiles.append(bgc.resize((int(im.size[0] * s), 900), Image.LANCZOS))
    W = sum(t.size[0] for t in tiles) + 40 * (len(tiles) + 1)
    sh = Image.new("RGB", (W, 980), (255, 255, 255))
    x = 40
    for t in tiles:
        sh.paste(t.convert("RGB"), (x, 40))
        x += t.size[0] + 40
    sh.save(os.path.join(PREV, "media_frames.png"))


def main():
    bg = icon_background()
    fg = icon_foreground()
    save_png(bg, os.path.join(MEDIA, "icon", "ic_launcher_background.png"))
    save_png(fg, os.path.join(MEDIA, "icon", "ic_launcher_foreground.png"))
    # Play icon: full-bleed square (Play applies its own mask), same layers composed at 512 px
    play = icon_background(512).convert("RGBA")
    play.alpha_composite(motif((512, 512), 172, bank_deg=-8.0, pitch_px=5.0))
    play = play.convert("RGB")
    save_png(play, os.path.join(MEDIA, "icon", "play_icon_512.png"))
    save_png(feature_graphic(), os.path.join(MEDIA, "feature_graphic.png"))
    frames = {}
    for name in FRAMES:
        im, meta = device_frame(name)
        save_png(im, os.path.join(MEDIA, "frames", name + ".png"))
        with open(os.path.join(MEDIA, "frames", name + ".json"), "w") as fh:
            json.dump(meta, fh, indent=2)
            fh.write("\n")
        frames[name] = (im, meta)
    previews(bg, fg, play, frames)
    print("media images written")


if __name__ == "__main__":
    main()
