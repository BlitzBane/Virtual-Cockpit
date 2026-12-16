"""2D QA plots for section 6: approach-light layouts (plan view) and sign text set from the font atlas.

  python3 tools/assets2/qa_section6_2d.py <out_dir>
"""
import json
import os
import sys

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
COL = {"white": (255, 255, 255), "red": (255, 50, 40), "green": (40, 230, 80), "amber": (255, 180, 0),
       "yellow": (255, 230, 0), "blue": (60, 120, 255)}
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


def lights_sheet(out):
    d = os.path.join(ROOT, "data", "approach_lights")
    idx = json.load(open(os.path.join(d, "index.json")))
    names = [s["file"] if isinstance(s, dict) else s for s in idx.get("systems", idx.get("files", []))]
    if not names:
        names = sorted(f for f in os.listdir(d) if f.endswith(".json") and f != "index.json")
    W, rowh = 2400, 260
    img = Image.new("RGB", (W, 60 + rowh * len(names)), (14, 16, 20))
    dr = ImageDraw.Draw(img)
    f = ImageFont.truetype(FONT, 20)
    dr.text((10, 14), "Approach-light layouts, plan view; threshold = grey line, runway (45 m reference width) shaded at right; lateral scale exaggerated per row to fit", fill=(230, 230, 230), font=f)
    for r, n in enumerate(names):
        js = json.load(open(os.path.join(d, n if n.endswith(".json") else n + ".json")))
        y0 = 60 + r * rowh
        cy = y0 + rowh // 2
        xs = [l["x_m"] for l in js["lights"]]
        minx, maxx = min(xs), max(max(xs), 0.0)
        sc = (W - 80) / max(1.0, maxx - minx + 60)
        thr_x = W - 30 - (maxx + 20) * sc
        lat = min(sc * 1.5, 0.36 * rowh / max(1.0, max(abs(l["y_m"]) for l in js["lights"])))
        dr.rectangle((thr_x, cy - 22.5 * lat, W, cy + 22.5 * lat), fill=(34, 36, 42))
        dr.line((thr_x, y0 + 30, thr_x, y0 + rowh - 10), fill=(90, 90, 100))
        unv = 0
        for l in js["lights"]:
            px = thr_x + l["x_m"] * sc
            py = cy - l["y_m"] * lat
            c = COL.get(l["colour"], (200, 0, 200))
            rr = 3 if l.get("type", "").startswith("steady") else 4
            if not l.get("verified", True):
                unv += 1
                dr.ellipse((px - rr - 2, py - rr - 2, px + rr + 2, py + rr + 2), outline=(200, 0, 200))
            dr.ellipse((px - rr, py - rr, px + rr, py + rr), fill=c)
        dr.text((10, y0 + 6), "%s  (%d lights, %d unverified ringed magenta, extent %.0f m)" % (js.get("system", n), len(js["lights"]), unv, -minx),
                fill=(220, 220, 220), font=f)
    p = os.path.join(out, "approach_lights_plan.png")
    img.save(p, optimize=True)
    print("wrote", p)


def sign_sheet(out):
    kit = os.path.join(ROOT, "assets", "kit", "atlas")
    meta = json.load(open(os.path.join(kit, "sign_font.json")))
    atlas = Image.open(os.path.join(kit, "sign_font.png")).convert("RGB")
    samples = [("location", "B"), ("mandatory", "09-27"), ("direction", "\u2190 A3"), ("mandatory", "ILS CAT II"),
               ("direction", "C \u2197"), ("location", "K1"), ("direction", "\u2191 TWR")]
    img = Image.new("RGB", (1600, 140 + 190 * len(samples)), (60, 64, 70))
    dr = ImageDraw.Draw(img)
    dr.text((12, 12), "Sign text set from sign_font.png using sign_font.json metrics (QA)", fill=(240, 240, 240), font=ImageFont.truetype(FONT, 22))
    y = 60
    for scheme, text in samples:
        g = meta["schemes"][scheme]["glyphs"]
        x = 20
        for ch in text:
            gl = g.get(ch)
            if gl is None:
                print("missing glyph", scheme, repr(ch))
                continue
            img.paste(atlas.crop((gl["x"], gl["y"], gl["x"] + gl["w"], gl["y"] + gl["h"])), (x, y))
            x += gl["advance"]
        dr.text((x + 20, y + 60), scheme, fill=(230, 230, 230), font=ImageFont.truetype(FONT, 18))
        y += 190
    p = os.path.join(out, "sign_font_text.png")
    img.save(p, optimize=True)
    print("wrote", p)


if __name__ == "__main__":
    o = sys.argv[1]
    os.makedirs(o, exist_ok=True)
    lights_sheet(o)
    sign_sheet(o)
