package com.adityaapte.virtualcockpit

import com.adityaapte.virtualcockpit.flightdata.DirectToPlan
import com.adityaapte.virtualcockpit.navmath.distanceNm

/** Distance to go to the destination along the route: to the active fix, then the remaining legs. */
fun DirectToPlan.remainingNm(lat: Double, lon: Double): Double? {
    val next = legTo ?: return null
    var d = distanceNm(lat, lon, next.lat, next.lon)
    if (hasAirways) {
        val pts = points
        val start = pts.indexOf(next).coerceAtLeast(0)
        for (i in start until pts.size - 1) d += distanceNm(pts[i].lat, pts[i].lon, pts[i + 1].lat, pts[i + 1].lon)
    }
    return d
}
