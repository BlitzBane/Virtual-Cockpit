package com.adityaapte.virtualcockpit.navmath

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Great-circle distance in nautical miles (haversine). */
fun distanceNm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = Math.toRadians(lat2 - lat1)
    val dl = Math.toRadians(lon2 - lon1)
    val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
    return EARTH_RADIUS_NM * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
}

/** Initial great-circle bearing (true), degrees [0, 360). */
fun initialBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dl = Math.toRadians(lon2 - lon1)
    val y = sin(dl) * cos(p2)
    val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
    return wrap360(Math.toDegrees(atan2(y, x)))
}

/**
 * Signed cross-track distance (NM) of the current position from the great circle from -> to.
 * Positive = aircraft RIGHT of the desired track.
 */
fun crossTrackNm(
    curLat: Double, curLon: Double,
    fromLat: Double, fromLon: Double,
    toLat: Double, toLon: Double
): Double {
    val d13 = distanceNm(fromLat, fromLon, curLat, curLon) / EARTH_RADIUS_NM
    val t13 = Math.toRadians(initialBearingDeg(fromLat, fromLon, curLat, curLon))
    val t12 = Math.toRadians(initialBearingDeg(fromLat, fromLon, toLat, toLon))
    return asin(sin(d13) * sin(t13 - t12)) * EARTH_RADIUS_NM
}

/**
 * CDI deflection in dots (+-5). The needle points TOWARD the course line:
 * aircraft left of course (xte < 0) gives positive (right) deflection.
 */
fun cdiDotsFromXteNm(xteNm: Double, fullScaleNm: Double = 2.0): Double =
    (-(xteNm / fullScaleNm) * 5.0).coerceIn(-5.0, 5.0)

/** Below this ground speed (taxi, walking, GPS jitter) a time-to-go is meaningless. */
const val ETA_MIN_GS_KT = 30.0

/** ETE as "hh:mm" for a distance at a ground speed, or "—" when too slow to be meaningful. */
fun formatEta(distNm: Double, speedKt: Double?): String {
    if (speedKt == null || speedKt < ETA_MIN_GS_KT) return "—"
    val minutes = ((distNm / speedKt) * 60.0).roundToInt().coerceAtLeast(0)
    return "%02d:%02d".format(java.util.Locale.US, minutes / 60, minutes % 60)
}

/** Point a fraction [0, 1] of the way along the great circle from (lat1, lon1) to (lat2, lon2). */
fun intermediatePoint(lat1: Double, lon1: Double, lat2: Double, lon2: Double, fraction: Double): Pair<Double, Double> {
    val d = distanceNm(lat1, lon1, lat2, lon2) / EARTH_RADIUS_NM
    if (d < 1e-9) return lat1 to lon1
    val p1 = Math.toRadians(lat1); val l1 = Math.toRadians(lon1)
    val p2 = Math.toRadians(lat2); val l2 = Math.toRadians(lon2)
    val a = sin((1 - fraction) * d) / sin(d)
    val b = sin(fraction * d) / sin(d)
    val x = a * cos(p1) * cos(l1) + b * cos(p2) * cos(l2)
    val y = a * cos(p1) * sin(l1) + b * cos(p2) * sin(l2)
    val z = a * sin(p1) + b * sin(p2)
    return Math.toDegrees(atan2(z, sqrt(x * x + y * y))) to Math.toDegrees(atan2(y, x))
}

/** Along-track distance (NM) from `from` to the point abeam the current position, on the great circle from -> to. */
fun alongTrackNm(
    curLat: Double, curLon: Double,
    fromLat: Double, fromLon: Double,
    toLat: Double, toLon: Double
): Double {
    val d13 = distanceNm(fromLat, fromLon, curLat, curLon) / EARTH_RADIUS_NM
    val t13 = Math.toRadians(initialBearingDeg(fromLat, fromLon, curLat, curLon))
    val t12 = Math.toRadians(initialBearingDeg(fromLat, fromLon, toLat, toLon))
    val dxt = asin(sin(d13) * sin(t13 - t12))
    val c = (cos(d13) / cos(dxt)).coerceIn(-1.0, 1.0)
    val dat = kotlin.math.acos(c)
    return (if (cos(t13 - t12) < 0) -dat else dat) * EARTH_RADIUS_NM
}

/**
 * Desired track (TRUE) at the current position: the course of the great circle from -> to at the
 * point abeam the aircraft. On a long leg this drifts a lot from the initial course, so the CDI
 * must use this, not the course at departure.
 */
fun desiredTrackDeg(
    curLat: Double, curLon: Double,
    fromLat: Double, fromLon: Double,
    toLat: Double, toLon: Double
): Double {
    val total = distanceNm(fromLat, fromLon, toLat, toLon)
    if (total < 0.05) return initialBearingDeg(curLat, curLon, toLat, toLon)
    val f = (alongTrackNm(curLat, curLon, fromLat, fromLon, toLat, toLon) / total).coerceIn(0.0, 0.999)
    val (la, lo) = intermediatePoint(fromLat, fromLon, toLat, toLon, f)
    return initialBearingDeg(la, lo, toLat, toLon)
}
