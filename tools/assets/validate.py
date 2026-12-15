"""Validate the scenery kit. Exits non-zero on any failure.

  python3 tools/assets/validate.py [category ...]                     # structural checks (no Blender needed)
  blender -b --factory-startup --python tools/assets/validate.py -- [category ...]
                                                                       # + re-import every .glb with Blender's glTF importer

Checks: GLB parses; triangles only; normals + UVs present; tri counts match the manifest and the
budgets (LOD0 <= 1500, trees <= 300, LOD1 <= 25% of LOD0); origin/anchor placement; footprint
matches; exactly one image = ../atlas/<category>.png; PBR-lite materials (metallic 0, constant
roughness, emissive only on light fixtures); atlas PNG is 2048x2048; atlas JSON regions in range;
no stray .glb files; facade sets reference existing tile regions.
CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import glbutil  # noqa: E402

KIT = os.path.abspath(os.path.join(HERE, "..", "..", "assets", "kit"))
CATS = ("airport", "airside", "city", "nature")
ROUGHNESS = 0.85
LOD0_MAX, TREE_MAX, LOD1_FRAC = 1500, 300, 0.25

try:
    import bpy  # noqa: F401
    HAVE_BPY = True
except ImportError:
    HAVE_BPY = False

errors = []


def fail(msg):
    errors.append(msg)
    print("FAIL", msg)


def check_anchor(name, anchor, st):
    lo, hi = st["min"], st["max"]
    ex, ez = hi[0] - lo[0], hi[2] - lo[2]
    cx, cz = (hi[0] + lo[0]) / 2, (hi[2] + lo[2]) / 2
    tolx, tolz = 0.1 * ex + 0.1, 0.1 * ez + 0.1
    if anchor == "ground_center":
        if abs(lo[1]) > 0.02:
            fail("%s: min y = %.3f (ground must be y=0)" % (name, lo[1]))
        if abs(cx) > tolx or abs(cz) > tolz:
            fail("%s: footprint centre (%.2f, %.2f) not at origin" % (name, cx, cz))
    elif anchor == "rear_floor_center":
        if abs(lo[1]) > 0.15:
            fail("%s: floor min y %.3f" % (name, lo[1]))
        if abs(cx) > 0.05 or abs(hi[2]) > 0.45:
            fail("%s: rear floor centre not at origin (cx=%.2f, max z=%.2f)" % (name, cx, hi[2]))
    elif anchor == "roof_base_center":
        if not (-0.6 <= lo[1] <= 0.05):
            fail("%s: roof min y %.3f outside [-0.6, 0.05]" % (name, lo[1]))
        if abs(cx) > tolx or abs(cz) > tolz:
            fail("%s: roof centre (%.2f, %.2f) not at origin" % (name, cx, cz))
    elif anchor == "mast_base":
        if abs(lo[1]) > 0.02 or not (lo[0] <= 0 <= hi[0] and lo[2] <= 0 <= hi[2]):
            fail("%s: mast base not on the ground inside the footprint" % name)
    else:
        fail("%s: unknown anchor %s" % (name, anchor))


def check_materials(name, cat, st, emissive_allowed):
    allowed = {"kit_" + cat, "kit_" + cat + "_emissive", "kit_" + cat + "_cutout"}
    has_em = False
    for m in st["materials"]:
        n = m.get("name", "")
        if n not in allowed:
            fail("%s: unexpected material %r" % (name, n))
        pbr = m.get("pbrMetallicRoughness", {})
        if pbr.get("metallicFactor", 1.0) != 0.0 or abs(pbr.get("roughnessFactor", 1.0) - ROUGHNESS) > 1e-6:
            fail("%s: material %s is not PBR-lite (metallic %s roughness %s)" % (name, n, pbr.get("metallicFactor"), pbr.get("roughnessFactor")))
        if "baseColorTexture" not in pbr:
            fail("%s: material %s has no base colour texture" % (name, n))
        if "metallicRoughnessTexture" in pbr or "normalTexture" in m or "occlusionTexture" in m:
            fail("%s: material %s has extra texture slots" % (name, n))
        em = "emissiveTexture" in m or any(m.get("emissiveFactor", [0, 0, 0]))
        if em:
            has_em = True
            if not n.endswith("_emissive"):
                fail("%s: emissive on non-lamp material %s" % (name, n))
            if not emissive_allowed:
                fail("%s: emissive used but asset is not a light fixture" % name)
        if n.endswith("_cutout") and m.get("alphaMode") != "MASK":
            fail("%s: cutout material without alphaMode MASK" % name)
    imgs = st["images"]
    want = "../atlas/%s.png" % cat
    if len(imgs) != 1 or imgs[0].get("uri") != want or "bufferView" in imgs[0]:
        fail("%s: must reference exactly one external image %s, got %s" % (name, want, imgs))
    return has_em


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
    assets = [a for a in man["assets"] if a["category"] in cats]
    listed = set()
    n_glb = 0
    for cat in cats:
        png, js = os.path.join(KIT, "atlas", cat + ".png"), os.path.join(KIT, "atlas", cat + ".json")
        if not any(a["category"] == cat for a in man["assets"]):
            continue
        if not os.path.exists(png) or not os.path.exists(js):
            fail("atlas %s missing" % cat)
            continue
        if glbutil.png_size(png) != (2048, 2048):
            fail("atlas %s is %s, not 2048x2048" % (cat, glbutil.png_size(png)))
        with open(js) as f:
            aj = json.load(f)
        for rn, r in aj["regions"].items():
            x, y, w, h = r["px"]
            if x < 0 or y < 0 or x + w > 2048 or y + h > 2048 or not all(0 <= u <= 1 for u in r["uv"]):
                fail("atlas %s region %s out of range" % (cat, rn))
            if r["kind"] == "tile" and not r.get("tile_m"):
                fail("atlas %s tile region %s lacks tile_m" % (cat, rn))
        for a in [a for a in assets if a["category"] == cat]:
            name = a["name"]
            if a.get("type") == "facade_set":
                for role, rn in a["regions"].items():
                    r = aj["regions"].get(rn)
                    if not r or r["kind"] != "tile" or min(r.get("tile_m", [0, 0])) <= 0:
                        fail("%s: facade region %s missing / not a tile" % (name, rn))
                continue
            stats = {}
            for lod, rel in a["files"].items():
                path = os.path.join(KIT, rel)
                listed.add(os.path.normpath(path))
                if not os.path.exists(path):
                    fail("%s: missing %s" % (name, rel))
                    continue
                n_glb += 1
                try:
                    st = glbutil.glb_stats(path)
                except Exception as e:  # noqa: BLE001
                    fail("%s: %s does not parse: %s" % (name, rel, e))
                    continue
                stats[lod] = st
                if st["bad_modes"]:
                    fail("%s %s: non-triangle primitives %s" % (name, lod, st["bad_modes"]))
                if not st["has_normals"] or not st["has_uv"]:
                    fail("%s %s: missing NORMAL or TEXCOORD_0" % (name, lod))
                if st["tris"] != a["tris"].get(lod):
                    fail("%s %s: manifest tris %s != file %d" % (name, lod, a["tris"].get(lod), st["tris"]))
                check_anchor("%s/%s" % (name, lod), "ground_center" if lod == "impostor" else a["anchor"], st)
                em = check_materials("%s/%s" % (name, lod), cat, st, a.get("emissive", False))
                if lod == "lod0" and a.get("emissive") and not em:
                    fail("%s: flagged emissive but lod0 has no emissive material" % name)
                if HAVE_BPY:
                    try:
                        t, imgs = blender_import_tris(path)
                        if t != st["tris"]:
                            fail("%s %s: Blender re-import has %d tris, file says %d" % (name, lod, t, st["tris"]))
                        if (2048, 2048) not in imgs:
                            fail("%s %s: atlas texture did not load on import (%s)" % (name, lod, imgs))
                    except Exception as e:  # noqa: BLE001
                        fail("%s %s: Blender import failed: %s" % (name, lod, e))
            if "lod0" not in stats or "lod1" not in stats:
                fail("%s: needs lod0 and lod1" % name)
                continue
            t0, t1 = stats["lod0"]["tris"], stats["lod1"]["tris"]
            cap = TREE_MAX if a.get("type") == "tree" else LOD0_MAX
            if t0 > cap:
                fail("%s: LOD0 %d tris > budget %d" % (name, t0, cap))
            if t1 > LOD1_FRAC * t0:
                fail("%s: LOD1 %d tris > 25%% of LOD0 (%d)" % (name, t1, t0))
            lo, hi = stats["lod0"]["min"], stats["lod0"]["max"]
            fp = a.get("footprint_m", {})
            for k, v in (("x", hi[0] - lo[0]), ("z", hi[2] - lo[2]), ("height", hi[1] - lo[1])):
                if abs(fp.get(k, -1) - v) > 0.01:
                    fail("%s: footprint %s %.3f != manifest %s" % (name, k, v, fp.get(k)))
        d = os.path.join(KIT, cat)
        if os.path.isdir(d):
            for fn in os.listdir(d):
                if fn.endswith(".glb") and os.path.normpath(os.path.join(d, fn)) not in listed:
                    fail("stray file not in manifest: %s/%s" % (cat, fn))
    print("validated %d assets, %d glb files, categories=%s, blender_import=%s" % (len(assets), n_glb, ",".join(cats), HAVE_BPY))


if __name__ == "__main__":
    argv = sys.argv[sys.argv.index("--") + 1:] if "--" in sys.argv else sys.argv[1:]
    cats = [c for c in argv if c in CATS] or list(CATS)
    main(cats)
    if errors:
        print("VALIDATION FAILED: %d error(s)" % len(errors))
        sys.exit(1)
    print("VALIDATION OK")
    sys.exit(0)
