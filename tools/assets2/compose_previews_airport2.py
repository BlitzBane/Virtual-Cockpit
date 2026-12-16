"""Composite the Blender tiles into QA sheets (Pillow).

  python3 tools/assets2/compose_previews_airport2.py <tiles_dir> <out_dir> [--repo-copy]
Writes <out_dir>/airport2_sheet.png (2048 x 4096, full size) and, with --repo-copy,
assets/kit/previews/airport2_sheet.png (1024 x 2048) for the repo.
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
    assets = [a for a in man["assets"] if a["category"] == "airport2"]
    W, H = 2048, 4096
    sheet = Image.new("RGB", (W, H), (22, 24, 28))
    d = ImageDraw.Draw(sheet)
    f = ImageFont.truetype(FONT, 22)
    fs = ImageFont.truetype(FONT, 17)
    d.text((16, 10), "Virtual Cockpit assets2 - section 6 airport extras (QA sheet; back faces render magenta)", fill=(235, 235, 235), font=f)
    jb = Image.open(os.path.join(tiles, "jet_bridge_assembled.png")).resize((1008, 1008))
    jbn = Image.open(os.path.join(tiles, "jet_bridge_assembled_night.png")).resize((1008, 1008))
    sheet.paste(jb, (12, 44))
    sheet.paste(jbn, (1028, 44))
    d.text((24, 1056), "jet bridge 2 assembled from parts via manifest attach points (day / night atlas)", fill=(220, 220, 220), font=fs)
    cols, tw, th = 5, 400, 430
    x0, y0 = 24, 1090
    for i, a in enumerate(assets):
        cx, cy = x0 + (i % cols) * (tw + 4), y0 + (i // cols) * (th + 4)
        t0 = Image.open(os.path.join(tiles, "%s_lod0.png" % a["id"])).resize((tw, tw))
        t1 = Image.open(os.path.join(tiles, "%s_lod1.png" % a["id"])).resize((130, 130))
        sheet.paste(t0, (cx, cy))
        sheet.paste(t1, (cx + tw - 134, cy + 4))
        d.rectangle((cx + tw - 135, cy + 3, cx + tw - 3, cy + 135), outline=(240, 200, 40))
        d.text((cx + 4, cy + tw + 2), "%s  %d/%d tris" % (a["id"], a["tris_lod0"], a["tris_lod1"]), fill=(230, 230, 230), font=fs)
    ny = y0 + ((len(assets) + cols - 1) // cols) * (th + 4) + 10
    d.text((24, ny), "night atlas (emission) check:", fill=(220, 220, 220), font=fs)
    nts = sorted(p for p in os.listdir(tiles) if p.endswith("_lod0_night.png"))
    for i, p in enumerate(nts):
        t = Image.open(os.path.join(tiles, p)).resize((320, 320))
        sheet.paste(t, (24 + i * 334, ny + 26))
        d.text((24 + i * 334, ny + 350), p.replace("_lod0_night.png", ""), fill=(200, 200, 200), font=fs)
    os.makedirs(out, exist_ok=True)
    full = os.path.join(out, "airport2_sheet.png")
    sheet.save(full, optimize=True)
    print("wrote", full, os.path.getsize(full))
    if repo_copy:
        p = os.path.join(KIT, "previews", "airport2_sheet.png")
        sheet.resize((1024, 2048), Image.LANCZOS).save(p, optimize=True)
        print("wrote", p, os.path.getsize(p))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], "--repo-copy" in sys.argv)
