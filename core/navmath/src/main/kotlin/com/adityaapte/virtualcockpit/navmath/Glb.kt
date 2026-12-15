package com.adityaapte.virtualcockpit.navmath

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal glTF 2.0 binary (.glb) reader for the scenery kit: one mesh, one TRIANGLES primitive with
 * POSITION / NORMAL / TEXCOORD_0 (float32) and UNSIGNED_SHORT or UNSIGNED_INT indices. No extensions.
 * Returns interleaved vertices (x y z, nx ny nz, u v = [STRIDE] floats) and indices; the image uri is
 * passed through (the kit references an external category atlas).
 */
object Glb {
    const val STRIDE = 8

    class Mesh(val verts: FloatArray, val idx: IntArray, val imageUri: String?, val min: FloatArray, val max: FloatArray) {
        val vertexCount get() = verts.size / STRIDE
    }

    fun parse(bytes: ByteArray): Mesh {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(0) == 0x46546C67) { "not a GLB" }           // "glTF"
        require(b.getInt(4) == 2) { "glTF version ${b.getInt(4)}" }
        var off = 12
        var json: JSONObject? = null
        var binOff = -1; var binLen = 0
        while (off + 8 <= bytes.size) {
            val len = b.getInt(off); val type = b.getInt(off + 4)
            when (type) {
                0x4E4F534A -> json = JSONObject(String(bytes, off + 8, len, Charsets.UTF_8))   // JSON
                0x004E4942 -> { binOff = off + 8; binLen = len }                                  // BIN
            }
            off += 8 + len
        }
        val j = json ?: error("GLB without JSON")
        require(binOff >= 0) { "GLB without BIN" }
        val prim = j.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0)
        require(prim.optInt("mode", 4) == 4) { "not TRIANGLES" }
        val attrs = prim.getJSONObject("attributes")
        val accessors = j.getJSONArray("accessors"); val views = j.getJSONArray("bufferViews")

        fun floats(acc: Int, comps: Int): FloatArray {
            val a = accessors.getJSONObject(acc)
            require(a.getInt("componentType") == 5126) { "accessor $acc not float" }
            val v = views.getJSONObject(a.getInt("bufferView"))
            val n = a.getInt("count")
            val start = binOff + v.optInt("byteOffset", 0) + a.optInt("byteOffset", 0)
            val stride = v.optInt("byteStride", 0).takeIf { it > 0 } ?: (comps * 4)
            require(start + (n - 1) * stride + comps * 4 <= binOff + binLen) { "accessor $acc out of range" }
            return FloatArray(n * comps) { i -> b.getFloat(start + (i / comps) * stride + (i % comps) * 4) }
        }
        val pos = floats(attrs.getInt("POSITION"), 3)
        val n = pos.size / 3
        val nrm = if (attrs.has("NORMAL")) floats(attrs.getInt("NORMAL"), 3) else FloatArray(n * 3) { if (it % 3 == 1) 1f else 0f }
        val uv = if (attrs.has("TEXCOORD_0")) floats(attrs.getInt("TEXCOORD_0"), 2) else FloatArray(n * 2)
        val verts = FloatArray(n * STRIDE)
        for (i in 0 until n) {
            val o = i * STRIDE
            verts[o] = pos[i * 3]; verts[o + 1] = pos[i * 3 + 1]; verts[o + 2] = pos[i * 3 + 2]
            verts[o + 3] = nrm[i * 3]; verts[o + 4] = nrm[i * 3 + 1]; verts[o + 5] = nrm[i * 3 + 2]
            verts[o + 6] = uv[i * 2]; verts[o + 7] = uv[i * 2 + 1]
        }
        val idx = if (prim.has("indices")) {
            val a = accessors.getJSONObject(prim.getInt("indices"))
            val v = views.getJSONObject(a.getInt("bufferView"))
            val cnt = a.getInt("count")
            val start = binOff + v.optInt("byteOffset", 0) + a.optInt("byteOffset", 0)
            when (a.getInt("componentType")) {
                5123 -> IntArray(cnt) { b.getShort(start + it * 2).toInt() and 0xFFFF }
                5125 -> IntArray(cnt) { b.getInt(start + it * 4) }
                5121 -> IntArray(cnt) { bytes[start + it].toInt() and 0xFF }
                else -> error("index type")
            }
        } else IntArray(n) { it }
        require(idx.all { it in 0 until n }) { "index out of range" }
        val img = j.optJSONArray("images")?.optJSONObject(0)?.optString("uri")?.ifBlank { null }
        val mn = FloatArray(3) { Float.MAX_VALUE }; val mx = FloatArray(3) { -Float.MAX_VALUE }
        for (i in 0 until n) for (k in 0..2) { mn[k] = minOf(mn[k], pos[i * 3 + k]); mx[k] = maxOf(mx[k], pos[i * 3 + k]) }
        return Mesh(verts, idx, img, mn, mx)
    }
}
