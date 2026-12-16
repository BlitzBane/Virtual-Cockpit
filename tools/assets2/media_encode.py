"""Section 7 promo video encoder: square Blender frames -> 1920x1080 and 1080x1920 H.264 MP4 (CC0).

Inputs: frames from tools/assets2/media_promo.py (s1_airport ... s5_city, square JPEGs) and the WAV from
tools/assets2/media_music.py. Crops the centre of each square frame per orientation, cross-fades the five shots
(0.5 s), overlays the title, scene captions and end card (drawn here with Pillow in the brand palette) and muxes
the soundtrack as AAC.

Run: python3 tools/assets2/media_encode.py FRAMES_DIR MUSIC.wav OUT_DIR
"""
import os
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFilter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import media_images as MI  # noqa: E402

FPS = 24
SHOTS = [("s1_airport", 156), ("s2_taxi", 132), ("s3_takeoff", 156), ("s4_clouds", 156), ("s5_city", 168)]
XF = 0.5
CAPTIONS = [("TAXI", 6.6, 10.6), ("TAKE-OFF", 11.6, 16.3), ("CLIMB", 17.6, 22.3), ("CRUISE", 23.6, 26.0)]
TITLE = (0.7, 5.6)
END = (26.3, 30.0)


def offsets():
    out, t = [], 0.0
    for _, n in SHOTS[:-1]:
        t += n / FPS - XF
        out.append(t)
    return out


def spaced(d, xy, text, f, fill, track):
    x, y = xy
    for ch in text:
        d.text((x, y), ch, font=f, fill=fill)
        x += d.textlength(ch, font=f) + track
    return x


def text_w(d, text, f, track):
    return sum(d.textlength(c, font=f) for c in text) + track * (len(text) - 1)


def overlays(W, H, out):
    os.makedirs(out, exist_ok=True)
    u = min(W, H) / 1080.0
    files = {}
    # title card: centred wordmark in the upper part with a soft dark backing
    im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sh = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ty = int(H * (0.20 if H > W else 0.30))
    ImageDraw.Draw(sh).rectangle([0, ty - 60 * u, W, ty + 230 * u], fill=(0, 0, 0, 120))
    im.alpha_composite(sh.filter(ImageFilter.GaussianBlur(50 * u)))
    d = ImageDraw.Draw(im)
    fl = MI.font(MI.F_HEAD_L, int(110 * u))
    fh = MI.font(MI.F_HEAD, int(110 * u))
    fb = MI.font(MI.F_BODY, int(34 * u), 450)
    tr = 6 * u
    w1 = text_w(d, "VIRTUAL ", fl, tr) + text_w(d, "COCKPIT", fh, tr)
    x = (W - w1) / 2
    x = spaced(d, (x, ty), "VIRTUAL ", fl, MI.WHITE, tr)
    spaced(d, (x, ty), "COCKPIT", fh, MI.WHITE, tr)
    d.rectangle([W / 2 - 70 * u, ty + 140 * u, W / 2 + 70 * u, ty + 146 * u], fill=MI.MAGENTA)
    tag = "Glass-cockpit flight display"
    d.text(((W - d.textlength(tag, font=fb)) / 2, ty + 166 * u), tag, font=fb, fill=MI.CYAN)
    files["title"] = os.path.join(out, "title.png")
    im.save(files["title"])
    # captions: lower left, magenta bar + cyan letter-spaced label
    fc = MI.font(MI.F_HEAD, int(54 * u))
    for name, _, _ in CAPTIONS:
        im = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        d = ImageDraw.Draw(im)
        x0 = 80 * u
        y0 = H - (300 if H > W else 150) * u
        sh = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        ImageDraw.Draw(sh).rectangle([0, y0 - 30 * u, x0 + text_w(d, name, fc, 8 * u) + 80 * u, y0 + 90 * u], fill=(0, 0, 0, 110))
        im.alpha_composite(sh.filter(ImageFilter.GaussianBlur(30 * u)))
        d = ImageDraw.Draw(im)
        d.rectangle([x0, y0 + 8 * u, x0 + 7 * u, y0 + 62 * u], fill=MI.MAGENTA)
        spaced(d, (x0 + 26 * u, y0), name, fc, MI.CYAN, 8 * u)
        key = "cap_" + name.lower().replace("-", "")
        files[key] = os.path.join(out, key + ".png")
        im.save(files[key])
    # end card: darkened frame, motif, wordmark, tagline
    im = Image.new("RGBA", (W, H), (2, 4, 8, 170))
    R = int(150 * u)
    cy = int(H * (0.40 if H > W else 0.36))
    im.alpha_composite(MI.motif((W, H), R, cx=W / 2, cy=cy, bank_deg=-8.0, pitch_px=5 * u))
    d = ImageDraw.Draw(im)
    ty = cy + R + 70 * u
    w1 = text_w(d, "VIRTUAL ", fl, tr) + text_w(d, "COCKPIT", fh, tr)
    x = spaced(d, ((W - w1) / 2, ty), "VIRTUAL ", fl, MI.WHITE, tr)
    spaced(d, (x, ty), "COCKPIT", fh, MI.WHITE, tr)
    d.rectangle([W / 2 - 70 * u, ty + 140 * u, W / 2 + 70 * u, ty + 146 * u], fill=MI.MAGENTA)
    d.text(((W - d.textlength(tag, font=fb)) / 2, ty + 166 * u), tag, font=fb, fill=MI.CYAN)
    files["end"] = os.path.join(out, "end.png")
    im.save(files["end"])
    return files


SKY_GRAD_SHOTS = ("s1_airport", "s2_taxi", "s3_takeoff", "s4_clouds")


def sky_grad(S, path):
    """Dusk graduated filter for the sunset shots: violet-blue at the top fading out by 46 % of the height.
    The render's mist pass also tints the world background, which flattened the sky; this restores a gradient."""
    import numpy as np
    y = np.arange(S) / S
    a = np.clip(1 - y / 0.46, 0, 1) ** 1.5 * 0.72
    g = np.zeros((S, S, 4), np.uint8)
    g[..., 0], g[..., 1], g[..., 2] = 40, 32, 82
    g[..., 3] = (a[:, None] * 255).astype(np.uint8)
    Image.fromarray(g, "RGBA").save(path)
    return path


def encode(frames, music, out_dir, W, H):
    S = 1600
    tag = "%dx%d" % (W, H)
    ov = overlays(W, H, os.path.join(out_dir, "overlays_" + tag))
    cw, ch = (S, S * 9 // 16) if W > H else (S * 9 // 16, S)
    args = ["ffmpeg", "-y", "-v", "error"]
    for name, n in SHOTS:
        args += ["-framerate", str(FPS), "-start_number", "1", "-i", os.path.join(frames, name + "_%04d.jpg")]
    order = ["title"] + ["cap_" + c[0].lower().replace("-", "") for c in CAPTIONS] + ["end"]
    for k in order:
        args += ["-loop", "1", "-framerate", str(FPS), "-t", "30", "-i", ov[k]]
    gi = len(SHOTS) + len(order)
    args += ["-loop", "1", "-framerate", str(FPS), "-t", "30", "-i", sky_grad(S, os.path.join(out_dir, "sky_grad_%d.png" % S))]
    args += ["-i", music]
    gsplit = [i for i, (nm, _) in enumerate(SHOTS) if nm in SKY_GRAD_SHOTS]
    fg = ["[%d:v]format=rgba,split=%d%s" % (gi, len(gsplit), "".join("[g%d]" % i for i in gsplit))]
    for i, (name, n) in enumerate(SHOTS):
        src = "[%d:v]" % i
        if i in gsplit:
            fg.append("[%d:v][g%d]overlay=0:0:shortest=1[s%d]" % (i, i, i))
            src = "[s%d]" % i
        fg.append(src + "crop=%d:%d:%d:%d,scale=%d:%d:flags=lanczos,setsar=1,format=yuv420p,trim=end_frame=%d,setpts=PTS-STARTPTS,fps=%d[v%d]"
                  % (cw, ch, (S - cw) // 2, (S - ch) // 2, W, H, n, FPS, i))
    cur = "v0"
    for i, off in enumerate(offsets(), 1):
        fg.append("[%s][v%d]xfade=transition=fade:duration=%.3f:offset=%.3f[x%d]" % (cur, i, XF, off, i))
        cur = "x%d" % i
    times = [TITLE] + [(c[1], c[2]) for c in CAPTIONS] + [END]
    for j, (k, (a, b)) in enumerate(zip(order, times)):
        idx = len(SHOTS) + j
        fo = min(0.5, (b - a) / 3)
        fade_out = "" if k == "end" else ",fade=t=out:st=%.2f:d=%.2f:alpha=1" % (b - fo, fo)
        fg.append("[%d:v]format=rgba,fade=t=in:st=%.2f:d=%.2f:alpha=1%s[o%d]" % (idx, a, fo, fade_out, j))
        fg.append("[%s][o%d]overlay=0:0:enable='between(t,%.2f,%.2f)':shortest=1[y%d]" % (cur, j, a, b, j))
        cur = "y%d" % j
    fg.append("[%s]fade=t=in:st=0:d=0.6,fade=t=out:st=29.5:d=0.5,format=yuv420p[vout]" % cur)
    out = os.path.join(out_dir, "vc_promo_%s.mp4" % tag)
    args += ["-filter_complex", ";".join(fg), "-map", "[vout]", "-map", "%d:a" % (gi + 1),
             "-t", "30", "-r", str(FPS), "-c:v", "libx264", "-preset", "slow", "-crf", "20", "-maxrate", "4500k",
             "-bufsize", "9000k", "-profile:v", "high", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
             "-movflags", "+faststart", out]
    subprocess.run(args, check=True)
    return out


def main():
    frames, music, out_dir = sys.argv[1:4]
    which = sys.argv[4:] or ["h", "v"]
    for w in which:
        W, H = (1920, 1080) if w == "h" else (1080, 1920)
        print("wrote", encode(frames, music, out_dir, W, H))


if __name__ == "__main__":
    main()
