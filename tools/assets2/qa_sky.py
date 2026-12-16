"""QA previews for section 4 (sky). Writes to <out_dir>:
  sky_composite.png  day scenes per haze preset with sprites composited (premultiplied over), plus a night scene
  sky_clouds_sheet.png  all 8 cloud atlases over a sky gradient and over a checkerboard (alpha check)
  sky_star_map.png  stars_equirect with an RA/Dec grid and catalogue positions of reference stars circled
  python3 tools/assets2/qa_sky.py <out_dir>
"""
import json
import math
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SKY = os.path.join(ROOT, "assets", "sky")
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


def lin(c):
    c = np.asarray(c, np.float32)
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4)


def srgb(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * c ** (1 / 2.4) - 0.055)


def gradient(w, h, hor, zen, horizon_y):
    y = np.arange(h, dtype=np.float32)[:, None, None]
    t = np.clip((horizon_y - y) / horizon_y, 0, 1) ** 0.55
    c = lin(hor)[None, None, :] * (1 - t) + lin(zen)[None, None, :] * t
    img = np.repeat(srgb(c), w, axis=1)
    ground = np.array([0.30, 0.34, 0.26])
    below = (y >= horizon_y)
    gfade = np.clip((y - horizon_y) / (h - horizon_y), 0, 1)
    gcol = ground * (0.75 + 0.25 * gfade) * 0.6 + np.asarray(hor) * 0.4 * (1 - gfade)
    return np.where(below, gcol, img).astype(np.float32)


def load_rgba(path):
    return np.asarray(Image.open(path).convert("RGBA")).astype(np.float32) / 255


def paste(dst, src, x, y, scale=1.0, tint=1.0, fog=None):
    """Premultiplied over; src cropped RGBA (premultiplied). fog=(colour, f) mixes the sprite toward the haze colour."""
    if scale != 1.0:
        # resize each channel as float: Pillow's RGBA resize assumes straight alpha and would distort premultiplied data
        nw, nh = max(1, int(src.shape[1] * scale)), max(1, int(src.shape[0] * scale))
        s = np.dstack([np.asarray(Image.fromarray(src[..., c].astype(np.float32), "F").resize((nw, nh), Image.BILINEAR if scale < 1 else Image.BICUBIC, reducing_gap=2.0)) for c in range(4)])
        s = np.clip(s, 0, 1)
    else:
        s = src
    h, w = s.shape[:2]
    x0, y0 = int(x - w / 2), int(y - h)
    X0, Y0 = max(0, x0), max(0, y0)
    X1, Y1 = min(dst.shape[1], x0 + w), min(dst.shape[0], y0 + h)
    if X0 >= X1 or Y0 >= Y1:
        return
    s = s[Y0 - y0:Y1 - y0, X0 - x0:X1 - x0]
    rgb, a = s[..., :3] * tint, s[..., 3:4]
    if fog is not None:
        col, f = fog
        rgb = rgb * (1 - f) + np.asarray(col)[None, None, :] * a * f
    dst[Y0:Y1, X0:X1] = rgb + dst[Y0:Y1, X0:X1] * (1 - a)


def sprite(atlas, meta, name, k):
    sp = meta["atlases"][name]["sprites"][k]
    return atlas[name][sp["y"]:sp["y"] + sp["h"], sp["x"]:sp["x"] + sp["w"]], sp


def composite(out):
    meta = json.load(open(os.path.join(SKY, "clouds", "clouds.json")))
    atlas = {n: load_rgba(os.path.join(SKY, "clouds", a["file"])) for n, a in meta["atlases"].items()}
    haze = json.load(open(os.path.join(SKY, "haze_presets.json")))["presets"]
    sun = load_rgba(os.path.join(SKY, "sun.png"))
    W, H, hy = 1600, 700, 520
    panels = []
    for pi, pname in enumerate(["clear", "hazy", "smoggy", "maritime"]):
        lv = haze[pname]["levels"][1]
        img = gradient(W, H, lv["horizon"], lv["zenith"], hy)
        hor = np.asarray(lv["horizon"], np.float32)
        # cirrus high
        c, _ = sprite(atlas, meta, "cirrus", pi % 4)
        paste(img, c, 1050, 230, 0.55)
        paste(img, sun, 1250, 260, 0.6)
        if pname == "clear":
            cb, _ = sprite(atlas, meta, "cumulonimbus", 0)
            paste(img, cb, 330, hy + 8, 0.30, fog=(hor, 0.35))
        tc, _ = sprite(atlas, meta, "towering_cumulus", pi)
        paste(img, tc, 1380, hy + 4, 0.22, fog=(hor, 0.30))
        sc, _ = sprite(atlas, meta, "stratocumulus", pi)
        paste(img, sc, 800, hy + 2, 0.35, fog=(hor, 0.45))
        # cumulus kept apart from the stratocumulus bar, the towering cumulus and the cumulonimbus:
        # stacked sprites hid each other's middles and left arch/bridge shapes that are not in the atlases
        cumulus_spots = ([(130, 480, 0.20), (720, 505, 0.24), (1110, 440, 0.26)] if pname == "clear"
                         else [(250, 470, 0.24), (1130, 440, 0.26)])
        for j, (x, y, s) in enumerate(cumulus_spots):
            cu, _ = sprite(atlas, meta, "cumulus", (j + pi) % 8)
            paste(img, cu, x, y, s, fog=(hor, max(0, 0.45 - s * 0.6)))
        fb, _ = sprite(atlas, meta, "fog_bank", pi)
        paste(img, fb, 1150, hy + 6, 0.28, fog=(hor, 0.2))
        im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8))
        d = ImageDraw.Draw(im)
        d.text((12, 10), "%s @ 3000 ft  (horizon %s, zenith %s, vis %d m)" % (pname, lv["horizon_hex"], lv["zenith_hex"], lv["visibility_m"]),
               fill=(20, 20, 20), font=ImageFont.truetype(FONT, 22))
        panels.append(im)
    # altitude strips for every preset
    strip = Image.new("RGB", (W, 260), (16, 18, 22))
    d = ImageDraw.Draw(strip)
    f = ImageFont.truetype(FONT, 16)
    for pi, pname in enumerate(["clear", "hazy", "smoggy", "maritime"]):
        for li, lv in enumerate(haze[pname]["levels"]):
            g = gradient(90, 200, lv["horizon"], lv["zenith"], 200)
            strip.paste(Image.fromarray((np.clip(g, 0, 1) * 255).astype(np.uint8)), (20 + pi * 400 + li * 95, 40))
            d.text((20 + pi * 400 + li * 95, 242), "%d ft" % lv["alt_ft"], fill=(220, 220, 220), font=f)
        d.text((20 + pi * 400, 12), pname + " (zenith top, horizon bottom)", fill=(230, 230, 230), font=f)
    # night
    stars = Image.open(os.path.join(SKY, "stars_equirect.png")).convert("RGB")
    sx0 = int(60 / 360 * 4096)
    night = np.asarray(stars.crop((sx0, int(50 / 180 * 2048), sx0 + 1600, int(50 / 180 * 2048) + 700))).astype(np.float32) / 255
    night = night + np.array([0.010, 0.016, 0.035])
    ph = load_rgba(os.path.join(SKY, "moon_phases.png"))
    for k, x in ((3, 1300), (1, 200)):
        fr = ph[:, k * 512:(k + 1) * 512]
        paste(night, fr, x, 330, 0.35)
    cu, _ = sprite(atlas, meta, "stratocumulus", 1)
    paste(night, cu, 800, 690, 0.5, tint=0.12)
    nim = Image.fromarray((np.clip(night, 0, 1) * 255).astype(np.uint8))
    ImageDraw.Draw(nim).text((12, 10), "night: stars_equirect (Orion/Taurus region) + moon phases 3 and 1 + dim stratocumulus",
                             fill=(220, 220, 220), font=ImageFont.truetype(FONT, 22))
    sheet = Image.new("RGB", (W * 2, H * 3 + 260), (10, 10, 12))
    for i, p in enumerate(panels):
        sheet.paste(p, ((i % 2) * W, (i // 2) * H))
    sheet.paste(nim, (0, 2 * H))
    sheet.paste(strip, (W, 2 * H + 220))
    phs = Image.fromarray((np.clip(ph[..., :3] + np.array([0.03, 0.04, 0.07]) * (1 - ph[..., 3:]), 0, 1) * 255).astype(np.uint8)).resize((1600, 200))
    sheet.paste(phs, (W, 2 * H))
    sheet.save(os.path.join(out, "sky_composite.png"), optimize=True)


def clouds_sheet(out):
    meta = json.load(open(os.path.join(SKY, "clouds", "clouds.json")))
    names = list(meta["atlases"])
    T = 768
    sheet = Image.new("RGB", (T * 4, (T + 40) * 4), (14, 16, 20))
    d = ImageDraw.Draw(sheet)
    f = ImageFont.truetype(FONT, 20)
    for i, n in enumerate(names):
        a = load_rgba(os.path.join(SKY, "clouds", meta["atlases"][n]["file"]))
        h = a.shape[0]
        t = np.linspace(0, 1, h)[:, None, None]
        sky = (1 - t) * np.array([0.25, 0.45, 0.78]) + t * np.array([0.62, 0.74, 0.88])
        o1 = a[..., :3] + sky * (1 - a[..., 3:])
        yy, xx = np.mgrid[0:h, 0:h]
        chk = (((yy // 64) + (xx // 64)) % 2)[..., None] * 0.35 + 0.35
        o2 = a[..., :3] + chk * (1 - a[..., 3:])
        col = (i % 2) * 2
        row = i // 2
        for k, o in enumerate((o1, o2)):
            im = Image.fromarray((np.clip(o, 0, 1) * 255).astype(np.uint8)).resize((T, T), Image.LANCZOS)
            sheet.paste(im, ((col + k) * T, row * (T + 40) + 40))
        sp = meta["atlases"][n]["sprites"]
        d.text((col * T + 10, row * (T + 40) + 8), "%s  (%d sprites, %s m each)  sky | checker" % (n, len(sp), sp[0]["world_size_m"]), fill=(230, 230, 230), font=f)
    sheet.save(os.path.join(out, "sky_clouds_sheet.png"), optimize=True)


def star_map(out):
    st = json.load(open(os.path.join(SKY, "stars.json")))["stars"]
    img = Image.open(os.path.join(SKY, "stars_equirect.png")).convert("RGB")
    W, H = img.size
    arr = np.asarray(img).astype(np.float32) / 255
    arr = np.clip(arr * 1.8, 0, 1)
    im = Image.fromarray((arr * 255).astype(np.uint8))
    d = ImageDraw.Draw(im)
    f = ImageFont.truetype(FONT, 22)
    for ra in range(0, 360, 30):
        x = ra / 360 * W
        d.line((x, 0, x, H), fill=(40, 50, 80))
        d.text((x + 4, H / 2 + 4), "%dh" % (ra // 15), fill=(90, 110, 160), font=f)
    for dec in range(-60, 90, 30):
        y = (90 - dec) / 180 * H
        d.line((0, y, W, y), fill=(40, 50, 80))
        d.text((6, y + 4), "%+d" % dec, fill=(90, 110, 160), font=f)
    ref = {2491: "Sirius", 2326: "Canopus", 5340: "Arcturus", 7001: "Vega", 2061: "Betelgeuse", 1713: "Rigel", 424: "Polaris", 5459: "Alpha Cen A", 1457: "Aldebaran", 6134: "Antares"}
    for s in st:
        if s["hr"] in ref:
            x, y = s["ra_deg"] / 360 * W, (90 - s["dec_deg"]) / 180 * H
            d.ellipse((x - 18, y - 18, x + 18, y + 18), outline=(255, 0, 255), width=2)
            d.text((x + 22, y - 12), "%s  RA %.2f  Dec %+.2f  V %.2f  B-V %s" % (ref[s["hr"]], s["ra_deg"], s["dec_deg"], s["mag"], s["bv_colour"]), fill=(255, 120, 255), font=f)
    d.text((10, 10), "stars_equirect.png (brightened x1.8 for QA) - BSC5P, J2000; u = RA/360, v = (90 - Dec)/180; magenta = catalogue positions from stars.json",
           fill=(230, 230, 230), font=f)
    im.save(os.path.join(out, "sky_star_map.png"), optimize=True)


if __name__ == "__main__":
    o = sys.argv[1]
    os.makedirs(o, exist_ok=True)
    composite(o)
    clouds_sheet(o)
    star_map(o)
    print("ok")
