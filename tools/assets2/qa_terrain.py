#!/usr/bin/env python3
"""Section 5 terrain QA sheet: for each material, albedo, normal, 2x2 tiled albedo, 2x2 tiled normal,
and a tinted preview (tint * albedo / albedo_mean) using terrain_classes.json. Output goes outside the repo."""
import json, os, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SRC = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "assets", "terrain")
OUT = sys.argv[2] if len(sys.argv) > 2 else "/workspace/vc-studio/previews/assets2/terrain_sheet.png"
MATS = ["rock", "sand", "snow", "cropland", "grassland", "shrubland", "forest_canopy", "wetland", "urban", "bare_ground"]

def hexrgb(h):
    return np.array([int(h[i:i + 2], 16) for i in (1, 3, 5)], float) / 255.0

def tile2(im):
    a = np.asarray(im.convert("RGB"))
    return Image.fromarray(np.tile(a, (2, 2, 1)))

def seam_ratio(im, axis):
    a = np.asarray(im.convert("RGB")).astype(float).mean(-1)
    b = np.moveaxis(a, axis, 1)
    t = np.concatenate([b, b], 1)
    n = b.shape[1]
    d = np.abs(np.diff(t, axis=1)).mean(0)
    return d[n - 1] / max(np.delete(d, n - 1).mean(), 1e-9)

def main():
    cls = json.load(open(os.path.join(SRC, "terrain_classes.json")))
    # texture -> list of (class code, tint, tile size)
    uses = {}
    for code, c in cls["classes"].items():
        uses.setdefault(c["texture"], []).append((code, c["tint"], c["tile_size_m"], c["name"]))
        for vn, v in c.get("variants", {}).items():
            uses.setdefault(v["texture"], []).append((code + " " + vn, v["tint"], v["tile_size_m"], vn))
    uses.setdefault("rock", []).append(("slope", cls["slope_override"]["tint"], cls["slope_override"]["tile_size_m"], "slope override"))
    T = 256
    lab_w = 150
    cols = 5
    rowh = T + 34
    rows = len(MATS) + 1
    W = lab_w + cols * (T + 8) + 8
    H = 40 + rows * rowh + 10
    sheet = Image.new("RGB", (W, H), (24, 24, 26))
    d = ImageDraw.Draw(sheet)
    try:
        font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 15)
        small = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 12)
    except Exception:
        font = small = ImageFont.load_default()
    d.text((10, 10), "Section 5 terrain detail - albedo | normal (OpenGL Y+) | albedo 2x2 | normal 2x2 | tinted (terrain_classes.json)", fill=(235, 235, 235), font=font)
    heads = ["albedo", "normal", "albedo 2x2", "normal 2x2", "tinted"]
    stats = []
    for i, m in enumerate(MATS + ["water"]):
        y = 40 + i * rowh
        d.text((8, y + T // 2 - 10), m, fill=(235, 235, 235), font=font)
        if m == "water":
            ims = [None,
                   Image.open(os.path.join(SRC, "water_normal_a.png")),
                   None,
                   tile2(Image.open(os.path.join(SRC, "water_normal_a.png"))),
                   None]
            nb = Image.open(os.path.join(SRC, "water_normal_b.png"))
        else:
            alb = Image.open(os.path.join(SRC, m + "_albedo.png"))
            nrm = Image.open(os.path.join(SRC, m + "_normal.png"))
            ims = [alb, nrm, tile2(alb), tile2(nrm), None]
        for j in range(4):
            x = lab_w + j * (T + 8)
            if ims[j] is None:
                continue
            sheet.paste(ims[j].convert("RGB").resize((T, T), Image.LANCZOS if j < 2 else Image.BOX), (x, y))
            if j >= 2:  # mark the wrap joins
                dd = ImageDraw.Draw(sheet)
                dd.line([(x + T // 2, y), (x + T // 2, y + 6)], fill=(255, 60, 60))
                dd.line([(x, y + T // 2), (x + 6, y + T // 2)], fill=(255, 60, 60))
            if i == 0:
                d.text((x, 26), heads[j], fill=(200, 200, 200), font=small)
        # tinted column
        x = lab_w + 4 * (T + 8)
        if i == 0:
            d.text((x, 26), heads[4], fill=(200, 200, 200), font=small)
        if m == "water":
            # water: tint as base colour, modulated by the ripple normal lit from upper left, a and b side by side
            code, tint, tm, nm = uses["water"][0]
            tcol = hexrgb(tint)
            L = np.array([-0.4, 0.4, 0.82]); L /= np.linalg.norm(L)
            for k, fn in enumerate(["water_normal_a.png", "water_normal_b.png"]):
                v = np.asarray(Image.open(os.path.join(SRC, fn)).convert("RGB")).astype(float) / 127.5 - 1
                lit = np.clip((v * L).sum(-1), 0, 1)
                lit = np.clip((lit - lit.mean()) * 4.0 + 0.5, 0, 1)   # contrast-stretched so the ripples read in the preview
                img = np.clip(tcol[None, None, :] * (0.45 + 1.1 * lit[..., None]), 0, 1)
                sub = Image.fromarray((img * 255).astype(np.uint8)).resize((T // 2 - 2, T // 2 - 2), Image.BOX)
                sheet.paste(sub, (x + k * (T // 2 + 2), y))
                tb = np.tile(np.asarray(Image.fromarray((img * 255).astype(np.uint8))), (2, 2, 1))
                sheet.paste(Image.fromarray(tb).resize((T // 2 - 2, T // 2 - 2), Image.BOX), (x + k * (T // 2 + 2), y + T // 2 + 2))
            d.text((x, y + T + 4), "80 %s  a | b, 2x2 below" % tint, fill=(210, 210, 210), font=small)
            for fn in ["water_normal_a.png", "water_normal_b.png"]:
                im = Image.open(os.path.join(SRC, fn))
                stats.append((fn, seam_ratio(im, 1), seam_ratio(im, 0)))
        else:
            alb = np.asarray(Image.open(os.path.join(SRC, m + "_albedo.png")).convert("RGB")).astype(float) / 255.0
            nrm = np.asarray(Image.open(os.path.join(SRC, m + "_normal.png")).convert("RGB")).astype(float) / 127.5 - 1
            mean = alb.mean()
            L = np.array([-0.4, 0.4, 0.82]); L /= np.linalg.norm(L)
            shade = np.clip((nrm * L).sum(-1), 0, 1) / L[2]
            ulist = uses.get(m, [])
            k = len(ulist)
            for q, (code, tint, tm, nm) in enumerate(ulist):
                tcol = hexrgb(tint)
                img = np.clip(tcol[None, None, :] * (alb / mean) * (0.45 + 0.55 * shade[..., None]), 0, 1)
                w = T // max(k, 1) - (4 if k > 1 else 0)
                sub = Image.fromarray((img * 255).astype(np.uint8)).resize((w, T), Image.BOX)
                sheet.paste(sub, (x + q * (w + 4), y))
            lab = "  ".join("%s %s %sm" % (c, t, s) for c, t, s, _ in ulist)
            d.text((x, y + T + 4), lab, fill=(210, 210, 210), font=small)
            for fn in [m + "_albedo.png", m + "_normal.png"]:
                im = Image.open(os.path.join(SRC, fn))
                stats.append((fn, seam_ratio(im, 1), seam_ratio(im, 0)))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    sheet.save(OUT)
    print(OUT, sheet.size)
    for s in stats:
        print("%-28s seam ratio x %.2f  y %.2f" % s)

if __name__ == "__main__":
    main()
