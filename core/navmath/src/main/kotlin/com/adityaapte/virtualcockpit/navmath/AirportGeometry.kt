package com.adityaapte.virtualcockpit.navmath

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Geometry for airport diagrams and generated approach graphics: a local metric projection,
 * runway layout from official threshold coordinates, label placement and scale bars.
 */

const val EARTH_RADIUS_M = 6_371_008.8

/** Point at [distM] along true bearing [brgDeg] from (lat, lon), on a sphere. */
fun destinationPoint(lat: Double, lon: Double, brgDeg: Double, distM: Double): GeoPoint {
    val d = distM / EARTH_RADIUS_M
    val b = Math.toRadians(brgDeg)
    val p1 = Math.toRadians(lat); val l1 = Math.toRadians(lon)
    val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b))
    val l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
    return GeoPoint(Math.toDegrees(p2), wrap180(Math.toDegrees(l2)))
}

fun distanceM(a: GeoPoint, b: GeoPoint) = distanceNm(a.lat, a.lon, b.lat, b.lon) * 1852.0

/**
 * Local east/north metres around an origin (azimuthal equidistant, accurate to a few centimetres
 * across an airport). x = east, y = north.
 */
class LocalProjection(val origin: GeoPoint) {
    private val k = cos(Math.toRadians(origin.lat))
    private val mPerDegLat = Math.toRadians(1.0) * EARTH_RADIUS_M

    fun toXY(p: GeoPoint): Pair<Double, Double> {
        if (p == origin) return 0.0 to 0.0
        val d = distanceM(origin, p)
        val b = Math.toRadians(initialBearingDeg(origin.lat, origin.lon, p.lat, p.lon))
        return d * sin(b) to d * cos(b)
    }

    fun toXY(lat: Double, lon: Double) = toXY(GeoPoint(lat, lon))

    /** Fast equirectangular version for drawing many vertices (error < 0.1 % within 10 km). */
    fun toXYFast(lat: Double, lon: Double): Pair<Double, Double> =
        (wrap180(lon - origin.lon) * mPerDegLat * k) to ((lat - origin.lat) * mPerDegLat)

    fun toGeo(x: Double, y: Double): GeoPoint {
        val d = hypot(x, y)
        if (d < 1e-6) return origin
        return destinationPoint(origin.lat, origin.lon, Math.toDegrees(atan2(x, y)), d)
    }
}

/** Position of [p] relative to a line through [origin] on true bearing [brgDeg]: along (ahead +) and cross (right +), metres. */
fun alongCrossM(origin: GeoPoint, brgDeg: Double, p: GeoPoint): Pair<Double, Double> {
    val d = distanceM(origin, p)
    if (d < 1e-6) return 0.0 to 0.0
    val rel = Math.toRadians(initialBearingDeg(origin.lat, origin.lon, p.lat, p.lon) - brgDeg)
    return d * cos(rel) to d * sin(rel)
}

/**
 * A physical runway strip built from the AIP thresholds and ends of both directions.
 * [endA]/[endB] are the pavement ends; [thrA]/[thrB] the (possibly displaced) landing thresholds.
 */
data class RunwayStrip(
    val desA: String, val desB: String,
    val endA: GeoPoint, val endB: GeoPoint,
    val thrA: GeoPoint, val thrB: GeoPoint,
    val trueBrgA: Double,
    val widthM: Double,
    val lengthM: Double,
    val displacedA: Double, val displacedB: Double,
)

/** Pairs reciprocal AD 2.12 runway directions (07 with 25, 09L with 27R) into strips. */
fun runwayStrips(runways: List<Ad2Runway>): List<RunwayStrip> {
    val used = HashSet<String>()
    val out = ArrayList<RunwayStrip>()
    for (a in runways) {
        if (a.designator in used) continue
        val b = runways.firstOrNull { it.designator == reciprocalDesignator(a.designator) } ?: continue
        val ta = a.threshold ?: continue
        val tb = b.threshold ?: continue
        used += a.designator; used += b.designator
        // Extreme points along the axis among all published coordinates.
        val pts = listOfNotNull(a.threshold, a.end, b.threshold, b.end)
        val axis = a.trueBearingDeg
        val along = pts.map { it to alongCrossM(ta, axis, it).first }
        val start = along.minBy { it.second }.first   // behind threshold A (pavement end where A begins)
        val stop = along.maxBy { it.second }.first
        val len = distanceM(start, stop)
        out += RunwayStrip(
            a.designator, b.designator, start, stop, ta, tb, axis,
            (a.widthM ?: b.widthM ?: 45).toDouble(), len,
            distanceM(start, ta), distanceM(stop, tb),
        )
    }
    return out
}

/** "07" -> "25", "09L" -> "27R", "18C" -> "36C". */
fun reciprocalDesignator(d: String): String {
    val n = d.take(2).toIntOrNull() ?: return d
    var r = (n + 18) % 36
    if (r == 0) r = 36
    val side = when (d.drop(2)) { "L" -> "R"; "R" -> "L"; else -> d.drop(2) }
    return r.toString().padStart(2, '0') + side
}

/** Text angle for a line segment on screen (degrees, y down) so the text is never upside down: (-90, 90]. */
fun uprightAngleDeg(dx: Double, dy: Double): Double {
    var a = Math.toDegrees(atan2(dy, dx))
    if (a > 90.0) a -= 180.0
    if (a <= -90.0) a += 180.0
    return a
}

/** Length of a polyline in its own units. */
fun polylineLength(pts: List<Pair<Double, Double>>): Double =
    pts.zipWithNext().sumOf { (a, b) -> hypot(b.first - a.first, b.second - a.second) }

/** Point and segment direction at [fraction] of a polyline's length: (x, y, dx, dy). */
fun pointAlong(pts: List<Pair<Double, Double>>, fraction: Double): DoubleArray {
    val total = polylineLength(pts)
    var target = total * fraction.coerceIn(0.0, 1.0)
    for ((a, b) in pts.zipWithNext()) {
        val seg = hypot(b.first - a.first, b.second - a.second)
        if (seg <= 0.0) continue
        if (target <= seg) {
            val t = target / seg
            return doubleArrayOf(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t, b.first - a.first, b.second - a.second)
        }
        target -= seg
    }
    val a = pts[pts.size - 2]; val b = pts.last()
    return doubleArrayOf(b.first, b.second, b.first - a.first, b.second - a.second)
}

/** Signed area (shoelace; positive = counter-clockwise in x-right/y-up). */
fun polygonArea(pts: List<Pair<Double, Double>>): Double {
    var s = 0.0
    for (i in pts.indices) {
        val (x1, y1) = pts[i]; val (x2, y2) = pts[(i + 1) % pts.size]
        s += x1 * y2 - x2 * y1
    }
    return s / 2.0
}

/** Area centroid of a simple polygon (falls back to the vertex mean when degenerate). */
fun polygonCentroid(pts: List<Pair<Double, Double>>): Pair<Double, Double> {
    val a = polygonArea(pts)
    if (abs(a) < 1e-9) return pts.sumOf { it.first } / pts.size to pts.sumOf { it.second } / pts.size
    var cx = 0.0; var cy = 0.0
    for (i in pts.indices) {
        val (x1, y1) = pts[i]; val (x2, y2) = pts[(i + 1) % pts.size]
        val f = x1 * y2 - x2 * y1
        cx += (x1 + x2) * f; cy += (y1 + y2) * f
    }
    return cx / (6 * a) to cy / (6 * a)
}

/** Direction (degrees, atan2(dx, dy) convention = bearing in x-east/y-north) of the polyline segment nearest to (x, y), and the distance to it. */
fun nearestSegmentBearing(x: Double, y: Double, lines: List<List<Pair<Double, Double>>>): Pair<Double, Double>? {
    var best: Pair<Double, Double>? = null
    for (l in lines) for ((a, b) in l.zipWithNext()) {
        val vx = b.first - a.first; val vy = b.second - a.second
        val len2 = vx * vx + vy * vy
        if (len2 <= 0) continue
        val t = (((x - a.first) * vx + (y - a.second) * vy) / len2).coerceIn(0.0, 1.0)
        val d = hypot(a.first + vx * t - x, a.second + vy * t - y)
        if (best == null || d < best.second) best = wrap360(Math.toDegrees(atan2(vx, vy))) to d
    }
    return best
}

/** Largest 1-2-5 step value not exceeding [maxValue] (for scale bars): 730 -> 500, 1900 -> 1000. */
fun niceStep(maxValue: Double): Double {
    if (maxValue <= 0) return 0.0
    val p = 10.0.pow(floor(log10(maxValue)))
    val m = maxValue / p
    return p * when { m >= 5 -> 5.0; m >= 2 -> 2.0; else -> 1.0 }
}

/** Axis-aligned rectangle overlap, for label collision tests. */
fun rectsOverlap(a: DoubleArray, b: DoubleArray): Boolean =
    a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]

/** Straight-line (3-D) distance in metres between two points with heights above the sphere (ECEF). */
fun slantRangeM(a: GeoPoint, hA: Double, b: GeoPoint, hB: Double): Double {
    fun ecef(p: GeoPoint, h: Double): DoubleArray {
        val r = EARTH_RADIUS_M + h
        val la = Math.toRadians(p.lat); val lo = Math.toRadians(p.lon)
        return doubleArrayOf(r * cos(la) * cos(lo), r * cos(la) * sin(lo), r * sin(la))
    }
    val x = ecef(a, hA); val y = ecef(b, hB)
    return sqrt((x[0] - y[0]).pow(2) + (x[1] - y[1]).pow(2) + (x[2] - y[2]).pow(2))
}
