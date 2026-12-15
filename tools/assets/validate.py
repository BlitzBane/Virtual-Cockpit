"""Validate the scenery kit. Exits non-zero on any failure.

  python3 tools/assets/validate.py [category ...]                     # all checks except the Blender re-import
  blender -b --factory-startup --python tools/assets/validate.py -- [category ...]
                                                                       # + re-import every .glb with Blender's glTF importer

Checks:
* every .glb passes validate_gltf.check_file (strict single-mesh glTF profile, external atlas uri resolves)
* image uri is exactly ../atlas/<category>.png; one PBR-lite material (metallic 0, roughness 0.85,
  base colour texture only, no extra texture slots); alpha MASK only on trees/impostors
* LOD0: min y = 0 and footprint centre on the origin (+-5 mm); LOD1/impostor use the same frame and
  must be centred within max(0.5 m, 10 % of their extent)
* manifest: required fields; tris and bytes equal the files; footprint_m [w,d] and height_m equal LOD0 bounds
* budgets: LOD0 <= 1500 (trees <= 300), LOD1 <= 25 % of LOD0
* atlases 2048x2048; night atlases (same size) for airport + city (+ airside); emissive regions listed
  in the atlas JSON and per asset in the manifest; facade sets reference tile regions
* no stray .glb files; the whole assets/kit/ tree is under 8,000,000 bytes
CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import glbutil  # noqa: E402
import validate_gltf  # noqa: E402

KIT = os.path.abspath(os.path.join(HERE, "..", "..", "assets", "kit"))
CATS = ("airport", "airside", "city", "nature")
NIGHT_REQUIRED = ("airport", "city", "airside")
ROUGHNESS = 0.85
LOD0_MAX, TREE_MAX, LOD1_FRAC = 1500, 300, 0.25
KIT_MAX_BYTES = 8000000
REQUIRED = ("id", "category", "lod0", "lod1", "atlas", "footprint_m", "height_m", "anchor", "tags")

try:
    import bpy  # noqa: F401
    HAVE_BPY = True
except ImportError:
    HAVE_BPY = False

errors = []
summary = {}


def fail(msg):
    errors.append(msg)
    print("FAIL", msg)


def kit_bytes():
    tot = 0
    for root, _, files in os.walk(KIT):
        tot += sum(os.path.getsize(os.path.join(root, f)) for f in files)
    return tot


def check_material(name, cat, gltf, mask_ok):
    m = gltf["materials"][0]
    pbr = m.get("pbrMetallicRoughness", {})
    if pbr.get("metallicFactor", 1.0) != 0.0 or abs(pbr.get("roughnessFactor", 1.0) - ROUGHNESS) > 1e-6:
        fail("%s: material not PBR-lite (metallic %s roughness %s)" % (name, pbr.get("metallicFactor"), pbr.get("roughnessFactor")))
    if "baseColorTexture" not in pbr or "baseColorFactor" in pbr:
        fail("%s: material needs a base colour texture and no factor" % name)
    if "metallicRoughnessTexture" in pbr or "normalTexture" in m or "occlusionTexture" in m:
        fail("%s: material has extra texture slots" % name)
    if m.get("alphaMode", "OPAQUE") != "OPAQUE" and not mask_ok:
        fail("%s: alphaMode %s on an opaque asset" % (name, m.get("alphaMode")))
    want = "../atlas/%s.png" % cat
    imgs = gltf.get("images", [])
    if len(imgs) != 1 or imgs[0].get("uri") != want:
        fail("%s: image must be %s, got %s" % (name, want, imgs))


def blender_import_tris(path):
    import bpy
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=path)
    tris, imgs = 0, []
    for o in bpy.data.objects:
        if o.type == "MESH":
            tris += sum(len(p.vertices) - 2 for p in o.data.polygons)
    for im in bpy.data.images:
        if im.size[0]:
            imgs.append(tuple(im.size))
    return tris, imgs


def main(cats):
    man_path = os.path.join(KIT, "manifest.json")
    if not os.path.exists(man_path):
        fail("manifest.json missing")
        return
    with open(man_path) as f:
        man = json.load(f)
    assets = [a for a in man.get("assets", []) if a["category"] in cats]
    listed, n_glb, n_gltf_ok = set(), 0, 0
    for cat in cats:
        png, js = os.path.join(KIT, "atlas", cat + ".png"), os.path.join(KIT, "atlas", cat + ".json")
        if not os.path.exists(png) or not os.path.exists(js):
            fail("atlas %s missing" % cat)
            continue
        if glbutil.png_size(png) != (2048, 2048):
            fail("atlas %s is %s, not 2048x2048" % (cat, glbutil.png_size(png)))
        with open(js) as f:
            aj = json.load(f)
        night = os.path.join(KIT, "atlas", cat + "_night.png")
        if cat in NIGHT_REQUIRED and not os.path.exists(night):
            fail("night atlas %s_night.png missing" % cat)
        if os.path.exists(night):
            if glbutil.png_size(night) != (2048, 2048):
                fail("night atlas %s is %s" % (cat, glbutil.png_size(night)))
            if aj.get("night_image") != cat + "_night.png":
                fail("atlas %s.json does not reference its night image" % cat)
        if cat in ("airport", "airside") and not aj.get("emissive_regions"):
            fail("atlas %s.json lists no emissive regions" % cat)
        for rn, r in aj["regions"].items():
            x, y, w, h = r["px"]
            if x < 0 or y < 0 or x + w > 2048 or y + h > 2048 or not all(0 <= u <= 1 for u in r["uv"]):
                fail("atlas %s region %s out of range" % (cat, rn))
            if r["kind"] == "tile" and not r.get("tile_m"):
                fail("atlas %s tile region %s lacks tile_m" % (cat, rn))
        for s in [s for s in man.get("facade_sets", []) if s["category"] == cat]:
            for role, rn in s["regions"].items():
                r = aj["regions"].get(rn)
                if not r or r["kind"] != "tile" or min(r.get("tile_m", [0, 0])) <= 0:
                    fail("%s: facade region %s missing / not a tile" % (s["id"], rn))
        for a in [a for a in assets if a["category"] == cat]:
            name = a.get("id", "?")
            for k in REQUIRED:
                if k not in a:
                    fail("%s: manifest field %s missing" % (name, k))
            if a.get("atlas") != "atlas/%s.png" % cat:
                fail("%s: atlas path %s" % (name, a.get("atlas")))
            if os.path.exists(night) != ("night_atlas" in a):
                fail("%s: night_atlas field does not match the files" % name)
            if not set(a.get("emissive_regions", [])) <= set(aj.get("emissive_regions", [])):
                fail("%s: emissive_regions not in the atlas emissive list" % name)
            stats = {}
            for lod in ("lod0", "lod1", "impostor"):
                if lod not in a:
                    continue
                rel = a[lod].get("path", "")
                path = os.path.join(KIT, rel)
                listed.add(os.path.normpath(path))
                if not os.path.exists(path):
                    fail("%s: missing %s" % (name, rel))
                    continue
                n_glb += 1
                errs, info = validate_gltf.check_file(path)
                for e in errs:
                    fail("%s/%s: %s" % (name, lod, e))
                if errs or info is None:
                    continue
                n_gltf_ok += 1
                stats[lod] = info
                gltf, _ = glbutil.read_glb(path)
                check_material("%s/%s" % (name, lod), cat, gltf, a.get("type") == "tree")
                if info["tris"] != a[lod].get("tris"):
                    fail("%s %s: manifest tris %s != file %d" % (name, lod, a[lod].get("tris"), info["tris"]))
                if os.path.getsize(path) != a[lod].get("bytes"):
                    fail("%s %s: manifest bytes %s != file %d" % (name, lod, a[lod].get("bytes"), os.path.getsize(path)))
                lo, hi = info["min"], info["max"]
                cx, cz = (lo[0] + hi[0]) / 2, (lo[2] + hi[2]) / 2
                if lod == "lod0":
                    if abs(lo[1]) > 0.001:
                        fail("%s lod0: min y = %.4f (must be 0)" % (name, lo[1]))
                    if abs(cx) > 0.005 or abs(cz) > 0.005:
                        fail("%s lod0: footprint centre (%.3f, %.3f) not on the origin" % (name, cx, cz))
                else:
                    # LOD1/impostor share LOD0's frame (no popping on LOD switch), so a simplified shape's own
                    # bbox centre may drift a little from the origin
                    tx, tz = max(0.5, 0.1 * (hi[0] - lo[0])), max(0.5, 0.1 * (hi[2] - lo[2]))
                    if abs(cx) > tx or abs(cz) > tz:
                        fail("%s %s: footprint centre (%.3f, %.3f) off the origin" % (name, lod, cx, cz))
                if HAVE_BPY:
                    try:
                        t, imgs = blender_import_tris(path)
                        if t != info["tris"]:
                            fail("%s %s: Blender re-import has %d tris, file says %d" % (name, lod, t, info["tris"]))
                        if (2048, 2048) not in imgs:
                            fail("%s %s: atlas texture did not load on import (%s)" % (name, lod, imgs))
                    except Exception as e:  # noqa: BLE001
                        fail("%s %s: Blender import failed: %s" % (name, lod, e))
            if "lod0" not in stats or "lod1" not in stats:
                fail("%s: needs valid lod0 and lod1" % name)
                continue
            t0, t1 = stats["lod0"]["tris"], stats["lod1"]["tris"]
            cap = TREE_MAX if a.get("type") == "tree" else LOD0_MAX
            if t0 > cap:
                fail("%s: LOD0 %d tris > budget %d" % (name, t0, cap))
            if t1 > LOD1_FRAC * t0:
                fail("%s: LOD1 %d tris > 25%% of LOD0 (%d)" % (name, t1, t0))
            lo, hi = stats["lod0"]["min"], stats["lod0"]["max"]
            fp = a.get("footprint_m", [-1, -1])
            if abs(fp[0] - (hi[0] - lo[0])) > 0.002 or abs(fp[1] - (hi[2] - lo[2])) > 0.002 or abs(a.get("height_m", -1) - (hi[1] - lo[1])) > 0.002:
                fail("%s: footprint_m/height_m do not match LOD0 bounds" % name)
        d = os.path.join(KIT, cat)
        if os.path.isdir(d):
            for fn in os.listdir(d):
                if fn.endswith(".glb") and os.path.normpath(os.path.join(d, fn)) not in listed:
                    fail("stray file not in manifest: %s/%s" % (cat, fn))
    total = kit_bytes()
    summary.update({"assets": len(assets), "glb_files": n_glb, "gltf_profile_ok": n_gltf_ok, "kit_bytes": total})
    if total >= KIT_MAX_BYTES:
        fail("assets/kit is %d bytes (limit %d)" % (total, KIT_MAX_BYTES))
    print("validated %d assets, %d glb files (%d pass the glTF profile), categories=%s, blender_import=%s" % (
        len(assets), n_glb, n_gltf_ok, ",".join(cats), HAVE_BPY))
    print("assets/kit total: %d bytes (%.3f MB, %.3f MiB); limit %d" % (total, total / 1e6, total / 1048576, KIT_MAX_BYTES))


if __name__ == "__main__":
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else sys.argv[1:]
    cats = [c for c in argv if c in CATS] or list(CATS)
    main(cats)
    if errors:
        print("VALIDATION FAILED: %d error(s)" % len(errors))
        sys.exit(1)
    print("VALIDATION OK")
    sys.exit(0)
