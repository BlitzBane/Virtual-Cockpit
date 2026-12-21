package com.adityaapte.virtualcockpit.navmath

import java.io.DataInputStream
import kotlin.math.floor

/**
 * EGM96 geoid height N (metres above the WGS84 ellipsoid), for MSL = ellipsoid height - N.
 *
 * Android gives MSL altitude only from API 34 (Location.getMslAltitudeMeters); on Android 10-13 a GPS fix
 * carries the ellipsoid height alone, which is off from MSL by -106..+85 m worldwide (about -92 m at
 * Chennai). Grid: 1 degree, rows 90N..90S, columns 0E..359E, centimetres, sampled from GeographicLib's
 * egm96-15 (EGM96 is public domain, NGA). Bilinear interpolation; error under 2 m in most places.
 */
object Geoid {
    private class Grid(val rows: Int, val cols: Int, val cm: ShortArray)

    private val grid: Grid? by lazy {
        runCatching {
            val s = Geoid::class.java.getResourceAsStream("/geoid/egm96_1deg.bin") ?: return@runCatching null
            DataInputStream(s.buffered()).use { inp ->
                val rows = inp.readUnsignedShort(); val cols = inp.readUnsignedShort()
                val a = ShortArray(rows * cols) { inp.readShort() }
                Grid(rows, cols, a)
            }
        }.getOrNull()
    }

    /** True when the grid loaded (the resource is packaged). */
    val available: Boolean get() = grid != null

    /** Geoid height N in metres at [latDeg], [lonDeg], or null when the grid is missing. */
    fun undulationM(latDeg: Double, lonDeg: Double): Double? {
        val g = grid ?: return null
        val y = (90.0 - latDeg.coerceIn(-90.0, 90.0))
        val x = ((lonDeg % 360.0) + 360.0) % 360.0
        val r0 = floor(y).toInt().coerceIn(0, g.rows - 2)
        val c0 = floor(x).toInt() % g.cols
        val c1 = (c0 + 1) % g.cols
        val fy = y - r0; val fx = x - floor(x)
        fun v(r: Int, c: Int) = g.cm[r * g.cols + c] / 100.0
        val top = v(r0, c0) * (1 - fx) + v(r0, c1) * fx
        val bot = v(r0 + 1, c0) * (1 - fx) + v(r0 + 1, c1) * fx
        return top * (1 - fy) + bot * fy
    }

    /** MSL altitude from a WGS84 ellipsoid height, or null when the grid is missing. */
    fun mslFromEllipsoidM(ellipsoidM: Double, latDeg: Double, lonDeg: Double): Double? =
        undulationM(latDeg, lonDeg)?.let { ellipsoidM - it }
}
