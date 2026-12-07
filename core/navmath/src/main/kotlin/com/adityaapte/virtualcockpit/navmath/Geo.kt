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

/** ETA as "hh:mm" for a distance at a ground speed, or "—" when too slow to be meaningful. */
fun formatEta(distNm: Double, speedKt: Double?): String {
    if (speedKt == null || speedKt < 5.0) return "—"
    val minutes = ((distNm / speedKt) * 60.0).roundToInt().coerceAtLeast(0)
    return "%02d:%02d".format(minutes / 60, minutes % 60)
}
