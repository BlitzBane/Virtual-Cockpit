package com.adityaapte.virtualcockpit.navmath

/** A named area (FIR, country...) as polygons; each polygon is rings of (lon, lat) pairs, outer first. */
class Region(val id: String, val name: String, val polygons: List<List<DoubleArray>>) {
    // Bounding box for quick rejection.
    private val minLon: Double; private val maxLon: Double; private val minLat: Double; private val maxLat: Double
    init {
        var a = Double.MAX_VALUE; var b = -Double.MAX_VALUE; var c = Double.MAX_VALUE; var d = -Double.MAX_VALUE
        polygons.forEach { p -> p.firstOrNull()?.let { r -> for (i in r.indices step 2) { a = minOf(a, r[i]); b = maxOf(b, r[i]); c = minOf(c, r[i + 1]); d = maxOf(d, r[i + 1]) } } }
        minLon = a; maxLon = b; minLat = c; maxLat = d
    }
    /** Bounding-box area in square degrees (used to prefer the smaller of overlapping regions). */
    val boxArea: Double get() = (maxLon - minLon) * (maxLat - minLat)

    fun contains(lat: Double, lon: Double): Boolean {
        if (lat < minLat || lat > maxLat || lon < minLon || lon > maxLon) return false
        return polygons.any { rings -> rings.fold(false) { inside, r -> if (inRing(r, lat, lon)) !inside else inside } }
    }

    private fun inRing(r: DoubleArray, lat: Double, lon: Double): Boolean {
        var c = false
        val n = r.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = r[2 * i]; val yi = r[2 * i + 1]; val xj = r[2 * j]; val yj = r[2 * j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }
}

object Regions {
    /** Smallest region containing the point (sub-areas beat their parents). */
    fun at(regions: List<Region>, lat: Double, lon: Double): Region? =
        regions.filter { it.contains(lat, lon) }.minByOrNull { it.boxArea }

    data class Crossing(val alongNm: Double, val from: Region?, val to: Region?, val lat: Double, val lon: Double)

    /**
     * Region changes along a polyline of (lat, lon) points, sampled every [stepNm] and refined by
     * bisection to ~0.5 NM. Distances are along the polyline from its first point.
     */
    fun crossings(regions: List<Region>, pts: List<Pair<Double, Double>>, stepNm: Double = 5.0): List<Crossing> {
        val out = mutableListOf<Crossing>()
        var along = 0.0
        var prevRegion: Region? = pts.firstOrNull()?.let { at(regions, it.first, it.second) }
        for (i in 0 until pts.size - 1) {
            val (la1, lo1) = pts[i]; val (la2, lo2) = pts[i + 1]
            val len = distanceNm(la1, lo1, la2, lo2)
            val n = kotlin.math.max(1, kotlin.math.ceil(len / stepNm).toInt())
            var f0 = 0.0
            for (k in 1..n) {
                val f1 = k.toDouble() / n
                val (la, lo) = intermediatePoint(la1, lo1, la2, lo2, f1)
                val r = at(regions, la, lo)
                if (r?.id != prevRegion?.id) {
                    var a = f0; var b = f1
                    while ((b - a) * len > 0.5) {
                        val m = (a + b) / 2
                        val (ml, mo) = intermediatePoint(la1, lo1, la2, lo2, m)
                        if (at(regions, ml, mo)?.id == prevRegion?.id) a = m else b = m
                    }
                    val (cl, co) = intermediatePoint(la1, lo1, la2, lo2, b)
                    out += Crossing(along + b * len, prevRegion, r, cl, co)
                    prevRegion = r
                }
                f0 = f1
            }
            along += len
        }
        return clean(out)
    }

    /**
     * Tidies raw crossings: regions without an id count as "no FIR"; a dip out of a region and back
     * within [sliverNm] (gaps and overlaps between neighbouring polygons) is dropped; repeats merge.
     */
    fun clean(raw: List<Crossing>, sliverNm: Double = 25.0, holeNm: Double = 600.0): List<Crossing> {
        // An id without letters (VAT-Spy helper shapes such as "4457") is not a FIR: count it as "no FIR".
        fun key(r: Region?) = r?.id?.takeIf { it.isNotBlank() && it.any(Char::isLetter) }
        val c = raw.map { if (key(it.to) == null && it.to != null) it.copy(to = null) else it }.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            var i = 0
            while (i < c.size - 1) {
                val a = c[i]; val b = c[i + 1]
                if (b.alongNm - a.alongNm < sliverNm && key(b.to) == key(a.from)) { c.removeAt(i + 1); c.removeAt(i); changed = true; continue }
                i++
            }
        }
        // A stretch with no FIR polygon between two FIRs (VAT-Spy leaves holes where it only has
        // sub-sectors, e.g. between Bodo Oceanic and Reykjavik) is not a real boundary: X -> none -> Y
        // becomes X -> Y at the first crossing when the hole is under [holeNm].
        var i = 0
        while (i < c.size - 1) {
            val a = c[i]; val b = c[i + 1]
            if (key(a.to) == null && key(a.from) != null && key(b.to) != null && b.alongNm - a.alongNm < holeNm) {
                c[i] = a.copy(to = b.to); c.removeAt(i + 1); continue
            }
            i++
        }
        val out = mutableListOf<Crossing>()
        for (x in c) {
            val prevTo = out.lastOrNull()?.to
            if (out.isNotEmpty() && key(prevTo) == key(x.to)) continue
            out += x
        }
        return out
    }
}
