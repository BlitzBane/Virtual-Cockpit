"""Pure-Python glTF 2.0 binary (.glb) helpers. No Blender dependency, so
validate.py can also run under a plain python3.

CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import math
import struct

ATLAS_URI = "../atlas/{cat}.png"


def read_glb(path):
    with open(path, "rb") as f:
        data = f.read()
    magic, ver, length = struct.unpack_from("<4sII", data, 0)
    if magic != b"glTF" or ver != 2 or length != len(data):
        raise ValueError("%s: not a glTF 2.0 binary (magic=%r ver=%d len=%d/%d)" % (path, magic, ver, length, len(data)))
    off, gltf, binc = 12, None, b""
    while off < length:
        clen, ctype = struct.unpack_from("<I4s", data, off)
        off += 8
        chunk = data[off:off + clen]
        off += clen
        if ctype == b"JSON":
            gltf = json.loads(chunk.decode("utf-8"))
        elif ctype == b"BIN\x00":
            binc = bytes(chunk)
    if gltf is None:
        raise ValueError(path + ": no JSON chunk")
    return gltf, binc


def write_glb(path, gltf, binc):
    js = json.dumps(gltf, separators=(",", ":"), sort_keys=False).encode("utf-8")
    js += b" " * ((4 - len(js) % 4) % 4)
    b = bytes(binc) + b"\x00" * ((4 - len(binc) % 4) % 4)
    total = 12 + 8 + len(js) + ((8 + len(b)) if b else 0)
    out = struct.pack("<4sII", b"glTF", 2, total) + struct.pack("<I4s", len(js), b"JSON") + js
    if b:
        out += struct.pack("<I4s", len(b), b"BIN\x00") + b
    with open(path, "wb") as f:
        f.write(out)


def externalize_and_normalize(path, category, roughness):
    """Post-process a Blender-exported GLB:
    * drop the embedded atlas copy and point the single image at ../atlas/<category>.png
    * compact the binary buffer
    * enforce PBR-lite material rules (metallic 0, constant roughness, emissive only on *_emissive,
      alpha MASK + double sided only on *_cutout)."""
    gltf, binc = read_glb(path)
    img_bvs = set()
    for im in gltf.get("images", []):
        if "bufferView" in im:
            img_bvs.add(im["bufferView"])
    if gltf.get("images"):
        gltf["images"] = [{"name": category + "_atlas", "uri": ATLAS_URI.format(cat=category)}]
        for t in gltf.get("textures", []):
            t["source"] = 0
        # keep a single texture object
        if len(gltf.get("textures", [])) > 1:
            gltf["textures"] = [gltf["textures"][0]]
            for m in gltf.get("materials", []):
                for key in _texture_refs(m):
                    key["index"] = 0
    new_bvs, remap, out = [], {}, bytearray()
    for i, bv in enumerate(gltf.get("bufferViews", [])):
        if i in img_bvs:
            continue
        o = bv.get("byteOffset", 0)
        chunk = binc[o:o + bv["byteLength"]]
        out += b"\x00" * ((4 - len(out) % 4) % 4)
        nbv = dict(bv)
        nbv["byteOffset"] = len(out)
        out += chunk
        remap[i] = len(new_bvs)
        new_bvs.append(nbv)
    gltf["bufferViews"] = new_bvs
    for acc in gltf.get("accessors", []):
        if "bufferView" in acc:
            acc["bufferView"] = remap[acc["bufferView"]]
    gltf["buffers"] = [{"byteLength": len(out)}]
    for m in gltf.get("materials", []):
        name = m.get("name", "")
        pbr = m.setdefault("pbrMetallicRoughness", {})
        pbr["metallicFactor"] = 0.0
        pbr["roughnessFactor"] = roughness
        pbr.pop("metallicRoughnessTexture", None)
        pbr.pop("baseColorFactor", None)
        m.pop("normalTexture", None)
        m.pop("occlusionTexture", None)
        m.pop("extensions", None)
        if name.endswith("_emissive"):
            m["emissiveFactor"] = [1.0, 1.0, 1.0]
            if "emissiveTexture" not in m:
                m["emissiveTexture"] = {"index": 0}
        else:
            m.pop("emissiveFactor", None)
            m.pop("emissiveTexture", None)
        if name.endswith("_cutout"):
            m["alphaMode"] = "MASK"
            m["alphaCutoff"] = 0.5
            m["doubleSided"] = True
        else:
            m.pop("alphaMode", None)
            m.pop("alphaCutoff", None)
            m.pop("doubleSided", None)
    used = gltf.get("extensionsUsed", [])
    used = [e for e in used if e not in ("KHR_materials_emissive_strength", "KHR_materials_specular", "KHR_materials_ior", "KHR_texture_transform")]
    if used:
        gltf["extensionsUsed"] = used
    else:
        gltf.pop("extensionsUsed", None)
    gltf.pop("extensionsRequired", None)
    gltf.setdefault("asset", {})["copyright"] = "CC0 1.0 Universal - Virtual Cockpit scenery kit"
    write_glb(path, gltf, bytes(out))


def _texture_refs(m):
    refs = []
    pbr = m.get("pbrMetallicRoughness", {})
    for k in ("baseColorTexture", "metallicRoughnessTexture"):
        if k in pbr:
            refs.append(pbr[k])
    for k in ("emissiveTexture", "normalTexture", "occlusionTexture"):
        if k in m:
            refs.append(m[k])
    return refs


# ---------------------------------------------------------------- geometry stats

def _quat_mat(q):
    x, y, z, w = q
    return [
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ]


def _node_matrix(n):
    if "matrix" in n:
        m = n["matrix"]
        return [[m[0], m[4], m[8], m[12]], [m[1], m[5], m[9], m[13]], [m[2], m[6], m[10], m[14]], [0, 0, 0, 1]]
    t = n.get("translation", [0, 0, 0])
    r = _quat_mat(n.get("rotation", [0, 0, 0, 1]))
    s = n.get("scale", [1, 1, 1])
    return [[r[i][0] * s[0], r[i][1] * s[1], r[i][2] * s[2], t[i]] for i in range(3)] + [[0, 0, 0, 1]]


def _mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def _apply(m, p):
    return [m[i][0] * p[0] + m[i][1] * p[1] + m[i][2] * p[2] + m[i][3] for i in range(3)]


def glb_stats(path):
    """Return dict(tris, bounds=(min,max), nodes=[names], materials=[...], images=[...])."""
    gltf, _ = read_glb(path)
    I = [[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]
    nodes = gltf.get("nodes", [])
    scene = gltf.get("scenes", [{}])[gltf.get("scene", 0)]
    tris, lo, hi, names = 0, [1e30] * 3, [-1e30] * 3, []
    bad_modes = []

    def walk(ni, parent):
        nonlocal tris
        n = nodes[ni]
        m = _mul(parent, _node_matrix(n))
        names.append(n.get("name", "node%d" % ni))
        if "mesh" in n:
            for prim in gltf["meshes"][n["mesh"]]["primitives"]:
                mode = prim.get("mode", 4)
                if mode != 4:
                    bad_modes.append(mode)
                    continue
                if "indices" in prim:
                    tris += gltf["accessors"][prim["indices"]]["count"] // 3
                else:
                    tris += gltf["accessors"][prim["attributes"]["POSITION"]]["count"] // 3
                acc = gltf["accessors"][prim["attributes"]["POSITION"]]
                a, b = acc["min"], acc["max"]
                for cx in (a[0], b[0]):
                    for cy in (a[1], b[1]):
                        for cz in (a[2], b[2]):
                            p = _apply(m, [cx, cy, cz])
                            for k in range(3):
                                lo[k] = min(lo[k], p[k])
                                hi[k] = max(hi[k], p[k])
        for c in n.get("children", []):
            walk(c, m)

    for ni in scene.get("nodes", []):
        walk(ni, I)
    return {
        "tris": tris, "min": lo, "max": hi, "nodes": names, "bad_modes": bad_modes,
        "materials": gltf.get("materials", []), "images": gltf.get("images", []),
        "has_normals": all("NORMAL" in p["attributes"] for me in gltf.get("meshes", []) for p in me["primitives"]),
        "has_uv": all("TEXCOORD_0" in p["attributes"] for me in gltf.get("meshes", []) for p in me["primitives"]),
    }


def png_size(path):
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(path + " is not a PNG")
    return struct.unpack(">II", head[16:24])
