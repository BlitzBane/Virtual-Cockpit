package com.adityaapte.virtualcockpit

import android.content.Context
import android.graphics.Bitmap
import com.adityaapte.virtualcockpit.navmath.AirportMesh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Trees from the satellite imagery already on the phone (no download): wooded pixels of the Sentinel-2 cells are
 * dark green, so a jittered 14 m grid around the airport gets a tree where the image is wooded and a scattered one
 * where it is green. OSM woods came only from live Overpass, which failed on the Fold (build 288: 502 and HTML
 * error pages), so trees read 0.
 */
object SatTrees {
    private const val STEP = 14.0

    /**
     * Trees within [radiusM] of ([lat0], [lon0]) in its local frame (x east, z south), on [ground], never within
     * 150 m of a runway or on pavement-coloured pixels; at most [max], nearest first.
     */
    fun scatter(ctx: Context, lat0: Double, lon0: Double, radiusM: Double, runways: List<List<Pair<Double, Double>>>,
                ground: (Double, Double) -> Double?, max: Int): List<AirportMesh.Prop> {
        val mx = 111_320.0 * cos(Math.toRadians(lat0)); val mz = 110_574.0
        val gy: (Double, Double) -> Double = { x, z -> ground(lat0 - z / mz, lon0 + x / mx) ?: 0.0 }
        val rw = runways.map { r -> r.map { (la, lo) -> (lo - lon0) * mx to -(la - lat0) * mz } }
        // Detail cells (1/8 degree, ~14 m a pixel) where the Flight Pack fetched them, else the 1-degree cells.
        val cache = HashMap<Pair<Int, Int>, Bitmap?>()
        fun pixel(la: Double, lo: Double): Int? {
            val dy = floor(la * 8).toInt(); val dx = floor(lo * 8).toInt()
            val d = cache.getOrPut(dy to dx) { SatStore.bitmap(ctx, dy, Math.floorMod(dx + 1440, 2880) - 1440, 1, SatStore.DETAIL) }
            if (d != null) {
                val px = ((lo * 8 - dx) * d.width).toInt().coerceIn(0, d.width - 1)
                val py = ((dy + 1 - la * 8) * d.height).toInt().coerceIn(0, d.height - 1)
                return d.getPixel(px, py)
            }
            val by = floor(la).toInt(); val bx = floor(lo).toInt()
            val b = cache.getOrPut(by * 10_000 + 5000 to bx) { SatStore.bitmap(ctx, by, Math.floorMod(bx + 180, 360) - 180) } ?: return null
            return b.getPixel(((lo - bx) * b.width).toInt().coerceIn(0, b.width - 1), ((by + 1 - la) * b.height).toInt().coerceIn(0, b.height - 1))
        }
        val out = ArrayList<AirportMesh.Prop>()
        try {
            val n = (radiusM / STEP).toInt()
            for (i in -n..n) for (j in -n..n) {
                val gx = i * STEP; val gz = j * STEP
                if (gx * gx + gz * gz > radiusM * radiusM) continue
                val h = hash(gx, gz)
                val x = gx + (h - 0.5) * STEP * 0.8; val z = gz + (hash(gz, gx) - 0.5) * STEP * 0.8
                val c = pixel(lat0 - z / mz, lon0 + x / mx) ?: continue
                // Red and blue are swapped in the cells (SatStore); the greenness test treats them alike.
                val r = (c shr 16 and 255) / 255.0; val g = (c shr 8 and 255) / 255.0; val b = (c and 255) / 255.0
                val lum = 0.299 * r + 0.587 * g + 0.114 * b
                if (lum < 0.02) continue                                  // no data (sea, masked)
                val greenness = g - maxOf(r, b)
                val p = when {
                    greenness > 0.01 && lum < 0.2 -> 0.75                 // woods: dark green canopy
                    greenness > 0.02 && lum < 0.32 -> 0.15                // green: scattered trees
                    else -> 0.0
                }
                if (p == 0.0 || hash(x, z + 7.0) > p) continue
                if (rw.any { l -> l.zipWithNext().any { (a, bb) -> seg(x, z, a, bb) < 150.0 } }) continue
                out += AirportMesh.tree(x, z, lat0, gy)
            }
        } finally { cache.values.forEach { it?.recycle() } }
        return out.sortedBy { hypot(it.x, it.z) }.take(max)
    }

    private fun hash(a: Double, b: Double): Double {
        var h = (a * 73856093.0).toLong() xor (b * 19349663.0).toLong()
        h = (h xor (h ushr 33)) * -0xae502812aa7333L; h = h xor (h ushr 33)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun seg(px: Double, pz: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dx = b.first - a.first; val dz = b.second - a.second; val l2 = dx * dx + dz * dz
        val t = if (l2 == 0.0) 0.0 else (((px - a.first) * dx + (pz - a.second) * dz) / l2).coerceIn(0.0, 1.0)
        return hypot(px - a.first - t * dx, pz - a.second - t * dz)
    }
}
