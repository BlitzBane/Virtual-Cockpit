"""Shrink premultiplied RGBA PNGs: pngquant (free, GPL) to an 8-bit palette with a full alpha table, then clamp every
palette entry to rgb <= alpha so the file stays valid premultiplied data (pngquant gives fully transparent entries
arbitrary colours). Falls back to leaving the truecolour file when pngquant is missing.
"""
import os
import shutil
import subprocess

from PIL import Image


def quantize_premultiplied(path, quality="85-98"):
    exe = shutil.which("pngquant")
    if not exe:
        print("pngquant not found; kept truecolour", path)
        return False
    tmp = path + ".q.png"
    subprocess.run([exe, "--quality=" + quality, "--speed", "1", "--strip", "--force", "-o", tmp, path], check=True)
    im = Image.open(tmp)
    im.load()
    pal = list(im.getpalette())
    n = len(pal) // 3
    tr = im.info.get("transparency")
    if isinstance(tr, bytes):
        al = list(tr) + [255] * (n - len(tr))
    elif tr is None:
        al = [255] * n
    else:
        al = [255] * n
        al[tr] = 0
    for i in range(n):
        for c in range(3):
            pal[3 * i + c] = min(pal[3 * i + c], al[i])
    im.putpalette(pal)
    im.save(path, optimize=True, transparency=bytes(al))
    os.remove(tmp)
    return True
