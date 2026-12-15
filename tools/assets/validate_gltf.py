"""Strict glTF profile check for the scenery kit, parsing the GLB container and JSON chunk directly
(raw struct parse, standard library only).

  python3 tools/assets/validate_gltf.py [file.glb ...]     # default: every .glb under assets/kit/

Rules (integrator spec, Dec 2026):
  * glTF 2.0 binary; magic/version/length/chunk layout valid; BIN chunk covers buffers[0].byteLength
  * exactly 1 mesh with exactly 1 primitive, mode TRIANGLES (4)
  * attributes exactly POSITION, NORMAL, TEXCOORD_0 - all float32 (5126), VEC3/VEC3/VEC2
  * indices present, UNSIGNED_SHORT (5123), SCALAR, count % 3 == 0, every index < vertex count
  * no extensions anywhere (extensionsUsed/Required or any "extensions" object), no Draco/meshopt,
    no animations, skins, morph targets, cameras; no COLOR_*, TANGENT, TEXCOORD_1, JOINTS/WEIGHTS
  * exactly 1 material; at most 1 texture/sampler/image
  * every node has an identity transform (no translation/rotation/scale/matrix); the scene has a
    single root node carrying the mesh; no other nodes
  * images use a relative uri that resolves to an existing PNG; no image bufferView, no data: URIs
  * buffers: exactly one, embedded (no uri)
  * POSITION has min/max that match the data; min y >= -0.001 (nothing below ground)
  * normals unit length, all values finite
Exit status 1 on any failure. CC0 1.0 - see assets/kit/LICENSE.
"""
import json
import math
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
KIT = os.path.abspath(os.path.join(HERE, "..", "..", "assets", "kit"))
FMT = {5120: "b", 5121: "B", 5122: "h", 5123: "H", 5125: "I", 5126: "f"}
NCOMP = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}
IDENTITY = {"translation": [0, 0, 0], "rotation": [0, 0, 0, 1], "scale": [1, 1, 1],
            "matrix": [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]}


def parse_glb(path):
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 20:
        raise ValueError("file too short")
    magic, ver, length = struct.unpack_from("<4sII", data, 0)
    if magic != b"glTF":
        raise ValueError("bad magic %r" % magic)
    if ver != 2:
        raise ValueError("container version %d != 2" % ver)
    if length != len(data):
        raise ValueError("header length %d != file size %d" % (length, len(data)))
    off, chunks = 12, []
    while off < length:
        clen, ctype = struct.unpack_from("<I4s", data, off)
        if clen % 4:
            raise ValueError("chunk %r length %d not 4-byte aligned" % (ctype, clen))
        chunks.append((ctype, data[off + 8:off + 8 + clen]))
        off += 8 + clen
    if off != length:
        raise ValueError("chunks overrun the file")
    if not chunks or chunks[0][0] != b"JSON":
        raise ValueError("first chunk is not JSON")
    if len(chunks) > 2 or (len(chunks) == 2 and chunks[1][0] != b"BIN\x00"):
        raise ValueError("unexpected chunks %s" % [c[0] for c in chunks])
    gltf = json.loads(chunks[0][1].decode("utf-8"))
    return gltf, (chunks[1][1] if len(chunks) == 2 else b"")


def _has_key(o, key):
    if isinstance(o, dict):
        return key in o or any(_has_key(v, key) for v in o.values())
    if isinstance(o, list):
        return any(_has_key(v, key) for v in o)
    return False


def _read(gltf, binc, ai):
    acc = gltf["accessors"][ai]
    bv = gltf["bufferViews"][acc["bufferView"]]
    fmt, n = FMT[acc["componentType"]], NCOMP[acc["type"]]
    size = struct.calcsize("<" + fmt) * n
    stride = bv.get("byteStride") or size
    base = bv.get("byteOffset", 0) + acc.get("byteOffset", 0)
    end = base + stride * (acc["count"] - 1) + size if acc["count"] else base
    if end > bv.get("byteOffset", 0) + bv["byteLength"] or end > len(binc):
        raise ValueError("accessor %d overruns its bufferView/BIN chunk" % ai)
    return [struct.unpack_from("<" + fmt * n, binc, base + i * stride) for i in range(acc["count"])]


def check_file(path):
    errs = []
    E = errs.append
    try:
        g, binc = parse_glb(path)
    except Exception as e:  # noqa: BLE001
        return ["container: %s" % e], None
    if g.get("asset", {}).get("version") != "2.0":
        E("asset.version is %r, not '2.0'" % g.get("asset", {}).get("version"))
    for k in ("extensionsUsed", "extensionsRequired"):
        if g.get(k):
            E("%s = %s" % (k, g[k]))
    if _has_key(g, "extensions"):
        E("an 'extensions' object is present")
    for k in ("animations", "skins", "cameras"):
        if g.get(k):
            E("has %s" % k)
    meshes = g.get("meshes", [])
    if len(meshes) != 1:
        E("%d meshes (need exactly 1)" % len(meshes))
    prims = meshes[0].get("primitives", []) if meshes else []
    if len(prims) != 1:
        E("%d primitives (need exactly 1)" % len(prims))
    info = None
    if meshes and prims:
        if "weights" in meshes[0]:
            E("mesh has morph weights")
        p = prims[0]
        if p.get("mode", 4) != 4:
            E("primitive mode %s != TRIANGLES" % p.get("mode"))
        if "targets" in p:
            E("primitive has morph targets")
        attrs = p.get("attributes", {})
        if set(attrs) != {"POSITION", "NORMAL", "TEXCOORD_0"}:
            E("attributes %s (need exactly POSITION, NORMAL, TEXCOORD_0)" % sorted(attrs))
        want = {"POSITION": "VEC3", "NORMAL": "VEC3", "TEXCOORD_0": "VEC2"}
        for k, typ in want.items():
            if k in attrs:
                a = g["accessors"][attrs[k]]
                if a.get("componentType") != 5126 or a.get("type") != typ or a.get("normalized"):
                    E("%s is %s/%s, need float32 %s" % (k, a.get("componentType"), a.get("type"), typ))
                if "sparse" in a:
                    E("%s uses a sparse accessor" % k)
        if "indices" not in p:
            E("no indices")
        else:
            ia = g["accessors"][p["indices"]]
            if ia.get("componentType") != 5123 or ia.get("type") != "SCALAR":
                E("indices are %s/%s, need UNSIGNED_SHORT (5123) SCALAR" % (ia.get("componentType"), ia.get("type")))
        if len(g.get("materials", [])) != 1 or p.get("material") != 0:
            E("%d materials / primitive material %s (need exactly 1, index 0)" % (len(g.get("materials", [])), p.get("material")))
        if not errs:
            try:
                P = _read(g, binc, attrs["POSITION"])
                N = _read(g, binc, attrs["NORMAL"])
                T = _read(g, binc, attrs["TEXCOORD_0"])
                I = [i[0] for i in _read(g, binc, p["indices"])]
                nv = len(P)
                if len(N) != nv or len(T) != nv:
                    E("attribute counts differ (%d/%d/%d)" % (nv, len(N), len(T)))
                if len(I) % 3:
                    E("index count %d not a multiple of 3" % len(I))
                if I and max(I) >= nv:
                    E("index %d >= vertex count %d" % (max(I), nv))
                vals = [x for v in P + N + T for x in v]
                if not all(math.isfinite(x) for x in vals):
                    E("non-finite vertex data")
                bad_n = sum(1 for n in N if abs(math.sqrt(n[0] ** 2 + n[1] ** 2 + n[2] ** 2) - 1) > 1e-3)
                if bad_n:
                    E("%d normals are not unit length" % bad_n)
                lo = [min(v[k] for v in P) for k in range(3)]
                hi = [max(v[k] for v in P) for k in range(3)]
                pa = g["accessors"][attrs["POSITION"]]
                if "min" not in pa or "max" not in pa:
                    E("POSITION accessor lacks min/max")
                elif any(abs(pa["min"][k] - lo[k]) > 1e-5 or abs(pa["max"][k] - hi[k]) > 1e-5 for k in range(3)):
                    E("POSITION min/max do not match the data")
                if lo[1] < -0.001:
                    E("geometry below ground: min y = %.4f" % lo[1])
                info = {"tris": len(I) // 3, "verts": nv, "min": lo, "max": hi}
            except Exception as e:  # noqa: BLE001
                E("data read failed: %s" % e)
    nodes = g.get("nodes", [])
    scenes = g.get("scenes", [])
    if len(nodes) != 1:
        E("%d nodes (need a single root node)" % len(nodes))
    for i, n in enumerate(nodes):
        for k, ident in IDENTITY.items():
            if k in n and [float(x) for x in n[k]] != [float(x) for x in ident]:
                E("node %d has a non-identity %s" % (i, k))
        if "children" in n or "skin" in n or "camera" in n:
            E("node %d has children/skin/camera" % i)
    if len(scenes) != 1 or scenes[0].get("nodes") != [0] or (nodes and nodes[0].get("mesh") != 0):
        E("scene must be exactly one root node 0 carrying mesh 0")
    imgs = g.get("images", [])
    if len(imgs) > 1 or len(g.get("textures", [])) > 1 or len(g.get("samplers", [])) > 1:
        E("more than one image/texture/sampler")
    for im in imgs:
        uri = im.get("uri")
        if "bufferView" in im or not uri:
            E("image is embedded (bufferView) or has no uri")
        elif uri.startswith("data:") or "://" in uri or os.path.isabs(uri):
            E("image uri %r is not a relative file path" % uri)
        else:
            tgt = os.path.normpath(os.path.join(os.path.dirname(path), uri))
            if not os.path.isfile(tgt):
                E("image uri %r does not resolve (%s)" % (uri, tgt))
            else:
                with open(tgt, "rb") as f:
                    if f.read(8) != b"\x89PNG\r\n\x1a\n":
                        E("image uri %r is not a PNG" % uri)
    bufs = g.get("buffers", [])
    if len(bufs) != 1 or "uri" in bufs[0]:
        E("need exactly one embedded buffer")
    elif bufs[0]["byteLength"] > len(binc) or len(binc) - bufs[0]["byteLength"] > 3:
        E("buffer byteLength %d vs BIN chunk %d" % (bufs[0]["byteLength"], len(binc)))
    used_bv = {a["bufferView"] for a in g.get("accessors", []) if "bufferView" in a}
    if len(used_bv) != len(g.get("bufferViews", [])):
        E("unreferenced bufferViews (possible embedded image data)")
    return errs, info


def main(paths):
    if not paths:
        for root, _, files in os.walk(KIT):
            paths += [os.path.join(root, f) for f in sorted(files) if f.endswith(".glb")]
    bad = 0
    for p in sorted(paths):
        errs, _ = check_file(p)
        for e in errs:
            print("FAIL %s: %s" % (os.path.relpath(p, KIT), e))
        bad += bool(errs)
    print("validate_gltf: %d files checked, %d failed" % (len(paths), bad))
    return bad


if __name__ == "__main__":
    sys.exit(1 if main(sys.argv[1:]) else 0)
