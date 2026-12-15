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


# ------------------------------------------------------------------ single-mesh flattening

_FMT = {5120: "b", 5121: "B", 5122: "h", 5123: "H", 5125: "I", 5126: "f"}
_NCOMP = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}


def read_accessor(gltf, binc, ai):
    acc = gltf["accessors"][ai]
    bv = gltf["bufferViews"][acc["bufferView"]]
    fmt = _FMT[acc["componentType"]]
    n = _NCOMP[acc["type"]]
    size = struct.calcsize("<" + fmt)
    stride = bv.get("byteStride") or size * n
    base = bv.get("byteOffset", 0) + acc.get("byteOffset", 0)
    out = []
    for i in range(acc["count"]):
        v = struct.unpack_from("<" + fmt * n, binc, base + i * stride)
        out.append(v if n > 1 else v[0])
    return out


IDENT = [[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0], [0, 0, 0, 1]]


def _world_mats(gltf):
    nodes = gltf.get("nodes", [])
    scene = gltf.get("scenes", [{}])[gltf.get("scene", 0)]
    res = []

    def walk(ni, parent):
        m = _mul(parent, _node_matrix(nodes[ni]))
        if "mesh" in nodes[ni]:
            res.append((nodes[ni]["mesh"], m))
        for ch in nodes[ni].get("children", []):
            walk(ch, m)

    for ni in scene.get("nodes", []):
        walk(ni, IDENT)
    return res


def _xf_normal(m, n):
    v = [m[0][0] * n[0] + m[0][1] * n[1] + m[0][2] * n[2],
         m[1][0] * n[0] + m[1][1] * n[1] + m[1][2] * n[2],
         m[2][0] * n[0] + m[2][1] * n[1] + m[2][2] * n[2]]
    ln = math.sqrt(sum(x * x for x in v)) or 1.0
    return [x / ln for x in v]


def build_single_glb(path, name, category, pos, nrm, uv, idx, alpha_mask, roughness):
    """Write a minimal glTF 2.0 binary: 1 node (identity) -> 1 mesh -> 1 TRIANGLES primitive with
    float32 POSITION/NORMAL/TEXCOORD_0, UNSIGNED_SHORT indices, 1 material, external atlas image."""
    nv = len(pos)
    if nv > 65535:
        raise ValueError("%s: %d vertices do not fit UNSIGNED_SHORT indices" % (path, nv))
    buf = bytearray()
    views, accs = [], []

    def add(data, target, ctype, typ, count, mn=None, mx=None):
        while len(buf) % 4:
            buf.append(0)
        views.append({"buffer": 0, "byteOffset": len(buf), "byteLength": len(data), "target": target})
        buf.extend(data)
        a = {"bufferView": len(views) - 1, "componentType": ctype, "count": count, "type": typ}
        if mn is not None:
            a["min"], a["max"] = mn, mx
        accs.append(a)

    fpos = [c for p in pos for c in p]
    pmin = [min(p[k] for p in pos) for k in range(3)]
    pmax = [max(p[k] for p in pos) for k in range(3)]
    # min/max must equal the float32-rounded data
    f32 = lambda x: struct.unpack("<f", struct.pack("<f", x))[0]  # noqa: E731
    add(struct.pack("<%df" % len(fpos), *fpos), 34962, 5126, "VEC3", nv, [f32(x) for x in pmin], [f32(x) for x in pmax])
    add(struct.pack("<%df" % (3 * nv), *[c for n in nrm for c in n]), 34962, 5126, "VEC3", nv)
    add(struct.pack("<%df" % (2 * nv), *[c for t in uv for c in t]), 34962, 5126, "VEC2", nv)
    add(struct.pack("<%dH" % len(idx), *idx), 34963, 5123, "SCALAR", len(idx), [min(idx)], [max(idx)])
    mat = {"name": "kit_" + category,
           "pbrMetallicRoughness": {"baseColorTexture": {"index": 0}, "metallicFactor": 0.0, "roughnessFactor": roughness}}
    if alpha_mask:
        mat.update({"alphaMode": "MASK", "alphaCutoff": 0.5, "doubleSided": True})
    gltf = {
        "asset": {"version": "2.0", "generator": "Virtual Cockpit kit (tools/assets, Blender 4.2.3 + glbutil)",
                  "copyright": "CC0 1.0 Universal - Virtual Cockpit scenery kit"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [{"name": name, "mesh": 0}],
        "meshes": [{"name": name, "primitives": [{"attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2},
                                                   "indices": 3, "material": 0, "mode": 4}]}],
        "materials": [mat],
        "textures": [{"sampler": 0, "source": 0}],
        "samplers": [{"magFilter": 9729, "minFilter": 9987, "wrapS": 33071, "wrapT": 33071}],
        "images": [{"name": category + "_atlas", "uri": ATLAS_URI.format(cat=category), "mimeType": "image/png"}],
        "accessors": accs,
        "bufferViews": views,
        "buffers": [{"byteLength": len(buf)}],
    }
    write_glb(path, gltf, bytes(buf))


def flatten_single(path, category, roughness, name=None, offset=(0.0, 0.0, 0.0), alpha_mask=None, yaw180=False):
    """Rewrite any GLB (e.g. Blender's multi-object, multi-material export with an embedded image) into
    the kit's single-mesh form. All node transforms are baked into the vertices, then 'offset' is added.
    alpha_mask: None = MASK if any source material is a *_cutout material or already MASK."""
    gltf, binc = read_glb(path)
    mats = gltf.get("materials", [])
    pos, nrm, uv, idx = [], [], [], []
    want_mask = False
    for mi, m in _world_mats(gltf):
        for prim in gltf["meshes"][mi]["primitives"]:
            if prim.get("mode", 4) != 4:
                raise ValueError("%s: non-triangle primitive" % path)
            if "material" in prim:
                mm = mats[prim["material"]]
                if mm.get("name", "").endswith("_cutout") or mm.get("alphaMode") == "MASK":
                    want_mask = True
            P = read_accessor(gltf, binc, prim["attributes"]["POSITION"])
            N = read_accessor(gltf, binc, prim["attributes"]["NORMAL"])
            T = read_accessor(gltf, binc, prim["attributes"]["TEXCOORD_0"])
            ind = read_accessor(gltf, binc, prim["indices"]) if "indices" in prim else list(range(len(P)))
            base = len(pos)
            sg = -1.0 if yaw180 else 1.0  # 180-degree turn about +Y: (x, y, z) -> (-x, y, -z)
            for p in P:
                q = _apply(m, list(p))
                pos.append([sg * q[0] + offset[0], q[1] + offset[1], sg * q[2] + offset[2]])
            for n in N:
                q = _xf_normal(m, n)
                nrm.append([sg * q[0], q[1], sg * q[2]])
            uv.extend([float(t[0]), float(t[1])] for t in T)
            idx.extend(base + i for i in ind)
    if alpha_mask is None:
        alpha_mask = want_mask
    if name is None:
        nodes = gltf.get("nodes", [])
        name = nodes[0].get("name", "mesh") if nodes else "mesh"
    build_single_glb(path, name, category, pos, nrm, uv, idx, alpha_mask, roughness)


def single_info(path):
    """For a flattened single-mesh GLB: (material dict, POSITION min, POSITION max)."""
    gltf, _ = read_glb(path)
    acc = gltf["accessors"][gltf["meshes"][0]["primitives"][0]["attributes"]["POSITION"]]
    return gltf["materials"][0], acc["min"], acc["max"]


def yaw180_single(path, category, roughness):
    gltf, _ = read_glb(path)
    flatten_single(path, category, roughness, name=gltf["nodes"][0]["name"], yaw180=True,
                   alpha_mask=gltf["materials"][0].get("alphaMode") == "MASK")


def translate_single(path, category, roughness, offset):
    gltf, _ = read_glb(path)
    mat = gltf["materials"][0]
    flatten_single(path, category, roughness, name=gltf["nodes"][0]["name"], offset=offset,
                   alpha_mask=mat.get("alphaMode") == "MASK")
