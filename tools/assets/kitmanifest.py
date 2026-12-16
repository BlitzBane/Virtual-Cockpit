"""Re-measure the kit and (re)write assets/kit/manifest.json. Pure Python (no Blender), idempotent.

  python3 tools/assets/kitmanifest.py

Every number in the manifest (tris, bytes, footprint, height, emissive regions) is measured from
the files on disk, never estimated. CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import glbutil  # noqa: E402

CATEGORIES = ("airport", "airside", "city", "nature")
KIT_DEFAULT = os.path.abspath(os.path.join(HERE, "..", "..", "assets", "kit"))
LODS = ("lod0", "lod1", "impostor")


def _uv_tris(path):
    gltf, binc = glbutil.read_glb(path)
    prim = gltf["meshes"][0]["primitives"][0]
    uv = glbutil.read_accessor(gltf, binc, prim["attributes"]["TEXCOORD_0"])
    idx = glbutil.read_accessor(gltf, binc, prim["indices"])
    for i in range(0, len(idx), 3):
        a, b, c = uv[idx[i]], uv[idx[i + 1]], uv[idx[i + 2]]
        yield ((a[0] + b[0] + c[0]) / 3, (a[1] + b[1] + c[1]) / 3)


def regions_used(path, regions, names):
    rects = {n: regions[n]["uv"] for n in names}
    hit = set()
    for u, v in _uv_tris(path):
        for n, r in rects.items():
            if r[0] <= u <= r[2] and r[1] <= v <= r[3]:
                hit.add(n)
    return sorted(hit)


def finalize(kit=KIT_DEFAULT):
    mpath = os.path.join(kit, "manifest.json")
    with open(mpath) as f:
        man = json.load(f)
    atlas_json = {}
    for cat in CATEGORIES:
        p = os.path.join(kit, "atlas", cat + ".json")
        if os.path.exists(p):
            with open(p) as f:
                atlas_json[cat] = json.load(f)
    order = {c: i for i, c in enumerate(CATEGORIES)}
    for a in man.get("assets", []):
        cat = a["category"]
        a["atlas"] = "atlas/%s.png" % cat
        night = "atlas/%s_night.png" % cat
        if os.path.exists(os.path.join(kit, night)):
            a["night_atlas"] = night
        else:
            a.pop("night_atlas", None)
        for lod in LODS:
            if lod not in a:
                continue
            p = os.path.join(kit, a[lod]["path"])
            st = glbutil.glb_stats(p)
            a[lod]["tris"] = st["tris"]
            a[lod]["bytes"] = os.path.getsize(p)
            if lod == "lod0":
                lo, hi = st["min"], st["max"]
                a["footprint_m"] = [round(hi[0] - lo[0], 3), round(hi[2] - lo[2], 3)]
                a["height_m"] = round(hi[1] - lo[1], 3)
                mat = st["materials"][0]
                a["alpha_mode"] = mat.get("alphaMode", "OPAQUE")
        aj = atlas_json.get(cat, {})
        em = aj.get("emissive_regions", [])
        used = set()
        for lod in ("lod0", "lod1"):
            used.update(regions_used(os.path.join(kit, a[lod]["path"]), aj["regions"], em) if em else [])
        a["emissive_regions"] = sorted(used)
        a["emissive"] = bool(used)
    for s in man.get("facade_sets", []):
        cat = s["category"]
        s["atlas"] = "atlas/%s.png" % cat
        night = "atlas/%s_night.png" % cat
        if os.path.exists(os.path.join(kit, night)):
            s["night_atlas"] = night
        regs = atlas_json.get(cat, {}).get("regions", {})
        s["night_lit"] = any(regs.get(r, {}).get("night") == "lit_windows" for r in s.get("regions", {}).values())
    key = lambda a: (order[a["category"]], a.get("id", a.get("name")))  # noqa: E731
    man["assets"] = sorted(man.get("assets", []), key=key)
    man["facade_sets"] = sorted(man.get("facade_sets", []), key=key)
    head = {
        "kit": "Virtual Cockpit synthetic-vision scenery kit",
        "version": 2,
        "license": "CC0-1.0 (see LICENSE)",
        "generator": "tools/assets (Blender 4.2.3 LTS + pure-Python post-process)",
        "units": "metres",
        "up_axis": "+Y",
        "front_axis": "+Z: terminal airside facade, vehicle nose, tower cab main view, hangar door, ILS boom face, PAPI light face",
        "origin": "footprint (x/z bounding-box) centre on the ground; min y = 0 for LOD0; all transforms applied",
        "anchor_definitions": {
            "ground_center": "origin at the centre of the LOD0 footprint bounding box, y=0 is the lowest point",
            "design_origin_m": "optional: where the modelling origin (e.g. a jet-bridge tunnel's rear floor centre, a windsock mast "
                               "base, a roof's wall-top plane, a terminal module's wall-line centre) now sits, in asset coordinates. "
                               "Snap that point to the attachment point when assembling modules",
        },
        "gltf_profile": "glTF 2.0 .glb: 1 node (identity transform) -> 1 mesh -> 1 TRIANGLES primitive; POSITION/NORMAL/TEXCOORD_0 "
                        "float32; UNSIGNED_SHORT indices; 1 material; no extensions, animations, skins, morph targets, colours or "
                        "tangents; image = external relative uri ../atlas/<category>.png",
        "materials": {
            "kit_<category>": "baseColorTexture = category atlas, metallic 0, roughness 0.85, single-sided",
            "alpha_mode MASK": "palm and impostor meshes only: alphaCutoff 0.5, doubleSided",
            "emissive": "not on the material; see emissive_regions per asset and atlas/<category>.json -> emissive_regions, "
                        "and the optional night atlas (same UVs) for lit windows and lamps",
        },
        "lod_rules": {"lod0_max_tris": 1500, "tree_lod0_max_tris": 300, "lod1_max_fraction_of_lod0": 0.25},
    }
    out = dict(head)
    out["assets"] = man["assets"]
    out["facade_sets"] = man["facade_sets"]
    with open(mpath, "w") as f:
        json.dump(out, f, indent=1)
    return out


if __name__ == "__main__":
    finalize()
    print("manifest finalized")
