"""Composite the section 3 Blender tiles into the landmark QA sheet (Pillow).

  python3 tools/assets2/compose_previews_landmark.py <tiles_dir> <out_dir> [--repo-copy]
Writes <out_dir>/landmark_sheet.png (2048 x 4096) and, with --repo-copy, assets/kit/previews/landmark_sheet.png (1024 x 2048).
"""
import json
import os
import sys

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KIT = os.path.join(ROOT, "assets", "kit")
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


def main(tiles, out, repo_copy):
    man = json.load(open(os.path.join(KIT, "manifest.json")))
    assets = [a for a in man["assets"] if a["category"] == "landmark"]
    W, H = 2048, 4096
    sheet = Image.new("RGB", (W, H), (22, 24, 28))
    d = ImageDraw.Draw(sheet)
    f = ImageFont.truetype(FONT, 22)
    fs = ImageFont.truetype(FONT, 16)
    T = lambda n, s: Image.open(os.path.join(tiles, n)).convert("RGB").resize((s, s), Image.LANCZOS)
    d.text((16, 8), "Virtual Cockpit assets2 - section 3 landmark kit (QA sheet; back faces render magenta)", fill=(235, 235, 235), font=f)
    cols, tw = 5, 400
    x0, y0 = 24, 40
    for i, a in enumerate(assets):
        cx, cy = x0 + (i % cols) * (tw + 4), y0 + (i // cols) * (tw + 26)
        sheet.paste(T("%s_lod0.png" % a["id"], tw), (cx, cy))
        sheet.paste(T("%s_lod1.png" % a["id"], 120), (cx + tw - 124, cy + 4))
        d.rectangle((cx + tw - 125, cy + 3, cx + tw - 3, cy + 125), outline=(240, 200, 40))
        d.text((cx + 4, cy + tw + 2), "%s  %d/%d" % (a["id"], a["tris_lod0"], a["tris_lod1"]), fill=(230, 230, 230), font=fs)
    y = y0 + ((len(assets) + cols - 1) // cols) * (tw + 26) + 6
    d.text((24, y), "Tiling: 3 copies end to end (next_segment_origin) + close-up on a joint", fill=(220, 220, 220), font=fs)
    y += 22
    for i, t in enumerate(("bridge_cable_stay_span", "bridge_truss_span", "dam_wall_segment")):
        cx = 24 + i * 672
        sheet.paste(T("tiling_%s.png" % t, 420), (cx, y))
        sheet.paste(T("tiling_%s_joint.png" % t, 240), (cx + 424, y))
        d.text((cx, y + 422), t, fill=(200, 200, 200), font=fs)
    y += 446
    d.text((24, y), "Assemblies via attach points (crane boom working 0 deg + stowed 80 deg; turbine rotor) and night atlas checks", fill=(220, 220, 220), font=fs)
    y += 22
    row = ["assembly_crane.png", "assembly_crane_night.png", "assembly_turbine.png", "tiling_bridge_cable_stay_span_night.png"]
    for i, n in enumerate(row):
        sheet.paste(T(n, 496), (24 + i * 502, y))
        d.text((24 + i * 502, y + 498), n.replace(".png", ""), fill=(200, 200, 200), font=fs)
    y += 522
    nts = sorted(p for p in os.listdir(tiles) if p.endswith("_lod0_night.png"))
    for i, n in enumerate(nts):
        sheet.paste(T(n, 326), (24 + i * 334, y))
        d.text((24 + i * 334, y + 328), n.replace("_lod0_night.png", " night"), fill=(200, 200, 200), font=fs)
    y += 352
    sheet = sheet.crop((0, 0, W, min(H, y + 10))) if y + 10 < H else sheet
    full = Image.new("RGB", (W, H), (22, 24, 28))
    full.paste(sheet, (0, 0))
    os.makedirs(out, exist_ok=True)
    p = os.path.join(out, "landmark_sheet.png")
    full.save(p, optimize=True)
    print("wrote", p, os.path.getsize(p), "content height", y)
    if repo_copy:
        q = os.path.join(KIT, "previews", "landmark_sheet.png")
        full.resize((1024, 2048), Image.LANCZOS).save(q, optimize=True)
        print("wrote", q, os.path.getsize(q))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], "--repo-copy" in sys.argv)
