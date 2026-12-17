package com.adityaapte.virtualcockpit.navmath

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Window Planetarium maths: where the stars, the Moon and the naked-eye planets stand in the sky for
 * a place and a time. Low-precision methods (Paul Schlyter's orbital elements with the main
 * perturbations, IAU 1976 precession for the stars), good to a few arcminutes, which is far finer
 * than anyone can see through a cabin window. No data beyond the bundled bright-star list.
 *
 * Angles are degrees. Azimuth is true, clockwise from north. Times are Unix epoch milliseconds (UTC).
 */
object Sky {
    /** One body above (or near) the horizon. [mag] is the visual magnitude, lower = brighter. */
    data class Body(val name: String, val kind: Kind, val altDeg: Double, val azDeg: Double, val mag: Double,
                    /** Moon only: lit fraction 0..1 and whether it is waxing. */
                    val illum: Double? = null, val waxing: Boolean? = null)
    enum class Kind { STAR, PLANET, MOON }

    /** A catalogue star (J2000.0 position). */
    data class Star(val name: String, val raDeg: Double, val decDeg: Double, val mag: Double)

    data class Equatorial(val raDeg: Double, val decDeg: Double, val distance: Double = 1.0)
    data class Horizontal(val altDeg: Double, val azDeg: Double)

    private fun rad(d: Double) = d * PI / 180.0
    private fun deg(r: Double) = r * 180.0 / PI
    fun norm360(d: Double): Double { val x = d % 360.0; return if (x < 0) x + 360.0 else x }

    fun julianDay(epochMs: Long): Double = epochMs / 86_400_000.0 + 2_440_587.5
    /** Schlyter's day number: days since 1999-12-31 00:00 UT. */
    private fun dayNumber(epochMs: Long) = julianDay(epochMs) - 2_451_543.5

    /** Greenwich mean sidereal time, degrees (IAU 1982). */
    fun gmstDeg(epochMs: Long): Double {
        val jd = julianDay(epochMs)
        val t = (jd - 2_451_545.0) / 36_525.0
        return norm360(280.46061837 + 360.98564736629 * (jd - 2_451_545.0) + 0.000387933 * t * t - t * t * t / 38_710_000.0)
    }

    fun obliquityDeg(epochMs: Long) = 23.4393 - 3.563e-7 * dayNumber(epochMs)

    /** Equatorial (of date) to horizontal for an observer. */
    fun toHorizontal(eq: Equatorial, latDeg: Double, lonDeg: Double, epochMs: Long): Horizontal {
        val ha = rad(norm360(gmstDeg(epochMs) + lonDeg - eq.raDeg))
        val dec = rad(eq.decDeg); val lat = rad(latDeg)
        val sinAlt = sin(dec) * sin(lat) + cos(dec) * cos(lat) * cos(ha)
        val alt = asin(sinAlt.coerceIn(-1.0, 1.0))
        val az = atan2(-sin(ha) * cos(dec), sin(dec) * cos(lat) - cos(dec) * sin(lat) * cos(ha))
        return Horizontal(deg(alt), norm360(deg(az)))
    }

    /** Moves a J2000.0 position to the mean equinox of the date (IAU 1976 precession). */
    fun precess(raDeg: Double, decDeg: Double, epochMs: Long): Equatorial {
        val t = (julianDay(epochMs) - 2_451_545.0) / 36_525.0
        val zeta = rad((2306.2181 * t + 0.30188 * t * t + 0.017998 * t * t * t) / 3600)
        val z = rad((2306.2181 * t + 1.09468 * t * t + 0.018203 * t * t * t) / 3600)
        val theta = rad((2004.3109 * t - 0.42665 * t * t - 0.041833 * t * t * t) / 3600)
        val ra = rad(raDeg); val dec = rad(decDeg)
        val a = cos(dec) * sin(ra + zeta)
        val b = cos(theta) * cos(dec) * cos(ra + zeta) - sin(theta) * sin(dec)
        val c = sin(theta) * cos(dec) * cos(ra + zeta) + cos(theta) * sin(dec)
        return Equatorial(norm360(deg(atan2(a, b)) + deg(z)), deg(asin(c.coerceIn(-1.0, 1.0))))
    }

    private fun eclToEq(lonDeg: Double, latDeg: Double, dist: Double, epochMs: Long): Equatorial {
        val e = rad(obliquityDeg(epochMs)); val l = rad(lonDeg); val b = rad(latDeg)
        val x = cos(b) * cos(l)
        val y = cos(b) * sin(l) * cos(e) - sin(b) * sin(e)
        val z = cos(b) * sin(l) * sin(e) + sin(b) * cos(e)
        return Equatorial(norm360(deg(atan2(y, x))), deg(atan2(z, sqrt(x * x + y * y))), dist)
    }

    /** Solves Kepler's equation; M and the result in degrees. */
    private fun eccentricAnomaly(mDeg: Double, e: Double): Double {
        val m = rad(norm360(mDeg))
        var ea = m + e * sin(m) * (1.0 + e * cos(m))
        repeat(12) { val d = (ea - e * sin(ea) - m) / (1 - e * cos(ea)); ea -= d; if (abs(d) < 1e-12) return deg(ea) }
        return deg(ea)
    }

    private class Elements(val n: Double, val i: Double, val w: Double, val a: Double, val e: Double, val m: Double)

    /** Heliocentric ecliptic rectangular coordinates (AU, or Earth radii for the Moon's geocentric orbit). */
    private fun orbit(el: Elements): DoubleArray {
        val ea = rad(eccentricAnomaly(el.m, el.e))
        val xv = el.a * (cos(ea) - el.e)
        val yv = el.a * (sqrt(1 - el.e * el.e) * sin(ea))
        val v = atan2(yv, xv); val r = sqrt(xv * xv + yv * yv)
        val n = rad(el.n); val i = rad(el.i); val vw = v + rad(el.w)
        return doubleArrayOf(
            r * (cos(n) * cos(vw) - sin(n) * sin(vw) * cos(i)),
            r * (sin(n) * cos(vw) + cos(n) * sin(vw) * cos(i)),
            r * (sin(vw) * sin(i)),
        )
    }

    private fun sunElements(d: Double) = Elements(0.0, 0.0, 282.9404 + 4.70935e-5 * d, 1.0, 0.016709 - 1.151e-9 * d, 356.0470 + 0.9856002585 * d)

    /** Geocentric ecliptic rectangular Sun (AU). */
    private fun sunXyz(d: Double): DoubleArray {
        val s = sunElements(d)
        val ea = rad(eccentricAnomaly(s.m, s.e))
        val xv = cos(ea) - s.e; val yv = sqrt(1 - s.e * s.e) * sin(ea)
        val v = atan2(yv, xv); val r = sqrt(xv * xv + yv * yv)
        val lon = v + rad(s.w)
        return doubleArrayOf(r * cos(lon), r * sin(lon), 0.0)
    }

    /** The Sun's apparent place (of date). */
    fun sun(epochMs: Long): Equatorial {
        val s = sunXyz(dayNumber(epochMs))
        return eclToEq(deg(atan2(s[1], s[0])), 0.0, sqrt(s[0] * s[0] + s[1] * s[1]), epochMs)
    }

    /** The Moon's geocentric place (distance in Earth radii) and its lit fraction / waxing flag. */
    fun moon(epochMs: Long): Triple<Equatorial, Double, Boolean> {
        val d = dayNumber(epochMs)
        val el = Elements(125.1228 - 0.0529538083 * d, 5.1454, 318.0634 + 0.1643573223 * d, 60.2666, 0.054900, 115.3654 + 13.0649929509 * d)
        val p = orbit(el)
        var lon = deg(atan2(p[1], p[0])); var lat = deg(atan2(p[2], sqrt(p[0] * p[0] + p[1] * p[1])))
        var r = sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2])
        val s = sunElements(d)
        val ms = s.m; val mm = el.m
        val ls = s.m + s.w; val lm = el.m + el.w + el.n
        val dd = lm - ls; val f = lm - el.n
        fun sd(x: Double) = sin(rad(x))
        fun cd(x: Double) = cos(rad(x))
        lon += -1.274 * sd(mm - 2 * dd) + 0.658 * sd(2 * dd) - 0.186 * sd(ms) - 0.059 * sd(2 * mm - 2 * dd) -
            0.057 * sd(mm - 2 * dd + ms) + 0.053 * sd(mm + 2 * dd) + 0.046 * sd(2 * dd - ms) + 0.041 * sd(mm - ms) -
            0.035 * sd(dd) - 0.031 * sd(mm + ms) - 0.015 * sd(2 * f - 2 * dd) + 0.011 * sd(mm - 4 * dd)
        lat += -0.173 * sd(f - 2 * dd) - 0.055 * sd(mm - f - 2 * dd) - 0.046 * sd(mm + f - 2 * dd) + 0.033 * sd(f + 2 * dd) + 0.017 * sd(2 * mm + f)
        r += -0.58 * cd(mm - 2 * dd) - 0.46 * cd(2 * dd)
        // Elongation from the Sun gives the phase.
        val sunLon = norm360(ls)
        val elong = Math.toDegrees(kotlin.math.acos((cd(lon - sunLon) * cd(lat)).coerceIn(-1.0, 1.0)))
        val illum = (1 - cd(elong)) / 2
        val waxing = norm360(lon - sunLon) < 180
        return Triple(eclToEq(norm360(lon), lat, r, epochMs), illum, waxing)
    }

    enum class Planet(val label: String) { MERCURY("Mercury"), VENUS("Venus"), MARS("Mars"), JUPITER("Jupiter"), SATURN("Saturn") }

    private fun planetElements(p: Planet, d: Double): Elements = when (p) {
        Planet.MERCURY -> Elements(48.3313 + 3.24587e-5 * d, 7.0047 + 5.00e-8 * d, 29.1241 + 1.01444e-5 * d, 0.387098, 0.205635 + 5.59e-10 * d, 168.6562 + 4.0923344368 * d)
        Planet.VENUS -> Elements(76.6799 + 2.46590e-5 * d, 3.3946 + 2.75e-8 * d, 54.8910 + 1.38374e-5 * d, 0.723330, 0.006773 - 1.302e-9 * d, 48.0052 + 1.6021302244 * d)
        Planet.MARS -> Elements(49.5574 + 2.11081e-5 * d, 1.8497 - 1.78e-8 * d, 286.5016 + 2.92961e-5 * d, 1.523688, 0.093405 + 2.516e-9 * d, 18.6021 + 0.5240207766 * d)
        Planet.JUPITER -> Elements(100.4542 + 2.76854e-5 * d, 1.3030 - 1.557e-7 * d, 273.8777 + 1.64505e-5 * d, 5.20256, 0.048498 + 4.469e-9 * d, 19.8950 + 0.0830853001 * d)
        Planet.SATURN -> Elements(113.6634 + 2.38980e-5 * d, 2.4886 - 1.081e-7 * d, 339.3939 + 2.97661e-5 * d, 9.55475, 0.055546 - 9.499e-9 * d, 316.9670 + 0.0334442282 * d)
    }

    /** A planet's geocentric place (distance in AU) and visual magnitude. */
    fun planet(p: Planet, epochMs: Long): Pair<Equatorial, Double> {
        val d = dayNumber(epochMs)
        val h = orbit(planetElements(p, d))
        // Jupiter and Saturn pull on each other enough to see (up to ~0.3 / 0.8 deg).
        if (p == Planet.JUPITER || p == Planet.SATURN) {
            val mj = planetElements(Planet.JUPITER, d).m; val msat = planetElements(Planet.SATURN, d).m
            fun sd(x: Double) = sin(rad(x))
            fun cd(x: Double) = cos(rad(x))
            val r = sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2])
            var lon = deg(atan2(h[1], h[0])); var lat = deg(asin(h[2] / r))
            if (p == Planet.JUPITER) {
                lon += -0.332 * sd(2 * mj - 5 * msat - 67.6) - 0.056 * sd(2 * mj - 2 * msat + 21) + 0.042 * sd(3 * mj - 5 * msat + 21) -
                    0.036 * sd(mj - 2 * msat) + 0.022 * cd(mj - msat) + 0.023 * sd(2 * mj - 3 * msat + 52) - 0.016 * sd(mj - 5 * msat - 69)
            } else {
                lon += 0.812 * sd(2 * mj - 5 * msat - 67.6) - 0.229 * cd(2 * mj - 4 * msat - 2) + 0.119 * sd(mj - 2 * msat - 3) +
                    0.046 * sd(2 * mj - 6 * msat - 69) + 0.014 * sd(mj - 3 * msat + 32)
                lat += -0.020 * cd(2 * mj - 4 * msat - 2) + 0.018 * sd(2 * mj - 6 * msat - 49)
            }
            h[0] = r * cos(rad(lat)) * cos(rad(lon)); h[1] = r * cos(rad(lat)) * sin(rad(lon)); h[2] = r * sin(rad(lat))
        }
        val s = sunXyz(d)
        val g = doubleArrayOf(h[0] + s[0], h[1] + s[1], h[2] + s[2])
        val dist = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
        val rh = sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2]); val rs = sqrt(s[0] * s[0] + s[1] * s[1] + s[2] * s[2])
        // Phase angle (Sun-planet-Earth) for the magnitude.
        val fv = deg(kotlin.math.acos(((rh * rh + dist * dist - rs * rs) / (2 * rh * dist)).coerceIn(-1.0, 1.0)))
        val base = 5 * log10(rh * dist)
        val mag = when (p) {
            Planet.MERCURY -> -0.36 + base + 0.027 * fv + 2.2e-13 * Math.pow(fv, 6.0)
            Planet.VENUS -> -4.34 + base + 0.013 * fv + 4.2e-7 * fv * fv * fv
            Planet.MARS -> -1.51 + base + 0.016 * fv
            Planet.JUPITER -> -9.25 + base + 0.014 * fv
            Planet.SATURN -> -9.0 + base + 0.044 * fv - 0.5   // average ring brightening
        }
        val lon = deg(atan2(g[1], g[0])); val lat = deg(atan2(g[2], sqrt(g[0] * g[0] + g[1] * g[1])))
        return eclToEq(norm360(lon), lat, dist, epochMs) to mag
    }

    /**
     * Topocentric altitude of the Moon: from a point on the Earth the Moon sits up to ~1 deg lower than
     * from the Earth's centre (parallax), which matters next to a window frame.
     */
    fun moonTopocentricAlt(geoAltDeg: Double, distEarthRadii: Double): Double =
        geoAltDeg - deg(asin((cos(rad(geoAltDeg)) / distEarthRadii).coerceIn(-1.0, 1.0)))

    /** How far the horizon dips below eye level at a height (metres), degrees. 11 km = 3.4 deg. */
    fun horizonDipDeg(heightM: Double): Double = if (heightM <= 0) 0.0 else deg(kotlin.math.acos(EARTH_RADIUS_M / (EARTH_RADIUS_M + heightM)))

    /** Sky darkness for stars, 0 (day) .. 1 (full night) from the Sun's altitude. Cabin glare hides stars until nautical dusk. */
    fun nightFactor(sunAltDeg: Double): Double = ((-sunAltDeg - 4.0) / 8.0).coerceIn(0.0, 1.0)

    /**
     * Everything bright enough to show: Moon, planets and catalogue stars down to [maxMag], above
     * [minAltDeg] (use minus the horizon dip at altitude). Brightest first.
     */
    fun bodies(epochMs: Long, latDeg: Double, lonDeg: Double, stars: List<Star>, maxMag: Double = 3.5, minAltDeg: Double = -4.0): List<Body> {
        val out = ArrayList<Body>()
        val (meq, illum, waxing) = moon(epochMs)
        val mh = toHorizontal(meq, latDeg, lonDeg, epochMs)
        val malt = moonTopocentricAlt(mh.altDeg, meq.distance)
        if (malt >= minAltDeg) out += Body("Moon", Kind.MOON, malt, mh.azDeg, -12.7 + 2.5 * (1 - illum) * 4, illum, waxing)
        for (p in Planet.entries) {
            val (eq, mag) = planet(p, epochMs)
            val h = toHorizontal(eq, latDeg, lonDeg, epochMs)
            if (h.altDeg >= minAltDeg && mag <= maxMag + 1.0) out += Body(p.label, Kind.PLANET, h.altDeg, h.azDeg, mag)
        }
        for (s in stars) {
            if (s.mag > maxMag) continue
            val h = toHorizontal(precess(s.raDeg, s.decDeg, epochMs), latDeg, lonDeg, epochMs)
            if (h.altDeg >= minAltDeg) out += Body(s.name, Kind.STAR, h.altDeg, h.azDeg, s.mag)
        }
        out.sortBy { it.mag }
        return out
    }

    /** Parses the bundled bright_stars.csv (name,ra_deg,dec_deg,mag with a header line). */
    fun parseStars(lines: Sequence<String>): List<Star> = lines.drop(1).mapNotNull { l ->
        val c = l.split(',')
        if (c.size < 4) null else runCatching { Star(c[0], c[1].toDouble(), c[2].toDouble(), c[3].toDouble()) }.getOrNull()
    }.toList()

    /**
     * Which window an object at [azDeg] is out of, for an aircraft on [trackDeg]: relative bearing
     * 0..360, and "LEFT" / "RIGHT" / "AHEAD" / "BEHIND" (ahead and behind are within 25 deg).
     */
    fun windowSide(azDeg: Double, trackDeg: Double): Pair<Double, String> {
        val rel = norm360(azDeg - trackDeg)
        val side = when {
            rel < 25 || rel > 335 -> "AHEAD"
            rel in 155.0..205.0 -> "BEHIND"
            rel < 180 -> "RIGHT"
            else -> "LEFT"
        }
        return rel to side
    }

    /** Clock position (1..12) of a relative bearing, as cabin crew and spotters say it. */
    fun clock(relDeg: Double): Int { val c = (floor((norm360(relDeg) + 15) / 30) % 12).toInt(); return if (c == 0) 12 else c }
}
