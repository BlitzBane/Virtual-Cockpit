#!/usr/bin/env python3
"""assets2 validator: checks the WHOLE tree (assets/, media/, data/) against the assets2 spec.

  python3 tools/assets2/validate.py            # human report on stdout, exit 1 on any failure
  python3 tools/assets2/validate.py --report   # also write tools/assets2/validate-report.txt

Checks
  * every .glb under assets/: glTF 2.0 binary; exactly 1 scene/node (identity), 1 mesh, 1 TRIANGLES primitive;
    attributes exactly POSITION/NORMAL/TEXCOORD_0, float32, not normalized; indices UNSIGNED_SHORT and in range;
    <= 65535 vertices; POSITION min/max present and correct; finite values; unit normals; no extensions
    (used/required or on any object), animations, skins, morph targets, cameras, lights, embedded or data: images;
    image uri resolves to ../atlas/*.png on disk; tri budgets by manifest budget_class (structure 1500, prop 300,
    tree 300, legacy 1500 with a warning; LOD1 <= 25 % of LOD0); bounds vs manifest footprint_m/height_m; ground-anchored LOD0: min y = 0 and
    footprint centre on the origin; every LOD0 min y within 0.05 m of 0 (the app's GlbTest); Y-up sanity.
  * every .png: decodes; 8-bit RGB/RGBA/L; power-of-two size under assets/ (media/ uses its spec sizes);
    atlas files 2048x2048; night atlas matches its day atlas size; px-rect atlas JSONs: rects in bounds, >= 4 px
    padding to the edge and >= 8 px between rects; glyph JSON rects in bounds.
  * every .json / .geojson parses; .json.gz / .geojson.gz under 20 MB decompress and parse; .csv rows rectangular.
  * data/approach_lights/*.json: schema fields per light.
  * assets/terrain/ (section 5): expected files present; 1024x1024 RGB; seamlessness by 2x2 tiling (wrap vs interior
    neighbour-difference ratio <= 3.0 on both axes); albedos neutral grey and mid-grey-ish; normal maps mostly +Z,
    unit length, not flat, and OpenGL Y+ / +X orientation checked against the albedo as a height cue, plus a
    synthetic-dome test of the convention; terrain_classes.json covers the 11 ESA WorldCover 2021 codes with the
    PUM V2.0 Table 3 names, valid tints, tile sizes and existing texture files.
  * assets/kit/manifest.json: version 2; required fields per asset; tris/bytes match the files; referenced files
    exist; no orphan .glb; parts reference existing ids; ids/file names lowercase a-z0-9_.
  * media/ (section 7): icon foreground RGBA with every non-transparent pixel inside the central 264 px circle and
    transparent corners; icon background fully opaque; each media/frames/*.png has a sibling .json whose outer_px
    equals the PNG size, screen_rect_px lies inside the image and matches screen_px, the screen area is fully
    transparent (alpha 0) and the 2 px ring just outside it is opaque; the three spec screens (1080x2400,
    2256x2504, 1080x2520) are all present; media/promo/*.json video index entries have name, url, bytes and a
    64-hex sha256.
  * size caps per section, assets/+media/ <= 60 MB, no file > 50 MB, no Git LFS.
Robust to directories that do not exist yet (they are reported as 'absent', not failed).

CC0 1.0 - original work for Virtual Cockpit.
"""
import csv
import gzip
import io
import json
import math
import os
import re
import struct
import sys
from array import array

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KIT = os.path.join(ROOT, "assets", "kit")
MANIFEST = os.path.join(KIT, "manifest.json")
REPORT = os.path.join(ROOT, "tools", "assets2", "validate-report.txt")
MB = 1000 * 1000

BUDGET = {"structure": 1500, "legacy": 1500, "roof": 1500, "prop": 300, "tree": 300}
LOD1_FRACTION = 0.25
TOL = 0.005          # metres, centring / min-y
BOUNDS_TOL = 0.011   # metres, manifest footprint/height are rounded to 0.01

# section -> (cap bytes, list of path prefixes relative to repo root, or callables)
SECTIONS = [
    ("section 6 airport extras", 12 * MB, ["assets/kit/airport2/", "assets/kit/atlas/airport2", "assets/kit/atlas/sign_font",
                                           "data/approach_lights/", "assets/kit/previews/airport2"]),
    ("section 4 sky", 12 * MB, ["assets/sky/"]),
    ("section 5 terrain", 20 * MB, ["assets/terrain/"]),
    ("section 3 landmark", 12 * MB, ["assets/kit/landmark/", "assets/kit/atlas/landmark", "assets/kit/previews/landmark"]),
    ("section 7 media", 12 * MB, ["media/"]),
    ("section 9 night lights", 40 * MB, ["assets/night/"]),
    ("grok/assets base kit (pre-assets2)", 8 * MB, ["assets/kit/airport/", "assets/kit/airside/", "assets/kit/city/", "assets/kit/nature/",
                                                    "assets/kit/atlas/airport.", "assets/kit/atlas/airport_night", "assets/kit/atlas/airside",
                                                    "assets/kit/atlas/city", "assets/kit/atlas/nature", "assets/kit/previews/airport_",
                                                    "assets/kit/previews/airside_", "assets/kit/previews/city_", "assets/kit/previews/nature_"]),
]
# PNG size rules (first match wins): (regex on repo-relative path, allowed sizes or None for power-of-two, modes)
PNG_RULES = [
    (r"^assets/kit/atlas/[a-z0-9_]+\.png$", [(2048, 2048)], ("RGB", "RGBA")),
    (r"^assets/sky/clouds/.*\.png$", [(2048, 2048)], ("RGBA", "P")),
    (r"^assets/sky/(sun|moon)\.png$", [(512, 512)], ("RGBA", "P")),
    (r"^assets/sky/moon_phases\.png$", [(4096, 512), (2048, 256)], ("RGBA", "P")),
    (r"^assets/sky/stars_equirect\.png$", [(4096, 2048)], ("RGB",)),
    (r"^assets/terrain/.*\.png$", [(1024, 1024)], ("RGB", "L")),
    (r"^assets/night/.*\.png$", [(1024, 1024)], ("L",)),
    (r"^media/icon/.*(foreground|background).*\.png$", [(432, 432)], ("RGB", "RGBA")),
    (r"^media/icon/.*play.*\.png$", [(512, 512)], ("RGB", "RGBA")),
    (r"^media/.*feature.*\.png$", [(1024, 500)], ("RGB", "RGBA")),
    (r"^media/frames/.*\.png$", "any", ("RGBA",)),  # frame may exceed the screen; screen checked via its JSON
    (r"^media/.*\.png$", "any", ("RGB", "RGBA", "L")),
    (r"^assets/.*\.png$", None, ("RGB", "RGBA", "L")),
]
NAME_RE = re.compile(r"^[a-z0-9_]+$")
NAME_STRICT_PREFIXES = ("assets/kit/", "assets/sky/", "assets/terrain/", "media/", "data/approach_lights/")


class Report:
    def __init__(self):
        self.lines, self.fail, self.checks, self.warn = [], 0, 0, 0

    def ok(self, msg):
        self.checks += 1

    def bad(self, msg):
        self.checks += 1
        self.fail += 1
        self.lines.append("FAIL  " + msg)

    def warning(self, msg):
        self.warn += 1
        self.lines.append("WARN  " + msg)

    def info(self, msg):
        self.lines.append("      " + msg)

    def check(self, cond, msg):
        (self.ok if cond else self.bad)(msg)
        return cond


def rel(p):
    return os.path.relpath(p, ROOT).replace(os.sep, "/")


def walk(sub):
    base = os.path.join(ROOT, sub)
    out = []
    if not os.path.isdir(base):
        return out
    for d, dirs, files in os.walk(base):
        dirs[:] = sorted(x for x in dirs if not x.startswith("."))
        for f in sorted(files):
            out.append(os.path.join(d, f))
    return out


# ------------------------------------------------------------------ GLB
def read_glb(path):
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 20:
        raise ValueError("too short")
    magic, ver, length = struct.unpack_from("<4sII", data, 0)
    if magic != b"glTF" or ver != 2 or length != len(data):
        raise ValueError("not a glTF 2.0 binary (magic=%r version=%d length=%d/%d)" % (magic, ver, length, len(data)))
    off, gltf, binc, chunks = 12, None, b"", []
    while off < length:
        clen, ctype = struct.unpack_from("<I4s", data, off)
        off += 8
        chunks.append(ctype)
        if ctype == b"JSON":
            gltf = json.loads(data[off:off + clen].decode("utf-8"))
        elif ctype == b"BIN\x00":
            binc = data[off:off + clen]
        off += clen
    if gltf is None or (chunks and chunks[0] != b"JSON"):
        raise ValueError("first chunk is not JSON")
    return gltf, binc, len(data)


def _accessor(gltf, binc, idx, fmt_count):
    acc = gltf["accessors"][idx]
    bv = gltf["bufferViews"][acc["bufferView"]]
    comp = {5126: ("f", 4), 5123: ("H", 2), 5125: ("I", 4), 5121: ("B", 1)}[acc["componentType"]]
    n = acc["count"] * fmt_count
    stride = bv.get("byteStride", 0)
    start = bv.get("byteOffset", 0) + acc.get("byteOffset", 0)
    if stride and stride != comp[1] * fmt_count:
        raise ValueError("interleaved/strided buffer views are not allowed")
    end = start + n * comp[1]
    if end > bv.get("byteOffset", 0) + bv["byteLength"] or end > len(binc):
        raise ValueError("accessor %d overruns its buffer view" % idx)
    arr = array(comp[0])
    arr.frombytes(bytes(binc[start:end]))
    if sys.byteorder != "little":
        arr.byteswap()
    return acc, arr


def glb_stats(path):
    """Strict-profile parse. Returns dict(stats) and list of problems (strings)."""
    probs = []
    gltf, binc, nbytes = read_glb(path)
    st = {"bytes": nbytes}
    if gltf.get("asset", {}).get("version") != "2.0":
        probs.append("asset.version is not 2.0")
    for key in ("extensionsUsed", "extensionsRequired", "animations", "skins", "cameras"):
        if gltf.get(key):
            probs.append("has %s" % key)

    def scan_ext(o, where):
        if isinstance(o, dict):
            if "extensions" in o and o["extensions"]:
                probs.append("extensions on %s" % where)
            for k, v in o.items():
                scan_ext(v, where + "." + k)
        elif isinstance(o, list):
            for i, v in enumerate(o):
                scan_ext(v, "%s[%d]" % (where, i))
    scan_ext(gltf, "root")
    nodes, meshes = gltf.get("nodes", []), gltf.get("meshes", [])
    if len(meshes) != 1:
        probs.append("%d meshes (need exactly 1)" % len(meshes))
    if len(nodes) != 1:
        probs.append("%d nodes (need exactly 1)" % len(nodes))
    for n in nodes:
        if any(k in n for k in ("matrix", "translation", "rotation", "scale")):
            ident = n.get("matrix") in (None, [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]) and \
                n.get("translation", [0, 0, 0]) == [0, 0, 0] and n.get("rotation", [0, 0, 0, 1]) == [0, 0, 0, 1] and \
                n.get("scale", [1, 1, 1]) == [1, 1, 1]
            if not ident:
                probs.append("node transform is not identity")
        if "children" in n or "camera" in n or "skin" in n or "weights" in n:
            probs.append("node has children/camera/skin/weights")
    if not meshes:
        return st, probs
    prims = meshes[0].get("primitives", [])
    if len(prims) != 1:
        probs.append("%d primitives (need exactly 1)" % len(prims))
        return st, probs
    if "weights" in meshes[0]:
        probs.append("mesh has morph weights")
    p = prims[0]
    if p.get("mode", 4) != 4:
        probs.append("primitive mode %s is not TRIANGLES" % p.get("mode"))
    if p.get("targets"):
        probs.append("morph targets present")
    attrs = p.get("attributes", {})
    if sorted(attrs) != ["NORMAL", "POSITION", "TEXCOORD_0"]:
        probs.append("attributes %s (need exactly POSITION, NORMAL, TEXCOORD_0)" % sorted(attrs))
        return st, probs
    want = {"POSITION": ("VEC3", 3), "NORMAL": ("VEC3", 3), "TEXCOORD_0": ("VEC2", 2)}
    data = {}
    for k, (typ, nc) in want.items():
        acc = gltf["accessors"][attrs[k]]
        if acc.get("componentType") != 5126 or acc.get("type") != typ or acc.get("normalized"):
            probs.append("%s is not float32 %s" % (k, typ))
            return st, probs
        if "sparse" in acc:
            probs.append("%s uses a sparse accessor" % k)
        data[k] = _accessor(gltf, binc, attrs[k], nc)[1]
    if "indices" not in p:
        probs.append("no index buffer")
        return st, probs
    iacc = gltf["accessors"][p["indices"]]
    if iacc.get("componentType") != 5123 or iacc.get("type") != "SCALAR":
        probs.append("indices are not UNSIGNED_SHORT SCALAR")
        return st, probs
    idx = _accessor(gltf, binc, p["indices"], 1)[1]
    P, N, T = data["POSITION"], data["NORMAL"], data["TEXCOORD_0"]
    nv = len(P) // 3
    st["verts"] = nv
    if nv > 65535:
        probs.append("%d vertices > 65535" % nv)
    if len(idx) % 3:
        probs.append("index count not a multiple of 3")
    if idx and max(idx) >= nv:
        probs.append("index out of range")
    st["tris"] = len(idx) // 3
    if any(not math.isfinite(v) for v in P) or any(not math.isfinite(v) for v in N) or any(not math.isfinite(v) for v in T):
        probs.append("non-finite vertex data")
        return st, probs
    xs, ys, zs = P[0::3], P[1::3], P[2::3]
    mn, mx = [min(xs), min(ys), min(zs)], [max(xs), max(ys), max(zs)]
    st["min"], st["max"] = mn, mx
    pacc = gltf["accessors"][attrs["POSITION"]]
    if "min" not in pacc or "max" not in pacc:
        probs.append("POSITION accessor lacks min/max")
    elif any(abs(a - b) > 1e-4 for a, b in zip(pacc["min"] + pacc["max"], mn + mx)):
        probs.append("POSITION accessor min/max do not match the data")
    badn = 0
    for i in range(nv):
        l = math.sqrt(N[3 * i] ** 2 + N[3 * i + 1] ** 2 + N[3 * i + 2] ** 2)
        if abs(l - 1.0) > 0.01:
            badn += 1
    if badn:
        probs.append("%d non-unit normals" % badn)
    # Y-up sanity: area-weighted, upward-facing area must exceed downward-facing area (roofs/tops face +Y)
    up = down = 0.0
    winding_bad = 0
    for t in range(0, len(idx) - 2, 3):
        a, b, c = idx[t], idx[t + 1], idx[t + 2]
        ax, ay, az = P[3 * a:3 * a + 3]
        bx, by, bz = P[3 * b:3 * b + 3]
        cx, cy, cz = P[3 * c:3 * c + 3]
        ux, uy, uz = bx - ax, by - ay, bz - az
        vx, vy, vz = cx - ax, cy - ay, cz - az
        gx, gy, gz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
        area = 0.5 * math.sqrt(gx * gx + gy * gy + gz * gz)
        nx, ny, nz = N[3 * a:3 * a + 3]
        if gx * nx + gy * ny + gz * nz < 0:
            winding_bad += 1
        if area > 0:
            if gy / (2 * area) > 0.5:
                up += area
            elif gy / (2 * area) < -0.5:
                down += area
    st["up_area"], st["down_area"] = up, down
    if winding_bad:
        probs.append("%d triangles wound against their vertex normal" % winding_bad)
    imgs = gltf.get("images", [])
    st["image_uri"] = None
    for im in imgs:
        if "bufferView" in im or str(im.get("uri", "")).startswith("data:"):
            probs.append("embedded image")
        else:
            uri = im.get("uri", "")
            st["image_uri"] = uri
            if not re.match(r"^\.\./atlas/[a-z0-9_]+\.png$", uri):
                probs.append("image uri %r is not ../atlas/<category>.png" % uri)
            elif not os.path.isfile(os.path.normpath(os.path.join(os.path.dirname(path), uri))):
                probs.append("image %s does not exist on disk" % uri)
    if len(gltf.get("materials", [])) > 1:
        probs.append("more than one material")
    return st, probs


# ------------------------------------------------------------------ PNG
def png_info(path):
    from PIL import Image
    with Image.open(path) as im:
        im.load()
        return im.size, im.mode, im.info.get("bits", 8), im.format


# ------------------------------------------------------------------ checks
def check_manifest(rep, glb_stats_cache):
    if not os.path.isfile(MANIFEST):
        rep.info("assets/kit/manifest.json absent")
        return set()
    try:
        man = json.load(open(MANIFEST, encoding="utf-8"))
    except Exception as e:
        rep.bad("manifest.json does not parse: %s" % e)
        return set()
    rep.check(man.get("version") == 2, "manifest version == 2")
    assets = man.get("assets", [])
    ids = [a.get("id") for a in assets]
    rep.check(len(ids) == len(set(ids)), "manifest ids are unique")
    referenced = set()
    req = ["id", "category", "lod0", "lod1", "atlas", "footprint_m", "height_m", "tris_lod0", "tris_lod1", "bytes",
           "attach_points_m", "parts", "tags", "budget_class"]
    byid = {a.get("id"): a for a in assets}
    for a in assets:
        aid = a.get("id", "?")
        missing = [k for k in req if k not in a]
        if not rep.check(not missing, "%s: required fields present%s" % (aid, (" (missing %s)" % missing) if missing else "")):
            continue
        rep.check(bool(NAME_RE.match(aid)), "%s: id is lowercase a-z0-9_" % aid)
        cls = a["budget_class"]
        if not rep.check(cls in BUDGET, "%s: budget_class %r known" % (aid, cls)):
            continue
        if cls == "legacy":
            rep.warning("%s: grok/assets item kept under the old 1500-tri rule (LOD0 %s tris); an assets2 prop would be capped at 300" % (aid, a.get("tris_lod0")))
        lods = {}
        for lod in ("lod0", "lod1"):
            ref = a[lod]
            path = ref.get("path") if isinstance(ref, dict) else ref
            if not rep.check(isinstance(path, str), "%s: %s path present" % (aid, lod)):
                continue
            full = os.path.join(KIT, path)
            referenced.add(os.path.normpath(full))
            if not rep.check(os.path.isfile(full), "%s: %s file %s exists" % (aid, lod, path)):
                continue
            st = glb_stats_cache.get(os.path.normpath(full))
            if st is None:
                continue
            lods[lod] = st
            rep.check(isinstance(ref, dict) and ref.get("tris") == st.get("tris") and ref.get("bytes") == st.get("bytes"),
                      "%s: %s manifest tris/bytes match the file" % (aid, lod))
        for extra in ("impostor",):
            if isinstance(a.get(extra), dict) and a[extra].get("path"):
                full = os.path.join(KIT, a[extra]["path"])
                referenced.add(os.path.normpath(full))
                rep.check(os.path.isfile(full), "%s: %s file exists" % (aid, extra))
                st = glb_stats_cache.get(os.path.normpath(full))
                if st:
                    rep.check(st["tris"] <= BUDGET["tree"], "%s: impostor %d tris <= %d" % (aid, st["tris"], BUDGET["tree"]))
        atlas = os.path.join(KIT, a["atlas"])
        rep.check(os.path.isfile(atlas), "%s: atlas %s exists" % (aid, a["atlas"]))
        if a.get("night_atlas"):
            rep.check(os.path.isfile(os.path.join(KIT, a["night_atlas"])), "%s: night atlas exists" % aid)
        rep.check(isinstance(a["attach_points_m"], dict) and all(isinstance(v, list) and len(v) == 3 for v in a["attach_points_m"].values()),
                  "%s: attach_points_m is {name:[x,y,z]}" % aid)
        rep.check(isinstance(a["parts"], list) and all(p in byid for p in a["parts"]), "%s: parts reference existing ids" % aid)
        rep.check(isinstance(a["tags"], list) and all(isinstance(t, str) and re.match(r"^[a-z0-9_:]+=[a-z0-9_;:\-]+$", t) for t in a["tags"]),
                  "%s: tags are OSM key=value strings" % aid)
        if a.get("is_part"):
            par = a.get("parent")
            rep.check(par in byid and aid in byid[par].get("parts", []), "%s: part is listed by its parent %s" % (aid, par))
        if "lod0" not in lods:
            continue
        s0 = lods["lod0"]
        cap = BUDGET[cls]
        rep.check(s0["tris"] <= cap, "%s: LOD0 %d tris <= %d (%s)" % (aid, s0["tris"], cap, cls))
        rep.check(a["tris_lod0"] == s0["tris"], "%s: tris_lod0 matches the file" % aid)
        if "lod1" in lods:
            s1 = lods["lod1"]
            rep.check(s1["tris"] <= LOD1_FRACTION * s0["tris"], "%s: LOD1 %d tris <= 25%% of LOD0 (%d)" % (aid, s1["tris"], s0["tris"]))
            rep.check(a["tris_lod1"] == s1["tris"], "%s: tris_lod1 matches the file" % aid)
            rep.check(a["bytes"] == s0["bytes"] + s1["bytes"], "%s: bytes == lod0 + lod1 bytes" % aid)
            rep.check(s1.get("image_uri") == s0.get("image_uri"), "%s: LOD1 samples the same atlas as LOD0" % aid)
            rep.check(s1["min"][1] >= s0["min"][1] - BOUNDS_TOL and s1["max"][1] <= s0["max"][1] + 0.25,
                      "%s: LOD1 stays in the LOD0 frame (y range)" % aid)
        mn, mx = s0["min"], s0["max"]
        fw, fd = mx[0] - mn[0], mx[2] - mn[2]
        h = mx[1] - mn[1]
        fp = a["footprint_m"]
        rep.check(isinstance(fp, list) and len(fp) == 2 and abs(fp[0] - fw) <= BOUNDS_TOL and abs(fp[1] - fd) <= BOUNDS_TOL,
                  "%s: footprint_m %s matches bounds [%.3f, %.3f]" % (aid, fp, fw, fd))
        rep.check(abs(a["height_m"] - h) <= BOUNDS_TOL, "%s: height_m %s matches bounds %.3f" % (aid, a["height_m"], h))
        rep.check(abs(mn[1]) <= 0.05, "%s: LOD0 min y %.4f within 0.05 m of 0 (app GlbTest)" % (aid, mn[1]))
        if a.get("anchor", "ground_center") == "ground_center" and not a.get("is_part"):
            rep.check(abs(mn[1]) <= TOL, "%s: ground-anchored LOD0 min y = 0" % aid)
            rep.check(abs(mn[0] + mx[0]) / 2 <= TOL and abs(mn[2] + mx[2]) / 2 <= TOL, "%s: footprint centre on the origin" % aid)
        else:
            rep.info("%s: %s (pivot at its own origin) - centring check skipped, min y = %.3f" %
                     (aid, "part" if a.get("is_part") else "pivot anchor", mn[1]))
        rep.check(h > 0 and s0["up_area"] > 0 and s0["up_area"] >= 0.5 * s0["down_area"] and mn[1] >= -TOL - 0.05,
                  "%s: Y-up sanity (up-facing area %.2f m2 vs down %.2f m2)" % (aid, s0["up_area"], s0["down_area"]))
        if a.get("tileable_axis"):
            check_tileable(rep, a, os.path.join(KIT, a["lod0"]["path"]))
    return referenced


def check_tileable(rep, a, path):
    """Tileable spans: the LOD0 is exactly segment_length_m long on tileable_axis (centred for ground-anchored models),
    and both end planes carry the same vertex profile, so copies laid end to end meet without a seam or step."""
    aid = a["id"]
    ax = {"+X": 0, "+Z": 2}.get(a["tileable_axis"])
    L = a.get("segment_length_m")
    if not rep.check(ax is not None and isinstance(L, (int, float)) and L > 0,
                     "%s: tileable_axis %r is +X/+Z and segment_length_m given" % (aid, a["tileable_axis"])):
        return
    try:
        gltf, binc, _ = read_glb(path)
        _, pos = _accessor(gltf, binc, gltf["meshes"][0]["primitives"][0]["attributes"]["POSITION"], 3)
    except Exception as e:
        rep.bad("%s: tileable check could not read positions: %s" % (aid, e))
        return
    P = [(pos[i], pos[i + 1], pos[i + 2]) for i in range(0, len(pos), 3)]
    lo, hi = min(p[ax] for p in P), max(p[ax] for p in P)
    centred = a.get("anchor", "ground_center") == "ground_center" and not a.get("is_part")
    rep.check(abs((hi - lo) - L) <= 1e-3 and (not centred or abs(lo + L / 2) <= 1e-3),
              "%s: span %.3f..%.3f on %s equals segment_length_m %.2f%s" % (aid, lo, hi, a["tileable_axis"], L, " (centred)" if centred else ""))
    oth = [k for k in range(3) if k != ax]
    prof = lambda v: sorted({(round(p[oth[0]], 3), round(p[oth[1]], 3)) for p in P if abs(p[ax] - v) <= 1e-3})
    e0, e1 = prof(lo), prof(hi)
    rep.check(bool(e0) and e0 == e1, "%s: both end planes carry the same vertex profile (%d / %d points)" % (aid, len(e0), len(e1)))
    if "next_segment_origin" in a.get("attach_points_m", {}):
        n = a["attach_points_m"]["next_segment_origin"]
        want = [0.0, 0.0, 0.0]
        want[ax] = float(L)
        rep.check(all(abs(n[i] - want[i]) <= 1e-3 for i in range(3)), "%s: next_segment_origin %s == segment_length_m on the axis" % (aid, n))


def check_atlas_json(rep, path, data):
    r = rel(path)
    base = path[:-5] + ".png"
    if isinstance(data, dict) and "regions" in data:
        rep.info("%s: legacy normalised-uv atlas JSON (grok/assets format), padding not re-checked" % r)
        return
    if isinstance(data, dict) and data.get("schema") == "vc.sign_font.v1":
        size = data.get("size_px", [2048, 2048])
        n = 0
        for sname, sc in data.get("schemes", {}).items():
            for ch, g in sc.get("glyphs", {}).items():
                n += 1
                ok = all(k in g for k in ("x", "y", "w", "h", "advance")) and g["x"] >= 0 and g["y"] >= 0 and \
                    g["x"] + g["w"] <= size[0] and g["y"] + g["h"] <= size[1]
                if not ok:
                    rep.bad("%s: glyph %s/%r malformed or out of bounds" % (r, sname, ch))
        rep.check(n > 0, "%s: %d glyph rects in bounds" % (r, n))
        return
    if not os.path.isfile(base):
        rep.bad("%s: no matching atlas PNG" % r)
        return
    from PIL import Image
    W, H = Image.open(base).size
    rects = []
    for name, v in data.items():
        if not (isinstance(v, dict) and all(k in v for k in "xywh")):
            rep.bad("%s: rect %s is not {x,y,w,h}" % (r, name))
            return
        rects.append((name, v["x"], v["y"], v["w"], v["h"]))
    bad = [n for n, x, y, w, h in rects if x < 4 or y < 4 or x + w > W - 4 or y + h > H - 4]
    rep.check(not bad, "%s: %d rects inside the atlas with >= 4 px edge padding%s" % (r, len(rects), (" (bad: %s)" % bad) if bad else ""))
    overlaps = []
    for i in range(len(rects)):
        for j in range(i + 1, len(rects)):
            a, b = rects[i], rects[j]
            if a[1] - 8 < b[1] + b[3] and b[1] - 8 < a[1] + a[3] and a[2] - 8 < b[2] + b[4] and b[2] - 8 < a[2] + a[4]:
                overlaps.append((a[0], b[0]))
    rep.check(not overlaps, "%s: >= 8 px between every pair of rects (4 px padding each)%s" % (r, (" %s" % overlaps[:3]) if overlaps else ""))


def check_approach_lights(rep, path, d):
    r = rel(path)
    if os.path.basename(path) == "index.json":
        ok = all(os.path.isfile(os.path.join(os.path.dirname(path), s["file"])) for s in d.get("systems", []))
        rep.check(ok and len(d.get("systems", [])) > 0, "%s: index lists existing system files" % r)
        return
    req = ("x_m", "y_m", "z_m", "colour", "type", "sequence_index")
    L = d.get("lights", [])
    bad = [i for i, l in enumerate(L) if any(k not in l for k in req) or l["type"] not in ("steady", "flashing", "sequenced")
           or l["colour"] not in ("white", "red", "green", "yellow", "blue")
           or (l["type"] == "sequenced") != isinstance(l["sequence_index"], int)]
    rep.check(len(L) > 0 and not bad, "%s: %d lights with x_m/y_m/z_m/colour/type/sequence_index%s" % (r, len(L), (" (bad %s)" % bad[:5]) if bad else ""))
    rep.check(bool(d.get("sources")) and all(s.get("url") and s.get("section") for s in d["sources"]), "%s: sources cited by section" % r)
    seq = sorted(l["sequence_index"] for l in L if l["type"] == "sequenced")
    rep.check(seq == list(range(len(seq))), "%s: sequence_index runs 0..%d" % (r, len(seq) - 1))
    if not d.get("verified", False):
        rep.info("%s: contains %d unverified item(s) (flagged in the file)" % (r, len(d.get("unverified", []))))


# ------------------------------------------------------------------ section 4 sky
def _rgba(path):
    import numpy as np
    from PIL import Image
    with Image.open(path) as im:
        if im.mode == "P" and "transparency" not in im.info:
            return None
        return np.asarray(im.convert("RGBA")).astype(np.int16)


def _premul_ok(rep, r, a):
    viol = int((a[..., :3].max(axis=-1) > a[..., 3] + 1).sum())
    rep.check(viol == 0, "%s: premultiplied alpha (rgb <= a) - %d violating px" % (r, viol))


FRAME_SCREENS = [(1080, 2400), (2256, 2504), (1080, 2520)]


def check_media(rep):
    """Section 7 store and brand media."""
    from PIL import Image
    import numpy as np
    md = os.path.join(ROOT, "media")
    if not os.path.isdir(md):
        return
    fg = os.path.join(md, "icon", "ic_launcher_foreground.png")
    bg = os.path.join(md, "icon", "ic_launcher_background.png")
    if os.path.isfile(fg):
        im = Image.open(fg)
        if rep.check(im.mode == "RGBA", "%s: RGBA (transparent foreground layer)" % rel(fg)):
            a = np.asarray(im.getchannel("A")).astype(np.int32)
            h, w = a.shape
            yy, xx = np.mgrid[0:h, 0:w]
            rr = np.hypot(xx + 0.5 - w / 2, yy + 0.5 - h / 2)
            out = int((a[rr > 132 * w / 432.0] > 8).sum())
            rep.check(out == 0, "%s: key content inside the central 264 px safe zone (%d px outside)" % (rel(fg), out))
            rep.check(int(a[:8, :8].max()) == 0 and int(a[-8:, -8:].max()) == 0, "%s: transparent corners" % rel(fg))
    if os.path.isfile(bg):
        im = Image.open(bg)
        opaque = im.mode == "RGB" or int(np.asarray(im.convert("RGBA").getchannel("A")).min()) == 255
        rep.check(opaque, "%s: fully opaque background layer" % rel(bg))
    fdir = os.path.join(md, "frames")
    screens = []
    if os.path.isdir(fdir):
        for fn in sorted(os.listdir(fdir)):
            if not fn.endswith(".png"):
                continue
            pp = os.path.join(fdir, fn)
            jp = pp[:-4] + ".json"
            if not rep.check(os.path.isfile(jp), "%s: has %s" % (rel(pp), os.path.basename(jp))):
                continue
            try:
                meta = json.load(open(jp, encoding="utf-8"))
                im = Image.open(pp)
                W, H = im.size
                rep.check(list(meta["outer_px"]) == [W, H], "%s: outer_px %s equals the PNG size %dx%d" % (rel(jp), meta["outer_px"], W, H))
                r = meta["screen_rect_px"]
                x, y, w, h = int(r["x"]), int(r["y"]), int(r["w"]), int(r["h"])
                rep.check(x >= 0 and y >= 0 and x + w <= W and y + h <= H, "%s: screen rect inside the image" % rel(jp))
                rep.check([w, h] == list(meta["screen_px"]), "%s: screen rect size equals screen_px" % rel(jp))
                rep.check((w, h) in FRAME_SCREENS, "%s: screen %dx%d is a spec screen" % (rel(jp), w, h))
                screens.append((w, h))
                a = np.asarray(im.convert("RGBA").getchannel("A"))
                inside = a[y:y + h, x:x + w]
                rep.check(inside.size == w * h and int(inside.max()) == 0, "%s: screen area fully transparent" % rel(pp))
                if x >= 2 and y >= 2 and x + w + 2 <= W and y + h + 2 <= H:
                    ring = np.concatenate([a[y - 2:y, x:x + w].ravel(), a[y + h:y + h + 2, x:x + w].ravel(),
                                           a[y:y + h, x - 2:x].ravel(), a[y:y + h, x + w:x + w + 2].ravel()])
                    rep.check(int(ring.min()) == 255, "%s: frame opaque right around the screen" % rel(pp))
            except Exception as e:
                rep.bad("%s: %s: %s" % (rel(jp), type(e).__name__, e))
        for sc in FRAME_SCREENS:
            rep.check(sc in screens, "media/frames: a frame for the %dx%d screen" % sc)
    pdir = os.path.join(md, "promo")
    if os.path.isdir(pdir):
        for fn in sorted(os.listdir(pdir)):
            if fn.endswith(".json"):
                pj = os.path.join(pdir, fn)
                try:
                    d = json.load(open(pj, encoding="utf-8"))
                    for v in d.get("videos", []):
                        okv = all(k in v for k in ("name", "url", "bytes", "sha256")) and re.match(r"^[0-9a-f]{64}$", v["sha256"]) is not None
                        rep.check(okv, "%s: video entry %s has name/url/bytes/sha256" % (rel(pj), v.get("name")))
                except Exception as e:
                    rep.bad("%s: %s: %s" % (rel(pj), type(e).__name__, e))


def check_sky(rep):
    import numpy as np
    sky = os.path.join(ROOT, "assets", "sky")
    if not os.path.isdir(sky):
        rep.info("assets/sky/ absent (sky checks skipped)")
        return
    cj = os.path.join(sky, "clouds", "clouds.json")
    if rep.check(os.path.isfile(cj), "assets/sky/clouds/clouds.json present"):
        d = json.load(open(cj))
        rep.check(d.get("premultiplied_alpha") is True, "clouds.json: premultiplied_alpha true")
        atl = d.get("atlases", {})
        rep.check(6 <= len(atl) <= 8, "clouds.json: 6-8 atlases (%d)" % len(atl))
        listed = set()
        for name, a in atl.items():
            f = os.path.join(sky, "clouds", a["file"])
            listed.add(a["file"])
            r = rel(f)
            if not rep.check(os.path.isfile(f), "%s: atlas file exists" % r):
                continue
            px = _rgba(f)
            if not rep.check(px is not None, "%s: has an alpha channel (RGBA or palette with tRNS)" % r):
                continue
            H, W = px.shape[:2]
            _premul_ok(rep, r, px)
            alpha = px[..., 3]
            covered = np.zeros((H, W), bool)
            rects = []
            for sp in a.get("sprites", []):
                x, y, w, h = sp["x"], sp["y"], sp["w"], sp["h"]
                ok = rep.check(x >= 4 and y >= 4 and x + w <= W - 4 and y + h <= H - 4,
                               "%s/%s: rect inside the atlas with >= 4 px border" % (name, sp["name"]))
                ws = sp.get("world_size_m")
                rep.check(isinstance(ws, list) and len(ws) == 2 and all(isinstance(v, (int, float)) and v > 0 for v in ws),
                          "%s/%s: world_size_m [w, h] > 0" % (name, sp["name"]))
                rep.check(0 <= sp.get("base_v", -1) <= 1, "%s/%s: base_v in [0, 1]" % (name, sp["name"]))
                if not ok:
                    continue
                sub = alpha[y:y + h, x:x + w]
                ring = np.concatenate([sub[0], sub[-1], sub[:, 0], sub[:, -1]])
                rep.check(int(ring.max()) <= 2, "%s/%s: soft edge, alpha ~0 on the rect border (max %d)" % (name, sp["name"], ring.max()))
                rep.check(int(sub.max()) >= 64, "%s/%s: sprite not empty (max alpha %d)" % (name, sp["name"], sub.max()))
                covered[y:y + h, x:x + w] = True
                rects.append((x, y, w, h))
            gap_ok = True
            for i in range(len(rects)):
                for j in range(i + 1, len(rects)):
                    ax, ay, aw, ah = rects[i]
                    bx, by, bw, bh = rects[j]
                    if ax < bx + bw + 8 and bx < ax + aw + 8 and ay < by + bh + 8 and by < ay + ah + 8:
                        gap_ok = False
            rep.check(gap_ok, "%s: rects separated by >= 8 px (4 px padding each)" % r)
            rep.check(int(alpha[~covered].max()) == 0 if (~covered).any() else True, "%s: padding fully transparent" % r)
        for f in os.listdir(os.path.join(sky, "clouds")):
            if f.endswith(".png"):
                rep.check(f in listed, "assets/sky/clouds/%s: listed in clouds.json" % f)
    for fn, size in (("sun.png", (512, 512)), ("moon.png", (512, 512))):
        f = os.path.join(sky, fn)
        if rep.check(os.path.isfile(f), "assets/sky/%s present" % fn):
            px = _rgba(f)
            if rep.check(px is not None and px.shape[1::-1] == size, "assets/sky/%s: %dx%d with alpha" % ((fn,) + size)):
                _premul_ok(rep, "assets/sky/" + fn, px)
                a = px[..., 3]
                ring = np.concatenate([a[0], a[-1], a[:, 0], a[:, -1]])
                rep.check(int(ring.max()) == 0, "assets/sky/%s: transparent border" % fn)
    f = os.path.join(sky, "moon_phases.png")
    if rep.check(os.path.isfile(f), "assets/sky/moon_phases.png present"):
        px = _rgba(f)
        if rep.check(px is not None, "assets/sky/moon_phases.png: has alpha"):
            H, W = px.shape[:2]
            rep.check(W == 8 * H and (W & (W - 1)) == 0 and (H & (H - 1)) == 0, "moon_phases.png: 8 square frames, power-of-two (%dx%d)" % (W, H))
            _premul_ok(rep, "assets/sky/moon_phases.png", px)
            lit = [int(px[:, k * H:(k + 1) * H, :3].sum()) for k in range(8)]
            rep.check(lit[0] < lit[2] < lit[4] and lit[4] > lit[6] > lit[0], "moon_phases.png: frames brighten new -> full -> new")
    sj = os.path.join(sky, "stars.json")
    if rep.check(os.path.isfile(sj), "assets/sky/stars.json present"):
        d = json.load(open(sj))
        st = d.get("stars", [])
        rep.check(d.get("count") == len(st) and len(st) > 1000, "stars.json: count matches (%d stars)" % len(st))
        bad = [x for x in st if not (0 <= x["ra_deg"] < 360 and -90 <= x["dec_deg"] <= 90 and x["mag"] < 5.5
                                     and (x["bv_colour"] is None or -1 < x["bv_colour"] < 3))]
        rep.check(not bad, "stars.json: ra/dec/mag/bv ranges, all mag < 5.5 (%d bad)" % len(bad))
        rep.check(all(set(("ra_deg", "dec_deg", "mag", "bv_colour")) <= set(x) for x in st), "stars.json: required fields")
        rep.check("J2000" in d.get("frame", ""), "stars.json: J2000 frame stated")
    f = os.path.join(sky, "stars_equirect.png")
    if os.path.isfile(f):
        (w, h), mode, _, _ = png_info(f)
        rep.check((w, h) == (4096, 2048) and mode == "RGB", "stars_equirect.png: 4096x2048 RGB")
    hj = os.path.join(sky, "haze_presets.json")
    if rep.check(os.path.isfile(hj), "assets/sky/haze_presets.json present"):
        d = json.load(open(hj))
        pr = d.get("presets", {})
        rep.check(set(pr) == {"clear", "hazy", "smoggy", "maritime"}, "haze_presets.json: clear/hazy/smoggy/maritime")
        for n, p in pr.items():
            lv = p.get("levels", [])
            rep.check([x["alt_ft"] for x in lv] == [0, 3000, 10000, 40000], "haze %s: levels at 0/3000/10000/40000 ft" % n)
            rep.check(all(0 <= c <= 1 for x in lv for c in x["horizon"] + x["zenith"]), "haze %s: colours in [0, 1]" % n)
            rep.check(all(0 <= x["fog_start_m"] < x["fog_end_m"] for x in lv), "haze %s: fog_start < fog_end" % n)
    kj = os.path.join(sky, "sky.json")
    if os.path.isfile(kj):
        d = json.load(open(kj))
        for fn in d.get("files", {}):
            rep.check(os.path.isfile(os.path.join(sky, fn)), "sky.json: %s exists" % fn)



# ------------------------------------------------------------------ section 5 terrain
TERRAIN_MATERIALS = ["rock", "sand", "snow", "cropland", "grassland", "shrubland", "forest_canopy",
                     "wetland", "urban", "bare_ground"]
TERRAIN_WATER = ["water_normal_a", "water_normal_b"]
WORLDCOVER_2021 = {   # ESA WorldCover PUM V2.0, Table 3 (pp. 15-16)
    "10": "Tree cover", "20": "Shrubland", "30": "Grassland", "40": "Cropland", "50": "Built-up",
    "60": "Bare / sparse vegetation", "70": "Snow and Ice", "80": "Permanent water bodies",
    "90": "Herbaceous wetland", "95": "Mangroves", "100": "Moss and lichen",
}
SEAM_MAX_RATIO = 3.0


def _terrain_rgb(path):
    from PIL import Image
    import numpy as np
    with Image.open(path) as im:
        return np.asarray(im.convert("RGB")).astype(np.float64)


def terrain_seam_ratio(rgb, axis):
    import numpy as np
    """Tiling seam metric for one axis (axis=1: left/right wrap, axis=0: top/bottom wrap).

    The tile is laid out 2x2 and the mean absolute difference between the pixels on either side of
    the wrap join is divided by the mean absolute difference between all other neighbouring pixel
    pairs along that axis. About 1.0 means the join looks like any interior neighbour pair; a hard
    seam gives a large ratio. The wrap may fall on a real high-contrast feature (a field border, a
    building wall), so the limit is set well above 1 and the 2x2 views are also checked by eye."""
    a = rgb.mean(axis=-1) if rgb.ndim == 3 else rgb
    b = np.moveaxis(a, axis, 1)
    t = np.concatenate([b, b], axis=1)
    n = b.shape[1]
    dif = np.abs(np.diff(t, axis=1)).mean(axis=0)
    seam = dif[n - 1]
    interior = np.delete(dif, n - 1).mean()
    return float(seam / max(interior, 1e-9))


def terrain_normal_stats(rgb):
    import numpy as np
    """Decode an 8-bit tangent-space normal map; returns dict of sanity numbers."""
    v = rgb / 255.0 * 2.0 - 1.0
    ln = np.sqrt((v * v).sum(axis=-1))
    return {
        "len_mean": float(ln.mean()),
        "len_maxdev": float(np.abs(ln - 1.0).max()),
        "frac_nz_pos": float((v[..., 2] > 0.5).mean()),
        "mean_nz": float(v[..., 2].mean()),
        "mean_blue": float(rgb[..., 2].mean()),
    }


def _terrain_blur(a, s):
    import numpy as np
    f = np.fft.fftfreq(a.shape[0])[:, None]
    g = np.fft.fftfreq(a.shape[1])[None, :]
    k = np.exp(-2 * np.pi ** 2 * s * s * (f * f + g * g))
    return np.real(np.fft.ifft2(np.fft.fft2(a) * k))


def terrain_orientation(albedo, normal, sigma=3.0, win=21, dist=6):
    import numpy as np
    """OpenGL Y+ / +X check that uses the albedo as an independent height cue.

    Local maxima of the blurred albedo are taken as bump tops (and local minima as pit bottoms).
    In an OpenGL (Y+) normal map the upper flank of a bump faces up, so green is higher above the
    top than below it; the lower flank of a pit faces up as well, so green is higher below the pit
    than above it. Likewise the left flank of a bump faces left, so red (nx) is lower on the left
    than on the right. Returns (y_score, x_score, n_features): y_score > 0 means Y+ (OpenGL),
    x_score > 0 means +X to the right (red higher on the right flank of a bump)."""
    from numpy.lib.stride_tricks import sliding_window_view
    h = _terrain_blur(albedo.mean(axis=-1), sigma)
    hs = (h - h.mean()) / (h.std() + 1e-9)
    hp = np.pad(h, win // 2, mode="wrap")
    w = sliding_window_view(hp, (win, win))
    tops = (h >= w.max(axis=(-1, -2)) - 1e-9) & (hs > 0.7)
    bots = (h <= w.min(axis=(-1, -2)) + 1e-9) & (hs < -0.7)
    v = normal / 255.0 * 2.0 - 1.0
    nx, ny = v[..., 0], v[..., 1]
    n = h.shape[0]
    ys_scores, xs_scores, cnt = [], [], 0
    for mask, sgn in ((tops, 1.0), (bots, -1.0)):
        ys, xs = np.nonzero(mask)
        if len(ys) == 0:
            continue
        cnt += len(ys)
        ys_scores.append(sgn * (ny[(ys - dist) % n, xs] - ny[(ys + dist) % n, xs]))
        xs_scores.append(sgn * (nx[ys, (xs + dist) % n] - nx[ys, (xs - dist) % n]))
    if not ys_scores:
        return 0.0, 0.0, 0
    return float(np.concatenate(ys_scores).mean()), float(np.concatenate(xs_scores).mean()), cnt


def terrain_synthetic_orientation_test():
    import numpy as np
    """Encode a synthetic dome with the documented convention and check the green/red pattern:
    OpenGL Y+ => green > 128 on the upper flank of a bump and < 128 on the lower flank;
    red < 128 on the left flank and > 128 on the right flank."""
    n = 256
    y, x = np.mgrid[0:n, 0:n]
    h = np.exp(-((x - 128.0) ** 2 + (y - 128.0) ** 2) / (2 * 20.0 ** 2))
    dx = (np.roll(h, -1, 1) - np.roll(h, 1, 1)) * 0.5
    dy = (np.roll(h, -1, 0) - np.roll(h, 1, 0)) * 0.5
    nx, ny, nz = -dx * 8.0, dy * 8.0, np.ones_like(h)
    l = np.sqrt(nx * nx + ny * ny + nz * nz)
    rgb = np.clip(np.round((np.stack([nx / l, ny / l, nz / l], -1) * 0.5 + 0.5) * 255), 0, 255)
    g_up, g_dn = rgb[108, 128, 1], rgb[148, 128, 1]
    r_lf, r_rt = rgb[128, 108, 0], rgb[128, 148, 0]
    ok = g_up > 128 and g_dn < 128 and r_lf < 128 and r_rt > 128
    alb = np.dstack([h * 255] * 3)
    ys, xs, cnt = terrain_orientation(alb, rgb, sigma=2.0, win=15, dist=10)
    return ok and ys > 0 and xs > 0, (g_up, g_dn, r_lf, r_rt, ys, xs)


def check_terrain(rep):
    import numpy as np
    try:
        import numpy as np  # noqa: F401
        from PIL import Image  # noqa: F401
    except ImportError:
        rep.bad("terrain checks need numpy and Pillow")
        return
    tdir = os.path.join(ROOT, "assets", "terrain")
    if not os.path.isdir(tdir):
        rep.info("assets/terrain/ absent (terrain checks skipped)")
        return
    rep.info("")
    rep.info("Section 5 terrain checks:")
    expected = set()
    for m in TERRAIN_MATERIALS:
        expected.add(m + "_albedo.png")
        expected.add(m + "_normal.png")
    expected.update(w + ".png" for w in TERRAIN_WATER)
    expected.add("terrain_classes.json")
    present = set(os.listdir(tdir))
    rep.check(expected <= present, "assets/terrain: all %d expected files present (missing: %s)" % (
        len(expected), ", ".join(sorted(expected - present)) or "none"))
    extra = sorted(f for f in present - expected if not f.startswith("."))
    if extra:
        rep.warning("assets/terrain: extra files not in the section 5 list: " + ", ".join(extra))
    ok, det = terrain_synthetic_orientation_test()
    rep.check(ok, "normal convention test: synthetic dome encodes OpenGL Y+ (green up/down %.0f/%.0f, red left/right %.0f/%.0f; "
              "albedo-cue scores y %+.3f, x %+.3f)" % det)
    alb_means = {}
    for f in sorted(present):
        if not f.endswith(".png"):
            continue
        p = os.path.join(tdir, f)
        r = "assets/terrain/" + f
        with Image.open(p) as im:
            size, mode = im.size, im.mode
        rep.check(size == (1024, 1024), "%s: 1024x1024 (got %dx%d)" % (r, size[0], size[1]))
        rep.check(mode == "RGB", "%s: 8-bit RGB (mode %s)" % (r, mode))
        if size != (1024, 1024):
            continue
        rgb = _terrain_rgb(p)
        sx, sy = terrain_seam_ratio(rgb, 1), terrain_seam_ratio(rgb, 0)
        rep.check(sx <= SEAM_MAX_RATIO and sy <= SEAM_MAX_RATIO,
                  "%s: seamless in 2x2 tiling, wrap/interior neighbour-difference ratio x %.2f, y %.2f (limit %.1f)" % (
                      r, sx, sy, SEAM_MAX_RATIO))
        line = "seam x %.2f y %.2f" % (sx, sy)
        if f.endswith("_normal.png") or f.startswith("water_normal_"):
            st0 = terrain_normal_stats(rgb)
            v0 = rgb / 255.0 * 2.0 - 1.0
            line += ", |n| %.4f (max dev %.4f), nz>0.5 %.1f%%, mean blue %.1f, tilt %.3f" % (
                st0["len_mean"], st0["len_maxdev"], 100 * st0["frac_nz_pos"], st0["mean_blue"],
                float(np.sqrt(v0[..., 0] ** 2 + v0[..., 1] ** 2).mean()))
            m0 = f[:-len("_normal.png")]
            if m0 in TERRAIN_MATERIALS and os.path.isfile(os.path.join(tdir, m0 + "_albedo.png")):
                y0, x0, c0 = terrain_orientation(_terrain_rgb(os.path.join(tdir, m0 + "_albedo.png")), rgb)
                line += ", orientation y %+.3f x %+.3f (%d features)" % (y0, x0, c0)
        else:
            line += ", mean %.3f" % (rgb.mean() / 255.0)
        rep.info("%s: %s" % (r, line))
        if f.endswith("_albedo.png"):
            spread = float(np.abs(rgb - rgb[..., :1]).max())
            rep.check(spread == 0, "%s: neutral grey albedo (max channel spread %.0f)" % (r, spread))
            mean = float(rgb.mean() / 255.0)
            alb_means[f[:-len("_albedo.png")]] = mean
            rep.check(0.35 <= mean <= 0.75, "%s: mid-grey-ish albedo, mean %.3f in [0.35, 0.75]" % (r, mean))
        if f.endswith("_normal.png") or f.startswith("water_normal_"):
            st = terrain_normal_stats(rgb)
            rep.check(st["frac_nz_pos"] >= 0.85 and st["mean_blue"] >= 200,
                      "%s: normal mostly +Z (%.1f%% of px with nz > 0.5, mean blue %.1f)" % (
                          r, 100 * st["frac_nz_pos"], st["mean_blue"]))
            rep.check(abs(st["len_mean"] - 1.0) <= 0.01 and st["len_maxdev"] <= 0.03,
                      "%s: unit-length normals (mean |n| %.4f, max deviation %.4f)" % (r, st["len_mean"], st["len_maxdev"]))
            v = rgb / 255.0 * 2.0 - 1.0
            tilt = float(np.sqrt(v[..., 0] ** 2 + v[..., 1] ** 2).mean())
            rep.check(tilt >= 0.015, "%s: normal has relief, not flat (mean lateral tilt %.3f)" % (r, tilt))
            m = f[:-len("_normal.png")]
            ap = os.path.join(tdir, m + "_albedo.png")
            if m in TERRAIN_MATERIALS and os.path.isfile(ap):
                ys, xs, cnt = terrain_orientation(_terrain_rgb(ap), rgb)
                rep.check(ys > 0.01 and cnt >= 20,
                          "%s: OpenGL Y+ orientation vs its albedo height cue (score %+.3f over %d bump/pit features)" % (r, ys, cnt))
                rep.check(xs > 0.005, "%s: +X red orientation vs its albedo height cue (score %+.3f)" % (r, xs))
            elif m in TERRAIN_WATER:
                rep.info("%s: no albedo to use as height cue; orientation covered by the shared encoder and the synthetic test" % r)
    # terrain_classes.json
    cp = os.path.join(tdir, "terrain_classes.json")
    if not os.path.isfile(cp):
        return
    try:
        d = json.load(open(cp, encoding="utf-8"))
    except Exception as e:  # already counted as a JSON parse failure above
        rep.bad("assets/terrain/terrain_classes.json: cannot read (%s)" % e)
        return
    cls = d.get("classes", {})
    rep.check(set(cls) == set(WORLDCOVER_2021), "terrain_classes.json: maps exactly the 11 ESA WorldCover 2021 codes (%s)" %
              ", ".join(sorted(cls, key=lambda k: int(k) if k.isdigit() else 0)))
    tex = d.get("textures", {})
    for code, name in WORLDCOVER_2021.items():
        c = cls.get(code)
        if not isinstance(c, dict):
            continue
        rep.check(c.get("name") == name, "terrain_classes.json: class %s named %r (PUM V2.0 Table 3: %r)" % (code, c.get("name"), name))
        t = c.get("texture")
        rep.check(t in tex, "terrain_classes.json: class %s texture %r defined" % (code, t))
        tint = c.get("tint", "")
        rep.check(isinstance(tint, str) and re.match(r"^#[0-9A-Fa-f]{6}$", tint) is not None,
                  "terrain_classes.json: class %s tint %r is #RRGGBB" % (code, tint))
        ts = c.get("tile_size_m")
        rep.check(isinstance(ts, (int, float)) and ts > 0, "terrain_classes.json: class %s tile_size_m %r > 0" % (code, ts))
    for key, t in tex.items():
        files = [t.get("albedo")] + (t["normal"] if isinstance(t.get("normal"), list) else [t.get("normal")])
        for fn in files:
            if fn is None and key == "water":
                continue
            rep.check(isinstance(fn, str) and fn in present, "terrain_classes.json: texture %s file %r exists" % (key, fn))
        if key in alb_means and "albedo_mean" in t:
            rep.check(abs(t["albedo_mean"] - alb_means[key]) <= 0.002,
                      "terrain_classes.json: %s albedo_mean %.4f matches file (%.4f)" % (key, t["albedo_mean"], alb_means[key]))
    rep.check("80" in cls and cls["80"].get("texture") == "water", "terrain_classes.json: class 80 (permanent water) uses the water normals")


def main():
    write = "--report" in sys.argv
    rep = Report()
    rep.info("assets2 validator - repo %s" % ROOT)
    try:
        import PIL
        rep.info("Python %s, Pillow %s" % (sys.version.split()[0], PIL.__version__))
    except ImportError:
        rep.bad("Pillow is not installed (pip install -r tools/assets2/requirements.txt)")
    for sub in ("assets", "media", "data"):
        if not os.path.isdir(os.path.join(ROOT, sub)):
            rep.info("%s/ absent (skipped)" % sub)
    files = walk("assets") + walk("media") + walk("data")
    counts = {}
    sizes = {}
    glb_cache = {}
    for f in files:
        r = rel(f)
        ext = os.path.basename(f).split(".", 1)[1] if "." in os.path.basename(f) else ""
        counts[ext] = counts.get(ext, 0) + 1
        sz = os.path.getsize(f)
        sizes[r] = sz
        rep.check(sz <= 50 * MB, "%s: <= 50 MB" % r) if sz > 50 * MB else rep.ok(r)
        stem = os.path.basename(f).split(".", 1)[0]
        if r.startswith(NAME_STRICT_PREFIXES) and not (r.endswith("LICENSE") or r.endswith(".md") or r.endswith(".txt")):
            if not NAME_RE.match(stem):
                rep.bad("%s: file name is not lowercase a-z0-9_" % r)
        try:
            if ext == "glb":
                st, probs = glb_stats(f)
                for p in probs:
                    rep.bad("%s: %s" % (r, p))
                if not probs:
                    rep.ok(r)
                glb_cache[os.path.normpath(f)] = st
            elif ext == "png":
                (w, h), mode, bits, fmt = png_info(f)
                rep.check(fmt == "PNG", "%s: is a PNG" % r)
                rule = next((x for x in PNG_RULES if re.match(x[0], r)), None)
                if rule:
                    pat, allowed, modes = rule
                    if allowed is None:
                        rep.check(w & (w - 1) == 0 and h & (h - 1) == 0, "%s: power-of-two size (%dx%d)" % (r, w, h))
                    elif allowed != "any":
                        rep.check((w, h) in allowed, "%s: size %dx%d in %s" % (r, w, h, allowed))
                    rep.check(mode in modes, "%s: mode %s in %s" % (r, mode, modes))
                if r.startswith("assets/kit/atlas/") and r.endswith("_night.png"):
                    day = f[:-10] + ".png"
                    if os.path.isfile(day):
                        rep.check(png_info(day)[0] == (w, h), "%s: same size as its day atlas" % r)
            elif ext in ("json", "geojson"):
                d = json.load(open(f, encoding="utf-8"))
                rep.ok(r)
                if r.startswith("assets/kit/atlas/"):
                    check_atlas_json(rep, f, d)
                if r.startswith("data/approach_lights/"):
                    check_approach_lights(rep, f, d)
            elif ext in ("json.gz", "geojson.gz"):
                if sz <= 20 * MB:
                    json.load(io.TextIOWrapper(gzip.open(f), encoding="utf-8"))
                    rep.ok(r)
                else:
                    rep.info("%s: > 20 MB, parse skipped" % r)
            elif ext == "csv":
                with open(f, newline="", encoding="utf-8") as fh:
                    rows = list(csv.reader(fh))
                widths = set(len(x) for x in rows if x)
                rep.check(len(widths) <= 1, "%s: %d rows, rectangular" % (r, len(rows)))
        except Exception as e:
            rep.bad("%s: %s: %s" % (r, type(e).__name__, e))
    check_sky(rep)
    check_terrain(rep)
    check_media(rep)
    referenced = check_manifest(rep, glb_cache)
    for g in glb_cache:
        if g.startswith(os.path.normpath(KIT) + os.sep):
            rep.check(g in referenced, "%s: listed in manifest.json (no orphans)" % rel(g))
    # git attributes / LFS
    ga = os.path.join(ROOT, ".gitattributes")
    rep.check(not (os.path.isfile(ga) and "filter=lfs" in open(ga).read()), "no Git LFS filters in .gitattributes")
    # sizes
    rep.info("")
    rep.info("Section sizes (committed files on disk):")
    for name, cap, prefixes in SECTIONS:
        tot = sum(s for r, s in sizes.items() if any(r.startswith(p) for p in prefixes))
        nfiles = sum(1 for r in sizes if any(r.startswith(p) for p in prefixes))
        if nfiles == 0:
            rep.info("  %-38s absent" % name)
            continue
        ok = rep.check(tot <= cap, "%s: %.2f MB <= cap %.0f MB" % (name, tot / MB, cap / MB))
        rep.info("  %-38s %4d files %8.2f MB (cap %2.0f MB) %s" % (name, nfiles, tot / MB, cap / MB, "ok" if ok else "OVER"))
    am = sum(s for r, s in sizes.items() if r.startswith(("assets/", "media/")))
    rep.check(am <= 60 * MB, "assets/ + media/ %.2f MB <= 60 MB" % (am / MB))
    rep.info("  %-38s %8.2f MB (cap 60 MB)" % ("assets/ + media/ total", am / MB))
    rep.info("  %-38s %8.2f MB" % ("data/ total", sum(s for r, s in sizes.items() if r.startswith("data/")) / MB))
    rep.info("File counts by extension: " + ", ".join("%s=%d" % (k or "(none)", v) for k, v in sorted(counts.items())))
    rep.info("")
    res = "RESULT: %s - %d checks, %d failed, %d warnings, %d files scanned" % (
        "PASS" if rep.fail == 0 else "FAIL", rep.checks, rep.fail, rep.warn, len(files))
    rep.lines.append(res)
    out = "\n".join(rep.lines) + "\n"
    sys.stdout.write(out)
    if write:
        with open(REPORT, "w") as f:
            f.write(out)
    return 0 if rep.fail == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
